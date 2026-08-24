package com.thomrnowtea.livetracks.audio

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.provider.Settings

/** Owns playback audio focus and the temporary notification policy used during a performance. */
class PerformanceModeController(context: Context) {
    private val appContext = context.applicationContext
    private val notificationManager = appContext.getSystemService(NotificationManager::class.java)
    private val audioManager = appContext.getSystemService(AudioManager::class.java)
    private val recoveryStore = DndRecoveryStore(appContext)
    private val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build(),
        )
        // A live backing-track transport must stop deliberately instead of being
        // silently ducked by Android. The owner receives every focus loss below.
        .setWillPauseWhenDucked(true)
        .setOnAudioFocusChangeListener(::onAudioFocusChanged)
        .build()

    private var focusRequestActive = false
    private var dndSession: DndSession? = null

    @Volatile
    private var focusLossListener: ((AudioFocusLoss) -> Unit)? = null

    init {
        // A process death cannot run deactivate(). Recover only if the system state
        // still matches the policy LiveTracks recorded as its own.
        recoverInterruptedDndSession()
    }

    val hasNotificationPolicyAccess: Boolean
        get() = notificationManager.isNotificationPolicyAccessGranted

    /**
     * Installs the transport callback for focus loss. It is never called for focus gain:
     * resuming a live show after an interruption must always be an explicit user action.
     */
    fun setOnAudioFocusLossListener(listener: ((AudioFocusLoss) -> Unit)?) {
        focusLossListener = listener
    }

    fun openNotificationPolicyAccessSettings() {
        appContext.startActivity(
            Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    /** Returns false when the requested focus/DND session could not be established safely. */
    @Synchronized
    fun activate(suppressNotifications: Boolean): Boolean {
        val recovered = recoverInterruptedDndSession()
        val focusReady = requestAudioFocusIfNeeded()
        if (!suppressNotifications) return focusReady
        if (!recovered || !focusReady) return false
        if (dndSession != null) return hasNotificationPolicyAccess
        if (!hasNotificationPolicyAccess) return false

        val appOwnedRule = Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM
        val previousFilter = notificationManager.currentInterruptionFilter
        if (!appOwnedRule && previousFilter == NotificationManager.INTERRUPTION_FILTER_UNKNOWN) {
            return false
        }
        val previousPolicy = if (appOwnedRule) null else notificationManager.notificationPolicy
        val previousMediaMuted = audioManager.isStreamMute(AudioManager.STREAM_MUSIC)
        val appliedPolicy = NotificationManager.Policy(
            // Oboe uses USAGE_MEDIA. MEDIA must remain allowed or Priority DND can
            // silence LiveTracks together with notifications on some Android builds.
            NotificationManager.Policy.PRIORITY_CATEGORY_MEDIA,
            NotificationManager.Policy.PRIORITY_SENDERS_ANY,
            NotificationManager.Policy.PRIORITY_SENDERS_ANY,
        )
        val session = DndSession(
            previousFilter = previousFilter,
            previousPolicy = previousPolicy,
            appliedPolicy = appliedPolicy,
            appOwnedRule = appOwnedRule,
            previousMediaVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC),
            // Persist the intent before touching system state. If the process dies
            // between UNMUTE and a second preference write, recovery still remutes.
            mediaWasUnmuted = previousMediaMuted,
        )
        if (!recoveryStore.write(session)) return false

        return try {
            // Apply the MEDIA-allowing policy before enabling Priority DND so there
            // is no intermediate state in which an already-open stream is muted.
            notificationManager.notificationPolicy = appliedPolicy
            notificationManager.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
            if (previousMediaMuted) {
                // Certain OEMs retain a stream mute bit across the DND transition.
                // Preserve and later restore a mute that existed before LiveTracks.
                audioManager.adjustStreamVolume(
                    AudioManager.STREAM_MUSIC,
                    AudioManager.ADJUST_UNMUTE,
                    0,
                )
            }
            check(!audioManager.isStreamMute(AudioManager.STREAM_MUSIC)) {
                "Do Not Disturb muted media output"
            }
            dndSession = session
            true
        } catch (_: RuntimeException) {
            // Either setter may have succeeded. Roll the partial transition back.
            if (restoreDnd(session, requireAppliedState = false)) {
                recoveryStore.clear()
            } else {
                dndSession = session
            }
            false
        }
    }

    @Synchronized
    fun deactivate() {
        val session = dndSession
        if (session != null && restoreDnd(session, requireAppliedState = true)) {
            dndSession = null
            recoveryStore.clear()
        } else if (session == null) {
            recoverInterruptedDndSession()
        }
        if (focusRequestActive) {
            runCatching { audioManager.abandonAudioFocusRequest(focusRequest) }
            focusRequestActive = false
        }
    }

    @Synchronized
    private fun requestAudioFocusIfNeeded(): Boolean {
        if (focusRequestActive) return true
        focusRequestActive = runCatching {
            audioManager.requestAudioFocus(focusRequest) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }.getOrDefault(false)
        return focusRequestActive
    }

    private fun onAudioFocusChanged(change: Int) {
        val loss = audioFocusLoss(change) ?: return
        synchronized(this) {
            // Android will not send a gain after permanent loss. Transient requests
            // remain active until the owner's stop callback calls deactivate().
            if (loss == AudioFocusLoss.PERMANENT) focusRequestActive = false
        }
        runCatching { focusLossListener?.invoke(loss) }
    }

    /** Restores a session left behind by process death. Safe to call repeatedly. */
    @Synchronized
    private fun recoverInterruptedDndSession(): Boolean {
        if (dndSession != null) return true
        val interrupted = recoveryStore.read() ?: return true
        if (!hasNotificationPolicyAccess) return false
        val restored = restoreDnd(interrupted, requireAppliedState = true)
        if (restored) recoveryStore.clear()
        return restored
    }

    private fun restoreDnd(session: DndSession, requireAppliedState: Boolean): Boolean {
        if (!hasNotificationPolicyAccess) return false
        return runCatching {
            if (requireAppliedState && !dndStateIsOurs(session)) {
                // The user or another rule changed DND while the app was gone. Do
                // not overwrite that newer state or alter the media mute bit.
                return@runCatching true
            }

            restoreMediaMute(session)
            if (session.appOwnedRule) {
                // Android 15+ maps this API to an app-owned AutomaticZenRule. ALL
                // disables our rule and leaves user-owned/global rules untouched.
                notificationManager.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
                return@runCatching true
            }

            val previousPolicy = session.previousPolicy ?: return@runCatching false
            if (session.previousFilter == NotificationManager.INTERRUPTION_FILTER_PRIORITY) {
                notificationManager.notificationPolicy = previousPolicy
                notificationManager.setInterruptionFilter(session.previousFilter)
            } else {
                // Disable Priority DND before restoring a policy that may omit MEDIA.
                notificationManager.setInterruptionFilter(session.previousFilter)
                notificationManager.notificationPolicy = previousPolicy
            }
            true
        }.getOrDefault(false)
    }

    private fun dndStateIsOurs(session: DndSession): Boolean {
        val priorityEnabled = notificationManager.currentInterruptionFilter ==
            NotificationManager.INTERRUPTION_FILTER_PRIORITY
        return if (session.appOwnedRule) {
            priorityEnabled
        } else {
            priorityEnabled && policyMatches(
                actual = notificationManager.notificationPolicy,
                expected = session.appliedPolicy,
            )
        }
    }

    private fun policyMatches(
        actual: NotificationManager.Policy,
        expected: NotificationManager.Policy,
    ): Boolean = actual.priorityCategories == expected.priorityCategories &&
        actual.priorityCallSenders == expected.priorityCallSenders &&
        actual.priorityMessageSenders == expected.priorityMessageSenders

    private fun restoreMediaMute(session: DndSession) {
        if (!session.mediaWasUnmuted) return
        val userHasNotChangedVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) ==
            session.previousMediaVolume
        if (userHasNotChangedVolume && !audioManager.isStreamMute(AudioManager.STREAM_MUSIC)) {
            audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0)
        }
    }

    private data class DndSession(
        val previousFilter: Int,
        val previousPolicy: NotificationManager.Policy?,
        val appliedPolicy: NotificationManager.Policy,
        val appOwnedRule: Boolean,
        val previousMediaVolume: Int,
        val mediaWasUnmuted: Boolean,
    )

    private class DndRecoveryStore(context: Context) {
        private val preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

        fun write(session: DndSession): Boolean {
            val editor = preferences.edit()
                .putBoolean(KEY_PENDING, true)
                .putInt(KEY_PREVIOUS_FILTER, session.previousFilter)
                .putBoolean(KEY_APP_OWNED_RULE, session.appOwnedRule)
                .putInt(KEY_PREVIOUS_MEDIA_VOLUME, session.previousMediaVolume)
                .putBoolean(KEY_MEDIA_WAS_UNMUTED, session.mediaWasUnmuted)
            writePolicy(editor, PREVIOUS_POLICY, session.previousPolicy)
            writePolicy(editor, APPLIED_POLICY, session.appliedPolicy)
            // commit() is intentional: the recovery marker must reach disk before
            // LiveTracks changes process-external DND state.
            return editor.commit()
        }

        fun read(): DndSession? {
            if (!preferences.getBoolean(KEY_PENDING, false)) return null
            val appliedPolicy = readPolicy(APPLIED_POLICY) ?: return clearAndReturnNull()
            val appOwnedRule = preferences.getBoolean(KEY_APP_OWNED_RULE, false)
            val previousPolicy = readPolicy(PREVIOUS_POLICY)
            if (!appOwnedRule && previousPolicy == null) return clearAndReturnNull()
            val previousMediaVolume = preferences.getInt(KEY_PREVIOUS_MEDIA_VOLUME, -1)
            if (previousMediaVolume < 0) return clearAndReturnNull()
            return DndSession(
                previousFilter = preferences.getInt(
                    KEY_PREVIOUS_FILTER,
                    NotificationManager.INTERRUPTION_FILTER_UNKNOWN,
                ),
                previousPolicy = previousPolicy,
                appliedPolicy = appliedPolicy,
                appOwnedRule = appOwnedRule,
                previousMediaVolume = previousMediaVolume,
                mediaWasUnmuted = preferences.getBoolean(KEY_MEDIA_WAS_UNMUTED, false),
            )
        }

        fun clear() {
            preferences.edit().clear().commit()
        }

        private fun clearAndReturnNull(): DndSession? {
            clear()
            return null
        }

        private fun writePolicy(
            editor: android.content.SharedPreferences.Editor,
            prefix: String,
            policy: NotificationManager.Policy?,
        ) {
            if (policy == null) {
                editor.remove("${prefix}_categories")
                    .remove("${prefix}_calls")
                    .remove("${prefix}_messages")
                    .remove("${prefix}_effects")
                    .remove("${prefix}_conversations")
                return
            }
            editor.putInt("${prefix}_categories", policy.priorityCategories)
                .putInt("${prefix}_calls", policy.priorityCallSenders)
                .putInt("${prefix}_messages", policy.priorityMessageSenders)
                .putInt("${prefix}_effects", policy.suppressedVisualEffects)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                editor.putInt("${prefix}_conversations", policy.priorityConversationSenders)
            }
        }

        private fun readPolicy(prefix: String): NotificationManager.Policy? {
            val categoriesKey = "${prefix}_categories"
            if (!preferences.contains(categoriesKey)) return null
            val categories = preferences.getInt(categoriesKey, 0)
            val calls = preferences.getInt("${prefix}_calls", NotificationManager.Policy.PRIORITY_SENDERS_ANY)
            val messages = preferences.getInt("${prefix}_messages", NotificationManager.Policy.PRIORITY_SENDERS_ANY)
            val effects = preferences.getInt("${prefix}_effects", 0)
            return when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> NotificationManager.Policy(
                    categories,
                    calls,
                    messages,
                    effects,
                    preferences.getInt(
                        "${prefix}_conversations",
                        NotificationManager.Policy.CONVERSATION_SENDERS_ANYONE,
                    ),
                )
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.P -> NotificationManager.Policy(
                    categories,
                    calls,
                    messages,
                    effects,
                )
                else -> NotificationManager.Policy(categories, calls, messages)
            }
        }

        private companion object {
            const val PREFERENCES = "performance_mode_recovery"
            const val KEY_PENDING = "pending"
            const val KEY_PREVIOUS_FILTER = "previous_filter"
            const val KEY_APP_OWNED_RULE = "app_owned_rule"
            const val KEY_PREVIOUS_MEDIA_VOLUME = "previous_media_volume"
            const val KEY_MEDIA_WAS_UNMUTED = "media_was_unmuted"
            const val PREVIOUS_POLICY = "previous_policy"
            const val APPLIED_POLICY = "applied_policy"
        }
    }
}

enum class AudioFocusLoss {
    TRANSIENT,
    PERMANENT,
}

internal fun audioFocusLoss(change: Int): AudioFocusLoss? = when (change) {
    AudioManager.AUDIOFOCUS_LOSS -> AudioFocusLoss.PERMANENT
    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK,
    -> AudioFocusLoss.TRANSIENT
    else -> null
}
