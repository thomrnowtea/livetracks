package com.thomrnowtea.livetracks.audio

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.thomrnowtea.livetracks.data.AppLanguage
import java.io.File
import java.io.FileInputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

class VoiceCueException(message: String) : Exception(message)

/** Renders guide speech ahead of playback; no TTS work ever reaches the realtime audio callback. */
class VoiceCueRenderer(context: Context) {
    private val appContext = context.applicationContext
    private val outputDirectory = File(appContext.filesDir, "voice_cues").apply { mkdirs() }
    private val renderSlots = Semaphore(MAX_CONCURRENT_TTS_ENGINES)
    private val cueLocks = Array(CUE_LOCK_STRIPES) { Mutex() }
    private val cueGenerations = ConcurrentHashMap<String, AtomicLong>()
    private val publicationLock = Any()

    fun cueFile(markerId: String): File = File(outputDirectory, voiceCueFileName(markerId))

    fun remove(markerId: String) {
        synchronized(publicationLock) {
            generation(markerId).incrementAndGet()
            cueFile(markerId).delete()
            // Clean up files produced by the old lossy sanitizer when an unusual ID
            // now receives a collision-resistant name.
            legacyCueFile(markerId).takeIf { it != cueFile(markerId) }?.delete()
        }
    }

    suspend fun render(markerId: String, text: String, language: AppLanguage): File {
        val renderGeneration = generation(markerId).incrementAndGet()
        return cueLocks[Math.floorMod(markerId.hashCode(), cueLocks.size)].withLock {
            renderSlots.withPermit {
                val destination = cueFile(markerId)
                if (generation(markerId).get() != renderGeneration) return@withPermit destination
                renderLocked(markerId, text, language, renderGeneration)
            }
        }
    }

    private suspend fun renderLocked(
        markerId: String,
        text: String,
        language: AppLanguage,
        renderGeneration: Long,
    ): File = withContext(Dispatchers.IO) {
            val spokenText = text.trim()
            if (spokenText.isEmpty()) throw VoiceCueException("El cue de voz no puede estar vacío")
            if (!outputDirectory.isDirectory && !outputDirectory.mkdirs()) {
                throw VoiceCueException("No se pudo crear el directorio de cues de voz")
            }
            val destination = cueFile(markerId)
            val temporary = File(outputDirectory, ".${destination.nameWithoutExtension}-${UUID.randomUUID()}.tmp")
            val initialized = CompletableDeferred<Int>()
            val tts = withContext(Dispatchers.Main) {
                TextToSpeech(appContext) { status -> initialized.complete(status) }
            }
            try {
                if (withTimeout(INIT_TIMEOUT_MS) { initialized.await() } != TextToSpeech.SUCCESS) {
                    throw VoiceCueException("El motor de voz de Android no pudo iniciarse")
                }
                val locale = if (language == AppLanguage.SPANISH) Locale("es") else Locale.ENGLISH
                val utteranceId = "cue-${UUID.randomUUID()}"
                val completed = CompletableDeferred<Unit>()
                val queued = withContext(Dispatchers.Main) {
                    val languageResult = tts.setLanguage(locale)
                    if (languageResult == TextToSpeech.LANG_MISSING_DATA ||
                        languageResult == TextToSpeech.LANG_NOT_SUPPORTED
                    ) {
                        throw VoiceCueException("No hay una voz instalada para este idioma")
                    }
                    val offlineVoice = tts.voices
                        ?.asSequence()
                        ?.filter { !it.isNetworkConnectionRequired && it.locale.language == locale.language }
                        ?.maxByOrNull { it.quality }
                        ?: throw VoiceCueException("No hay una voz offline instalada para este idioma")
                    val voiceResult = tts.setVoice(offlineVoice)
                    if (voiceResult == TextToSpeech.LANG_MISSING_DATA ||
                        voiceResult == TextToSpeech.LANG_NOT_SUPPORTED
                    ) {
                        throw VoiceCueException("La voz offline seleccionada no está disponible")
                    }
                    if (tts.setSpeechRate(DEFAULT_SPEECH_RATE) != TextToSpeech.SUCCESS) {
                        throw VoiceCueException("No se pudo configurar la velocidad de la voz")
                    }
                    tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(id: String?) = Unit
                        override fun onDone(id: String?) {
                            if (id == utteranceId) completed.complete(Unit)
                        }

                        @Deprecated("Deprecated in Java")
                        override fun onError(id: String?) {
                            if (id == utteranceId) {
                                completed.completeExceptionally(
                                    VoiceCueException("No se pudo generar el cue de voz"),
                                )
                            }
                        }

                        override fun onError(id: String?, errorCode: Int) {
                            if (id == utteranceId) {
                                completed.completeExceptionally(
                                    VoiceCueException("No se pudo generar el cue de voz ($errorCode)"),
                                )
                            }
                        }
                    })
                    tts.synthesizeToFile(spokenText, Bundle(), temporary, utteranceId)
                }
                if (queued != TextToSpeech.SUCCESS) {
                    throw VoiceCueException("El cue de voz no pudo ponerse en cola")
                }
                withTimeout(SYNTHESIS_TIMEOUT_MS) { completed.await() }
                if (!temporary.isFile || temporary.length() <= WAV_HEADER_BYTES) {
                    throw VoiceCueException("El motor de voz no generó audio válido")
                }
                FileInputStream(temporary).use { WavAnalyzer.analyze(it, maximumBuckets = 32) }
                synchronized(publicationLock) {
                    if (generation(markerId).get() != renderGeneration) return@synchronized
                    replaceAtomically(temporary, destination)
                }
                destination
            } finally {
                withContext(NonCancellable + Dispatchers.Main.immediate) {
                    runCatching { tts.stop() }
                    runCatching { tts.shutdown() }
                }
                temporary.delete()
            }
        }

    private fun generation(markerId: String): AtomicLong =
        cueGenerations.computeIfAbsent(markerId) { AtomicLong() }

    private fun replaceAtomically(source: File, destination: File) {
        try {
            Files.move(
                source.toPath(),
                destination.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(source.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun legacyCueFile(markerId: String): File {
        val legacyId = markerId.filter { it.isLetterOrDigit() || it == '-' || it == '_' }
            .take(MAX_SAFE_ID_LENGTH)
            .ifBlank { return cueFile(markerId) }
        return File(outputDirectory, "$legacyId.wav")
    }

    private companion object {
        const val INIT_TIMEOUT_MS = 10_000L
        const val SYNTHESIS_TIMEOUT_MS = 30_000L
        const val DEFAULT_SPEECH_RATE = 1.08f
        const val MAX_CONCURRENT_TTS_ENGINES = 2
        const val CUE_LOCK_STRIPES = 16
        const val MAX_SAFE_ID_LENGTH = 80
        const val WAV_HEADER_BYTES = 44L
    }
}

/** Stable for normal UUID IDs and collision-resistant for sanitized or truncated external IDs. */
internal fun voiceCueFileName(value: String): String {
    val safe = value.filter { it.isLetterOrDigit() || it == '-' || it == '_' }
    if (safe == value && safe.isNotBlank() && safe.length <= 80) return "$safe.wav"
    val prefix = safe.take(63).ifBlank { "cue" }
    val digest = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8))
        .take(6)
        .joinToString(separator = "") { "%02x".format(it) }
    return "$prefix-$digest.wav"
}
