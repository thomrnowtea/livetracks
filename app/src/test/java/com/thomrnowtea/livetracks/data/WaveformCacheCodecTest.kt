package com.thomrnowtea.livetracks.data

import com.thomrnowtea.livetracks.domain.SourceMetadata
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class WaveformCacheCodecTest {
    @Test
    fun `round trip preserves fingerprint metadata and peaks`() {
        val expected = CachedWaveform(
            sourceUri = "content://audio/demo.wav",
            sourceSize = 123_456,
            sourceModifiedAt = 987_654,
            metadata = SourceMetadata(channelCount = 2, sampleRate = 48_000, durationFrames = 96_000),
            peaks = listOf(0f, .25f, .75f, 1f),
        )
        val bytes = ByteArrayOutputStream().also { WaveformCacheCodec.write(expected, it) }.toByteArray()
        assertEquals(expected, WaveformCacheCodec.read(ByteArrayInputStream(bytes)))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `corrupt cache is rejected`() {
        WaveformCacheCodec.read(ByteArrayInputStream(byteArrayOf(0, 1, 2, 3)))
    }

    @Test
    fun `checksum rejects a structurally valid waveform mutation`() {
        val entry = CachedWaveform(
            "content://audio/demo.wav",
            100,
            200,
            SourceMetadata(2, 48_000, 96_000),
            listOf(.25f, .5f),
        )
        val bytes = ByteArrayOutputStream().also { WaveformCacheCodec.write(entry, it) }.toByteArray()
        bytes[20] = (bytes[20].toInt() xor 1).toByte()

        assertThrows(IllegalArgumentException::class.java) {
            WaveformCacheCodec.read(ByteArrayInputStream(bytes))
        }
    }

    @Test
    fun `non finite peaks are rejected before caching`() {
        val entry = CachedWaveform(
            "content://audio/demo.wav",
            100,
            200,
            SourceMetadata(2, 48_000, 96_000),
            listOf(Float.NaN),
        )

        assertThrows(IllegalArgumentException::class.java) {
            WaveformCacheCodec.write(entry, ByteArrayOutputStream())
        }
    }
}
