package com.thomrnowtea.livetracks.audio

import android.media.AudioFormat
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioBoundaryTest {
    @Test
    fun `PCM encoder converts signed boundaries without wraparound`() {
        val floatInput = ByteBuffer.allocate(4 * Float.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN).apply {
            putFloat(-1f)
            putFloat(0f)
            putFloat(1f)
            putFloat(Float.NaN)
            flip()
        }

        assertArrayEquals(
            byteArrayOf(0x00, 0x80.toByte(), 0x00, 0x00, 0xFF.toByte(), 0x7F, 0x00, 0x00),
            encode(floatInput, AudioFormat.ENCODING_PCM_FLOAT),
        )

        val unsigned8 = ByteBuffer.wrap(byteArrayOf(0x00, 0x80.toByte(), 0xFF.toByte()))
        assertArrayEquals(
            byteArrayOf(0x00, 0x80.toByte(), 0x00, 0x00, 0x00, 0x7F),
            encode(unsigned8, AudioFormat.ENCODING_PCM_8BIT),
        )
    }

    @Test
    fun `PCM encoder keeps the most significant little endian bytes`() {
        val packed24 = ByteBuffer.wrap(
            byteArrayOf(0x56, 0x34, 0x12, 0xAA.toByte(), 0xCC.toByte(), 0xED.toByte()),
        ).order(ByteOrder.LITTLE_ENDIAN)
        assertArrayEquals(
            byteArrayOf(0x34, 0x12, 0xCC.toByte(), 0xED.toByte()),
            encode(packed24, AudioFormat.ENCODING_PCM_24BIT_PACKED),
        )

        val signed32 = ByteBuffer.allocate(2 * Int.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(0x12345678)
            putInt(0xEDCCBA98.toInt())
            flip()
        }
        assertArrayEquals(
            byteArrayOf(0x34, 0x12, 0xCC.toByte(), 0xED.toByte()),
            encode(signed32, AudioFormat.ENCODING_PCM_32BIT),
        )
    }

    @Test
    fun `PCM encoder rejects incomplete samples before writing`() {
        val output = ByteArrayOutputStream()
        assertThrows(IllegalArgumentException::class.java) {
            Pcm16Encoder.write(
                ByteBuffer.wrap(byteArrayOf(1, 2, 3)).order(ByteOrder.LITTLE_ENDIAN),
                AudioFormat.ENCODING_PCM_FLOAT,
                output,
            )
        }
        assertEquals(0, output.size())
    }

    @Test
    fun `voice cue names preserve UUIDs and disambiguate sanitized IDs`() {
        val uuid = "8da91b92-3c34-4e48-bc2e-8921be263e43"
        assertEquals("$uuid.wav", voiceCueFileName(uuid))

        val first = voiceCueFileName("section/a")
        val second = voiceCueFileName("sectiona")
        assertNotEquals(first, second)
        assertEquals(first, voiceCueFileName("section/a"))
        assertNotEquals(voiceCueFileName(""), voiceCueFileName("***"))
    }

    @Test
    fun `decoder cleanup only recognizes its UUID PCM and WAV artifacts`() {
        val id = "8da91b92-3c34-4e48-bc2e-8921be263e43"
        assertTrue(isGeneratedDecoderCacheFile("$id.pcm"))
        assertTrue(isGeneratedDecoderCacheFile("$id.wav"))
        assertFalse(isGeneratedDecoderCacheFile("recording.wav"))
        assertFalse(isGeneratedDecoderCacheFile("$id.tmp"))
        assertFalse(isGeneratedDecoderCacheFile("../$id.wav"))
    }

    @Test
    fun `decoded cache rejects changed content at the same URI and deletes stale PCM`() {
        val directory = Files.createTempDirectory("livetracks-decoder-cache").toFile()
        val cache = DecodedAudioCache(maxEntries = 4, maxBytes = 1_024)
        val original = validWav(directory, "original.wav", payloadBytes = 20)
        val originalFingerprint = SourceFingerprint(64L, null, "first-content")
        val replacementFingerprint = SourceFingerprint(64L, null, "replacement-content")

        cache.put("content://provider/same-uri", originalFingerprint, original)
        assertSame(original, cache.get("content://provider/same-uri", originalFingerprint))

        assertNull(cache.get("content://provider/same-uri", replacementFingerprint))
        assertFalse("stale decoded PCM must be deleted", original.exists())

        val replacement = validWav(directory, "replacement.wav", payloadBytes = 20)
        cache.put("content://provider/same-uri", replacementFingerprint, replacement)
        assertSame(replacement, cache.get("content://provider/same-uri", replacementFingerprint))
        cache.clear()
        assertFalse(replacement.exists())
        directory.delete()
    }

    @Test
    fun `decoded cache evicts least recently used entry and deletes its file`() {
        val directory = Files.createTempDirectory("livetracks-decoder-lru").toFile()
        val cache = DecodedAudioCache(maxEntries = 2, maxBytes = 1_024)
        val first = validWav(directory, "first.wav", payloadBytes = 20)
        val second = validWav(directory, "second.wav", payloadBytes = 20)
        val third = validWav(directory, "third.wav", payloadBytes = 20)
        val fingerprint = SourceFingerprint(64L, 1L, null)
        cache.put("first", fingerprint, first)
        cache.put("second", fingerprint, second)
        assertSame(first, cache.get("first", fingerprint)) // first becomes most recently used

        cache.put("third", fingerprint, third)

        assertTrue(first.exists())
        assertFalse("least recently used WAV must be deleted", second.exists())
        assertTrue(third.exists())
        cache.clear()
        directory.delete()
    }

    @Test
    fun `decoded cache enforces byte limit without deleting the file being returned`() {
        val directory = Files.createTempDirectory("livetracks-decoder-bytes").toFile()
        val cache = DecodedAudioCache(maxEntries = 8, maxBytes = 100)
        val first = validWav(directory, "first.wav", payloadBytes = 20)
        val second = validWav(directory, "second.wav", payloadBytes = 20)
        val fingerprint = SourceFingerprint(64L, 1L, null)
        cache.put("first", fingerprint, first)

        cache.put("second", fingerprint, second)

        assertFalse(first.exists())
        assertTrue("newly decoded WAV must survive until its caller opens it", second.exists())
        assertSame(second, cache.get("second", fingerprint))
        cache.clear()
        directory.delete()
    }

    private fun encode(input: ByteBuffer, encoding: Int): ByteArray =
        ByteArrayOutputStream().also { Pcm16Encoder.write(input, encoding, it) }.toByteArray()

    private fun validWav(directory: File, name: String, payloadBytes: Int): File =
        File(directory, name).apply {
            val bytes = ByteArray(44 + payloadBytes)
            "RIFF".toByteArray().copyInto(bytes, destinationOffset = 0)
            "WAVE".toByteArray().copyInto(bytes, destinationOffset = 8)
            writeBytes(bytes)
        }
}
