package com.thomrnowtea.livetracks

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement

/**
 * End-to-end smoke coverage that starts from public UI and local, deterministic state.
 * It deliberately does not import audio or depend on user projects, files, or network data.
 *
 * Run this through scripts/instrumentation-smoke.ps1 on a populated work AVD. Gradle's
 * connected* tasks uninstall the target package after execution and therefore wipe app data
 * after this suite has restored it.
 */
class LiveTracksSmokeTest {
    private val composeRule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain
        .outerRule(CleanLiveTracksStateRule())
        .around(composeRule)

    @After
    fun restoreDeviceOrientation() {
        composeRule.activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    }

    @Test
    fun launcherAndAllFourNavigationDestinationsAreReachable() {
        waitForDisplayedText("Proyectos")

        assertNavigationTarget("SHOWS", selected = true)
        assertNavigationTarget("LISTA", selected = false)
        assertNavigationTarget("STEMS", selected = false)
        assertNavigationTarget("AJUSTES", selected = false)

        navigateTo("LISTA")
        waitForDisplayedText("SIN PROYECTO")

        navigateTo("STEMS")
        waitForDisplayedText("SIN PISTA MASTER")

        navigateTo("AJUSTES")
        waitForDisplayedText("Ajustes generales")

        navigateTo("SHOWS")
        waitForDisplayedText("Proyectos")
        composeRule.onNodeWithContentDescription("SHOWS").assertIsSelected()
    }

    @Test
    fun trackTabsNavigateWithUiCreatedFixture() {
        waitForDisplayedText("Proyectos")
        createProjectAndMasterTrack()
        navigateTo("STEMS")

        assertTrackTab("Metrónomo")
        assertTrackTab("Timeline", selected = true)
        assertTrackTab("Consola de stems")

        composeRule.onNodeWithContentDescription("Metrónomo").performClick()
        composeRule.onNodeWithContentDescription("Metrónomo").assertIsSelected()
        composeRule.onNodeWithText("Metrónomo", substring = true).assertExists()

        composeRule.onNodeWithContentDescription("Timeline").performClick()
        composeRule.onNodeWithContentDescription("Timeline").assertIsSelected()
        waitForDisplayedText("PISTA SIN STEMS")

        composeRule.onNodeWithContentDescription("Consola de stems").performClick()
        composeRule.onNodeWithContentDescription("Consola de stems").assertIsSelected()
        waitForDisplayedText("CONSOLA VACÍA")
    }

    @Test
    fun settingsSectionsExposeSelectionAndStableContent() {
        waitForDisplayedText("Proyectos")
        navigateTo("AJUSTES")
        waitForDisplayedText("Ajustes generales")

        assertSettingsTab("GENERAL", selected = true)
        assertSettingsTab("METRÓNOMO")
        assertSettingsTab("STEMS")
        assertSettingsTab("ACERCA DE")

        composeRule.settingsTab("METRÓNOMO").performClick().assertIsSelected()
        waitForDisplayedText("Metrónomo y salida")
        waitForDisplayedText("Selecciona una pista de la playlist", substring = true)

        composeRule.settingsTab("STEMS").performClick().assertIsSelected()
        waitForDisplayedText("Importación de stems")

        composeRule.settingsTab("ACERCA DE").performClick().assertIsSelected()
        waitForDisplayedText("Consola multipista para vivo")
        composeRule.onNodeWithText("BUSCAR ACTUALIZACIONES").assertHasClickAction()

        composeRule.settingsTab("GENERAL").performClick().assertIsSelected()
        waitForDisplayedText("Ajustes generales")
    }

    @Test
    fun portraitAndLandscapeKeepPrimaryNavigationUsable() {
        waitForDisplayedText("Proyectos")
        setOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, Configuration.ORIENTATION_PORTRAIT)
        assertAllNavigationTargetsAreDisplayed()
        assertNavigationCellsFormEqualGrid(portrait = true)
        navigateTo("AJUSTES")
        waitForDisplayedText("Ajustes generales")

        setOrientation(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, Configuration.ORIENTATION_LANDSCAPE)
        assertAllNavigationTargetsAreDisplayed()
        assertNavigationCellsFormEqualGrid(portrait = false)
        navigateTo("SHOWS")
        waitForDisplayedText("Proyectos")
    }

    private fun createProjectAndMasterTrack() {
        composeRule.onNodeWithText("CREAR").performClick()
        composeRule.onNode(hasSetTextAction()).apply {
            performTextClearance()
            performTextInput("Smoke Show")
        }
        composeRule.onNodeWithText("GUARDAR").performClick()
        waitForDisplayedText("Smoke Show")

        navigateTo("LISTA")
        waitForDisplayedText("Playlist vacía")
        composeRule.onNodeWithText("AGREGAR").performClick()
        composeRule.onNode(hasSetTextAction()).apply {
            performTextClearance()
            performTextInput("Smoke Song")
        }
        composeRule.onNodeWithText("GUARDAR").performClick()
        waitForDisplayedText("Smoke Song")
    }

    private fun waitForDisplayedText(text: String, substring: Boolean = false) {
        composeRule.waitUntil(timeoutMillis = 5_000) {
            runCatching {
                composeRule.onAllNodesWithText(text, substring = substring).onFirst().assertIsDisplayed()
            }.isSuccess
        }
    }

    private fun navigateTo(label: String) {
        composeRule.onNodeWithContentDescription(label)
            .performSemanticsAction(SemanticsActions.OnClick)
    }

    private fun assertNavigationTarget(label: String, selected: Boolean) {
        composeRule.onNodeWithContentDescription(label)
            .assertExists()
            .assertHasClickAction()
            .assertWidthIsAtLeast(44.dp)
            .assertHeightIsAtLeast(44.dp)
            .also { if (selected) it.assertIsSelected() else it.assertIsNotSelected() }
    }

    private fun assertTrackTab(label: String, selected: Boolean = false) {
        composeRule.onNodeWithContentDescription(label)
            .assertExists()
            .assertHasClickAction()
            .assertWidthIsAtLeast(44.dp)
            .assertHeightIsAtLeast(44.dp)
            .also { if (selected) it.assertIsSelected() else it.assertIsNotSelected() }
    }

    private fun assertSettingsTab(label: String, selected: Boolean = false) {
        composeRule.settingsTab(label)
            .assertExists()
            .assertHasClickAction()
            .assertHeightIsAtLeast(44.dp)
            .also { if (selected) it.assertIsSelected() else it.assertIsNotSelected() }
    }

    private fun assertAllNavigationTargetsAreDisplayed() {
        listOf("SHOWS", "LISTA", "STEMS", "AJUSTES").forEach { label ->
            composeRule.onNodeWithContentDescription(label)
                .assertIsDisplayed()
                .assertHasClickAction()
                .assertWidthIsAtLeast(44.dp)
                .assertHeightIsAtLeast(44.dp)
        }
    }

    private fun assertNavigationCellsFormEqualGrid(portrait: Boolean) {
        val bounds = listOf("SHOWS", "LISTA", "STEMS", "AJUSTES").map { label ->
            composeRule.onNodeWithContentDescription(label).fetchSemanticsNode().boundsInRoot
        }
        val tolerancePx = 1f
        bounds.drop(1).forEach { cell ->
            check(kotlin.math.abs(cell.width - bounds.first().width) <= tolerancePx) {
                "Navigation cells must have equal widths: $bounds"
            }
            check(kotlin.math.abs(cell.height - bounds.first().height) <= tolerancePx) {
                "Navigation cells must have equal heights: $bounds"
            }
        }
        bounds.zipWithNext().forEach { (previous, next) ->
            if (portrait) {
                check(next.left > previous.left) { "Portrait navigation must be a 4x1 row: $bounds" }
                check(kotlin.math.abs(next.top - previous.top) <= tolerancePx) {
                    "Portrait navigation cells must share a row: $bounds"
                }
            } else {
                check(next.top > previous.top) { "Landscape navigation must be a 1x4 column: $bounds" }
                check(kotlin.math.abs(next.left - previous.left) <= tolerancePx) {
                    "Landscape navigation cells must share a column: $bounds"
                }
            }
        }
    }

    private fun setOrientation(requested: Int, expected: Int) {
        composeRule.activity.requestedOrientation = requested
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.activity.resources.configuration.orientation == expected
        }
        composeRule.waitForIdle()
    }
}

private fun AndroidComposeTestRule<ActivityScenarioRule<MainActivity>, MainActivity>.settingsTab(label: String) =
    onNode(hasText(label) and hasClickAction())

private class CleanLiveTracksStateRule : TestRule {
    override fun apply(base: Statement, description: Description): Statement = object : Statement() {
        override fun evaluate() {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val snapshot = LiveTracksStateSnapshot.capture(context)
            var testFailure: Throwable? = null
            try {
                clearLocalFixture(context)
                base.evaluate()
            } catch (failure: Throwable) {
                testFailure = failure
                throw failure
            } finally {
                try {
                    snapshot.restore()
                } catch (restoreFailure: Throwable) {
                    testFailure?.addSuppressed(restoreFailure) ?: throw restoreFailure
                }
            }
        }
    }

    private fun clearLocalFixture(context: Context) {
        val protectedSourceUris = context.contentResolver.persistedUriPermissions
            .asSequence()
            .filter { it.isReadPermission }
            .map { it.uri.toString() }
            .toSet()
        check(context.getSharedPreferences(INSTRUMENTATION_SAFETY_PREFERENCES, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .putStringSet(INSTRUMENTATION_PROTECTED_SOURCE_URIS, protectedSourceUris)
            .commit())
        repositoryFiles(context).forEach { file ->
            if (file.exists()) check(file.delete()) { "Could not clear ${file.absolutePath}" }
        }
        check(context.getSharedPreferences(UPDATE_PREFERENCES, Context.MODE_PRIVATE).edit().clear().commit())
        check(context.getSharedPreferences(SETTINGS_PREFERENCES, Context.MODE_PRIVATE).edit()
            .clear()
            .putInt("schema_version", 1)
            .putString("language", "SPANISH")
            .putBoolean("automatic_update_checks", false)
            .commit())
    }

    private data class LiveTracksStateSnapshot(
        val files: List<FileSnapshot>,
        val preferences: List<PreferencesSnapshot>,
    ) {
        fun restore() {
            var firstFailure: Throwable? = null
            (files.map { { it.restore() } } + preferences.map { { it.restore() } }).forEach { restore ->
                try {
                    restore()
                } catch (failure: Throwable) {
                    if (firstFailure == null) firstFailure = failure else firstFailure?.addSuppressed(failure)
                }
            }
            firstFailure?.let { throw it }
        }

        companion object {
            fun capture(context: Context) = LiveTracksStateSnapshot(
                files = repositoryFiles(context).map(FileSnapshot::capture),
                preferences = listOf(
                    SETTINGS_PREFERENCES,
                    UPDATE_PREFERENCES,
                    INSTRUMENTATION_SAFETY_PREFERENCES,
                ).map { name ->
                    PreferencesSnapshot.capture(context.getSharedPreferences(name, Context.MODE_PRIVATE))
                },
            )
        }
    }

    private data class FileSnapshot(val file: File, val contents: ByteArray?) {
        fun restore() {
            if (file.exists()) check(file.delete()) { "Could not remove test fixture ${file.absolutePath}" }
            contents?.let { bytes ->
                val parent = requireNotNull(file.parentFile)
                if (!parent.exists()) check(parent.mkdirs()) { "Could not create ${parent.absolutePath}" }
                file.writeBytes(bytes)
            }
        }

        companion object {
            fun capture(file: File) = FileSnapshot(file, file.takeIf(File::isFile)?.readBytes())
        }
    }

    private data class PreferencesSnapshot(
        val preferences: SharedPreferences,
        val values: Map<String, Any>,
    ) {
        fun restore() {
            val editor = preferences.edit().clear()
            values.forEach { (key, value) ->
                when (value) {
                    is Boolean -> editor.putBoolean(key, value)
                    is Float -> editor.putFloat(key, value)
                    is Int -> editor.putInt(key, value)
                    is Long -> editor.putLong(key, value)
                    is String -> editor.putString(key, value)
                    is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
                    else -> error("Unsupported SharedPreferences value for $key: ${value::class.java.name}")
                }
            }
            check(editor.commit()) { "Could not restore SharedPreferences" }
        }

        companion object {
            fun capture(preferences: SharedPreferences) = PreferencesSnapshot(
                preferences = preferences,
                values = preferences.all.mapValues { (_, value) ->
                    if (value is Set<*>) value.toSet() else requireNotNull(value)
                },
            )
        }
    }

    companion object {
        private const val SETTINGS_PREFERENCES = "app_settings"
        private const val UPDATE_PREFERENCES = "app_update_download"
        private const val INSTRUMENTATION_SAFETY_PREFERENCES = "instrumentation_safety"
        private const val INSTRUMENTATION_PROTECTED_SOURCE_URIS = "protected_source_uris"

        private fun repositoryFiles(context: Context) = listOf(
            File(context.filesDir, "library.ltdata"),
            File(context.filesDir, "library.ltdata.bak"),
            File(context.filesDir, "library.ltdata.tmp"),
        )
    }
}
