package com.thomrnowtea.livetracks.domain

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class TrackSafetyTest {
    @Test(expected = IllegalArgumentException::class)
    fun `click reference cannot point to a stem that can reach main`() {
        val unsafe = Track.create("unsafe", "Unsafe click", TrackType.MUSIC)

        MasterTrack("master", "Song", tracks = listOf(unsafe), clickReferenceTrackId = unsafe.id)
    }

    @Test
    fun `click never routes to main by default`() {
        val click = Track.create("click", "Click", TrackType.CLICK)
        assertEquals(SILENCE_DB, click.mainSendDb)
        assertEquals(0f, click.monitorSendDb)
    }

    @Test
    fun `cue never routes to main by default`() {
        val cue = Track.create("cue", "Verse", TrackType.CUE)
        assertEquals(SILENCE_DB, cue.mainSendDb)
    }

    @Test
    fun `invalid persisted source uri is rejected`() {
        assertThrows(IllegalArgumentException::class.java) {
            Track.create("stem", "Stem", sourceUri = "file:///sdcard/unpersistable.wav")
        }
    }

    @Test
    fun `invalid source metadata is rejected before duration math`() {
        assertThrows(IllegalArgumentException::class.java) { SourceMetadata(0, 48_000, 100) }
        assertThrows(IllegalArgumentException::class.java) { SourceMetadata(2, 0, 100) }
        assertThrows(IllegalArgumentException::class.java) { SourceMetadata(2, 48_000, -1) }
    }

    @Test
    fun `usb channel mapping cannot be mutated through constructor or getter`() {
        val source = intArrayOf(0, 1, 2)
        val mode = OutputMode.UsbMultichannel(source)
        source[0] = 9
        mode.outputChannels[1] = 9

        assertArrayEquals(intArrayOf(0, 1, 2), mode.outputChannels)
        assertEquals(OutputMode.UsbMultichannel(intArrayOf(0, 1, 2)), mode)
    }
}
