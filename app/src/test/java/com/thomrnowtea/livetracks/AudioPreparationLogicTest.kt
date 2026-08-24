package com.thomrnowtea.livetracks

import com.thomrnowtea.livetracks.audio.EngineDiagnostics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioPreparationLogicTest {
    @Test
    fun `an older project snapshot can never replace a newer pending save`() {
        assertTrue(shouldReplacePendingSave(currentRevision = null, candidateRevision = 1))
        assertTrue(shouldReplacePendingSave(currentRevision = 4, candidateRevision = 5))
        assertFalse(shouldReplacePendingSave(currentRevision = 5, candidateRevision = 5))
        assertFalse(shouldReplacePendingSave(currentRevision = 6, candidateRevision = 5))
    }

    @Test
    fun `save drain retries only when a newer revision arrived after failure`() {
        assertFalse(shouldContinueSaveDrain(pendingRevision = null, failedRevision = 7))
        assertFalse(shouldContinueSaveDrain(pendingRevision = 7, failedRevision = 7))
        assertTrue(shouldContinueSaveDrain(pendingRevision = 8, failedRevision = 7))
        assertTrue(shouldContinueSaveDrain(pendingRevision = 8, failedRevision = null))
    }

    @Test
    fun `only orphaned SAF grants are released`() {
        val persisted = setOf("content://audio/drums", "content://audio/old", "content://audio/undo")
        val referenced = setOf("content://audio/drums", "content://audio/undo")

        assertEquals(setOf("content://audio/old"), unusedPersistedSourceUris(persisted, referenced))
    }

    @Test
    fun `content source requires a persisted read grant`() {
        assertFalse(sourceUriHasDurableReadAccess("content", hasPersistedReadGrant = false))
        assertFalse(sourceUriHasDurableReadAccess("CONTENT", hasPersistedReadGrant = false))
        assertTrue(sourceUriHasDurableReadAccess("content", hasPersistedReadGrant = true))
    }

    @Test
    fun `non content source is durable without a SAF grant`() {
        assertTrue(sourceUriHasDurableReadAccess("file", hasPersistedReadGrant = false))
        assertTrue(sourceUriHasDurableReadAccess(null, hasPersistedReadGrant = false))
    }

    @Test
    fun `audio preparation requires both generation and selection to match`() {
        assertTrue(audioPreparationIsCurrent(7, 7, "project/song", "project/song"))
        assertFalse(audioPreparationIsCurrent(7, 8, "project/song", "project/song"))
        assertFalse(audioPreparationIsCurrent(7, 7, "project/old", "project/new"))
    }

    @Test
    fun `completion advances even when a very short logical region was never observed playing`() {
        val diagnostics = EngineDiagnostics(
            toneEnabled = false,
            renderedFrames = 1,
            durationFrames = 1,
        )

        assertTrue(shouldAdvanceAfterNaturalCompletion("project/empty", "project/empty", diagnostics))
    }

    @Test
    fun `completion from a superseded selection is ignored`() {
        val diagnostics = EngineDiagnostics(
            toneEnabled = false,
            renderedFrames = 48_000,
            durationFrames = 48_000,
        )

        assertFalse(shouldAdvanceAfterNaturalCompletion("project/old", "project/new", diagnostics))
    }

    @Test
    fun `paused or incomplete transport does not advance`() {
        assertFalse(
            shouldAdvanceAfterNaturalCompletion(
                "project/song",
                "project/song",
                EngineDiagnostics(toneEnabled = false, renderedFrames = 23_999, durationFrames = 24_000),
            ),
        )
        assertFalse(
            shouldAdvanceAfterNaturalCompletion(
                expectedSelectionKey = null,
                currentSelectionKey = "project/song",
                diagnostics = EngineDiagnostics(toneEnabled = false, renderedFrames = 24_000, durationFrames = 24_000),
            ),
        )
        assertFalse(
            shouldAdvanceAfterNaturalCompletion(
                expectedSelectionKey = "project/song",
                currentSelectionKey = "project/song",
                diagnostics = EngineDiagnostics(toneEnabled = true, renderedFrames = 24_000, durationFrames = 24_000),
            ),
        )
        assertFalse(
            shouldAdvanceAfterNaturalCompletion(
                expectedSelectionKey = "project/empty",
                currentSelectionKey = "project/empty",
                diagnostics = EngineDiagnostics(toneEnabled = false, renderedFrames = 0, durationFrames = 0),
            ),
        )
    }
}
