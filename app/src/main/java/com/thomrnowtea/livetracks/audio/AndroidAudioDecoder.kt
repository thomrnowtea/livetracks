package com.thomrnowtea.livetracks.audio

import android.content.ContentResolver
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.LinkedHashMap
import java.util.UUID
import kotlin.math.roundToInt

/** Converts Android-supported compressed audio into the PCM WAV boundary used by the native engine. */
class AndroidAudioDecoder(
    private val resolver: ContentResolver,
    private val cacheDirectory: File,
) {
    private val decodeLock = Any()
    private val decodedFiles = DecodedAudioCache(MAX_CACHE_ENTRIES, MAX_CACHE_BYTES)
    private var cacheDirectoryCleaned = false

    fun decodedWav(uri: Uri): File {
        val key = uri.toString()
        return synchronized(decodeLock) {
            if (!cacheDirectoryCleaned) {
                cleanupOrphanedFilesOnce()
                cacheDirectoryCleaned = true
            }
            val fingerprint = sourceFingerprint(uri)
            decodedFiles.get(key, fingerprint)
                ?: decode(uri).also { decodedFiles.put(key, fingerprint, it) }
        }
    }

    /** Invalidates both metadata and PCM for a SAF URI before a source is replaced in-place. */
    fun invalidate(uri: Uri) {
        synchronized(decodeLock) {
            decodedFiles.invalidate(uri.toString())
        }
    }

    /** Clears this decoder's bounded PCM cache. Never call from the realtime callback. */
    fun clear() {
        synchronized(decodeLock) {
            decodedFiles.clear()
            cacheDirectory.listFiles()
                ?.asSequence()
                ?.filter(File::isFile)
                ?.filter { isGeneratedDecoderCacheFile(it.name) }
                ?.forEach(File::delete)
        }
    }

    private fun decode(uri: Uri): File {
        require(cacheDirectory.isDirectory || cacheDirectory.mkdirs()) {
            "No se pudo crear el directorio temporal de audio"
        }
        val raw = File(cacheDirectory, "${UUID.randomUUID()}.pcm")
        val wav = File(cacheDirectory, "${UUID.randomUUID()}.wav")
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        var completed = false
        try {
            resolver.openAssetFileDescriptor(uri, "r")?.use { descriptor ->
                if (descriptor.declaredLength >= 0) {
                    extractor.setDataSource(descriptor.fileDescriptor, descriptor.startOffset, descriptor.declaredLength)
                } else {
                    extractor.setDataSource(descriptor.fileDescriptor)
                }
            } ?: error("No se pudo abrir el archivo")
            val trackIndex = (0 until extractor.trackCount).firstOrNull { index ->
                extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: error("El archivo no contiene una pista de audio")
            extractor.selectTrack(trackIndex)
            val inputFormat = extractor.getTrackFormat(trackIndex)
            val mime = inputFormat.getString(MediaFormat.KEY_MIME) ?: error("Formato de audio desconocido")
            val decoder = MediaCodec.createDecoderByType(mime).also { codec = it }
            decoder.configure(inputFormat, null, null, 0)
            decoder.start()

            var sampleRate = inputFormat.intOr(MediaFormat.KEY_SAMPLE_RATE, 0)
            var channels = inputFormat.intOr(MediaFormat.KEY_CHANNEL_COUNT, 0)
            if (sampleRate > 0 && channels > 0) validateOutputFormat(sampleRate, channels)
            var pcmEncoding = inputFormat.intOr(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            var inputEnded = false
            var outputEnded = false
            var pcmBytesWritten = 0L
            var lastProgressNanos = System.nanoTime()
            val info = MediaCodec.BufferInfo()
            BufferedOutputStream(FileOutputStream(raw)).use { output ->
                while (!outputEnded) {
                    var madeProgress = false
                    if (!inputEnded) {
                        val inputIndex = decoder.dequeueInputBuffer(CODEC_TIMEOUT_US)
                        if (inputIndex >= 0) {
                            val buffer = decoder.getInputBuffer(inputIndex) ?: error("Decoder sin buffer de entrada")
                            buffer.clear()
                            val size = extractor.readSampleData(buffer, 0)
                            if (size < 0) {
                                decoder.queueInputBuffer(inputIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputEnded = true
                            } else {
                                decoder.queueInputBuffer(inputIndex, 0, size, extractor.sampleTime.coerceAtLeast(0), 0)
                                extractor.advance()
                            }
                            madeProgress = true
                        }
                    }

                    when (val outputIndex = decoder.dequeueOutputBuffer(info, CODEC_TIMEOUT_US)) {
                        MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val format = decoder.outputFormat
                            sampleRate = format.intOr(MediaFormat.KEY_SAMPLE_RATE, sampleRate)
                            channels = format.intOr(MediaFormat.KEY_CHANNEL_COUNT, channels)
                            pcmEncoding = format.intOr(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                            validateOutputFormat(sampleRate, channels)
                            madeProgress = true
                        }
                        MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                        else -> if (outputIndex >= 0) {
                            try {
                                if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                                    val buffer = decoder.getOutputBuffer(outputIndex)
                                        ?: error("Decoder sin buffer de salida")
                                    require(
                                        info.offset >= 0 &&
                                            info.size >= 0 &&
                                            info.offset <= buffer.capacity() - info.size,
                                    ) {
                                        "El decoder produjo un rango PCM inválido"
                                    }
                                    buffer.position(info.offset)
                                    buffer.limit(info.offset + info.size)
                                    val pcm = buffer.slice().order(ByteOrder.nativeOrder())
                                    val convertedSize = Pcm16Encoder.encodedByteCount(pcm.remaining(), pcmEncoding)
                                    require(pcmBytesWritten + convertedSize <= MAX_PCM_BYTES) {
                                        "El audio decodificado supera el límite actual de 512 MB"
                                    }
                                    Pcm16Encoder.write(pcm, pcmEncoding, output)
                                    pcmBytesWritten += convertedSize
                                }
                                outputEnded = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                                madeProgress = true
                            } finally {
                                decoder.releaseOutputBuffer(outputIndex, false)
                            }
                        }
                    }

                    if (madeProgress) {
                        lastProgressNanos = System.nanoTime()
                    } else {
                        check(System.nanoTime() - lastProgressNanos <= CODEC_STALL_TIMEOUT_NS) {
                            "El decoder de Android dejó de responder"
                        }
                    }
                }
            }
            validateOutputFormat(sampleRate, channels)
            require(pcmBytesWritten > 0L && raw.length() == pcmBytesWritten) {
                "El decoder no produjo audio PCM válido"
            }
            require(pcmBytesWritten % (channels * Short.SIZE_BYTES) == 0L) {
                "El decoder produjo un frame PCM incompleto"
            }
            writeWav(raw, wav, sampleRate, channels)
            completed = true
            return wav
        } finally {
            raw.delete()
            if (!completed) wav.delete()
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun writeWav(raw: File, target: File, sampleRate: Int, channels: Int) {
        val dataSize = raw.length().toInt()
        val blockAlign = channels * Short.SIZE_BYTES
        val header = ByteBuffer.allocate(WAV_HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(36 + dataSize)
            put("WAVEfmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1.toShort())
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(Math.multiplyExact(sampleRate, blockAlign))
            putShort(blockAlign.toShort())
            putShort(16.toShort())
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataSize)
        }.array()
        FileOutputStream(target).use { output ->
            output.write(header)
            raw.inputStream().use { it.copyTo(output) }
            output.fd.sync()
        }
    }

    private fun validateOutputFormat(sampleRate: Int, channels: Int) {
        require(sampleRate in 1..MAX_SAMPLE_RATE) { "Sample rate inválido: $sampleRate" }
        require(channels in 1..2) { "Sólo se admiten archivos mono o estéreo" }
    }

    private fun sourceFingerprint(uri: Uri): SourceFingerprint {
        var size: Long? = null
        var lastModified: Long? = null
        runCatching {
            resolver.query(
                uri,
                arrayOf(OpenableColumns.SIZE, DocumentsContract.Document.COLUMN_LAST_MODIFIED),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    cursor.getColumnIndex(OpenableColumns.SIZE)
                        .takeIf { it >= 0 && !cursor.isNull(it) }
                        ?.let { size = cursor.getLong(it).takeIf { value -> value >= 0L } }
                    cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                        .takeIf { it >= 0 && !cursor.isNull(it) }
                        ?.let { lastModified = cursor.getLong(it).takeIf { value -> value > 0L } }
                }
            }
        }
        if (size == null) {
            runCatching {
                resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        cursor.getColumnIndex(OpenableColumns.SIZE)
                            .takeIf { it >= 0 && !cursor.isNull(it) }
                            ?.let { size = cursor.getLong(it).takeIf { value -> value >= 0L } }
                    }
                }
            }
        }
        if (lastModified != null) return SourceFingerprint(size, lastModified, null)

        // Some cloud/document providers expose neither a trustworthy modification
        // timestamp nor a stable inode. Hash those sources so replacing content at
        // the same URI cannot silently reuse stale PCM.
        val digest = resolver.openInputStream(uri)?.use { input ->
            val sha256 = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(FINGERPRINT_BUFFER_BYTES)
            var consecutiveEmptyReads = 0
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (read == 0) {
                    check(++consecutiveEmptyReads <= MAX_EMPTY_FINGERPRINT_READS) {
                        "El proveedor de audio dejó de responder"
                    }
                } else {
                    consecutiveEmptyReads = 0
                    sha256.update(buffer, 0, read)
                }
            }
            sha256.digest().joinToString(separator = "") { "%02x".format(it) }
        } ?: error("No se pudo leer el archivo de audio")
        return SourceFingerprint(size, null, digest)
    }

    private fun cleanupOrphanedFilesOnce() {
        val canonicalDirectory = runCatching { cacheDirectory.canonicalFile }.getOrElse { return }
        synchronized(CACHE_CLEANUP_LOCK) {
            if (!CLEANED_CACHE_DIRECTORIES.add(canonicalDirectory.path)) return
            canonicalDirectory.listFiles()
                ?.asSequence()
                ?.filter(File::isFile)
                ?.filter { isGeneratedDecoderCacheFile(it.name) }
                ?.forEach { it.delete() }
        }
    }

    private fun MediaFormat.intOr(key: String, fallback: Int): Int =
        if (containsKey(key)) getInteger(key) else fallback

    private companion object {
        const val CODEC_TIMEOUT_US = 10_000L
        const val CODEC_STALL_TIMEOUT_NS = 15_000_000_000L
        const val MAX_PCM_BYTES = 512L * 1024L * 1024L - 44L
        const val MAX_CACHE_BYTES = 512L * 1024L * 1024L
        const val MAX_CACHE_ENTRIES = 16
        const val MAX_SAMPLE_RATE = 768_000
        const val WAV_HEADER_BYTES = 44
        const val FINGERPRINT_BUFFER_BYTES = 64 * 1024
        const val MAX_EMPTY_FINGERPRINT_READS = 32
        val CACHE_CLEANUP_LOCK = Any()
        val CLEANED_CACHE_DIRECTORIES = mutableSetOf<String>()
    }
}

internal data class SourceFingerprint(
    val size: Long?,
    val lastModified: Long?,
    val contentDigest: String?,
)

/** Process-local LRU which owns and deletes every decoded WAV it receives. */
internal class DecodedAudioCache(
    private val maxEntries: Int,
    private val maxBytes: Long,
) {
    private data class Entry(
        val fingerprint: SourceFingerprint,
        val file: File,
        val bytes: Long,
    )

    private val entries = LinkedHashMap<String, Entry>(16, 0.75f, true)
    private var bytes = 0L

    init {
        require(maxEntries > 0)
        require(maxBytes > 0L)
    }

    @Synchronized
    fun get(key: String, fingerprint: SourceFingerprint): File? {
        val entry = entries[key] ?: return null
        if (entry.fingerprint != fingerprint || !isUsableWav(entry.file)) {
            entries.remove(key)
            discard(entry)
            return null
        }
        return entry.file
    }

    @Synchronized
    fun put(key: String, fingerprint: SourceFingerprint, file: File) {
        require(isUsableWav(file)) { "El WAV decodificado no es utilizable" }
        entries.remove(key)?.also(::discard)
        val entry = Entry(fingerprint, file, file.length())
        entries[key] = entry
        bytes = Math.addExact(bytes, entry.bytes)
        trim(protectedKey = key)
    }

    @Synchronized
    fun invalidate(key: String) {
        entries.remove(key)?.also(::discard)
    }

    @Synchronized
    fun clear() {
        entries.values.forEach(::discard)
        entries.clear()
        bytes = 0L
    }

    private fun trim(protectedKey: String) {
        while (entries.size > maxEntries || bytes > maxBytes) {
            val victim = entries.entries.firstOrNull { it.key != protectedKey } ?: break
            entries.remove(victim.key)
            discard(victim.value)
        }
    }

    private fun discard(entry: Entry) {
        bytes = (bytes - entry.bytes).coerceAtLeast(0L)
        entry.file.delete()
    }

    private fun isUsableWav(file: File): Boolean {
        if (!file.isFile || file.length() <= WAV_HEADER_BYTES) return false
        return runCatching {
            file.inputStream().buffered().use { input ->
                val header = ByteArray(12)
                input.read(header) == header.size &&
                    header.copyOfRange(0, 4).contentEquals(RIFF_BYTES) &&
                    header.copyOfRange(8, 12).contentEquals(WAVE_BYTES)
            }
        }.getOrDefault(false)
    }

    private companion object {
        const val WAV_HEADER_BYTES = 44L
        val RIFF_BYTES = "RIFF".toByteArray(Charsets.US_ASCII)
        val WAVE_BYTES = "WAVE".toByteArray(Charsets.US_ASCII)
    }
}

internal fun isGeneratedDecoderCacheFile(name: String): Boolean =
    GENERATED_DECODER_CACHE_FILE.matches(name)

private val GENERATED_DECODER_CACHE_FILE = Regex(
    "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\\.(pcm|wav)",
)

/** Pure PCM conversion boundary, kept internal so every supported decoder encoding is unit-testable. */
internal object Pcm16Encoder {
    fun encodedByteCount(inputBytes: Int, encoding: Int): Long {
        val bytesPerSample = when (encoding) {
            AudioFormat.ENCODING_PCM_8BIT -> 1
            AudioFormat.ENCODING_PCM_16BIT -> 2
            AudioFormat.ENCODING_PCM_24BIT_PACKED -> 3
            AudioFormat.ENCODING_PCM_FLOAT, AudioFormat.ENCODING_PCM_32BIT -> 4
            else -> error("Formato PCM del decoder no compatible: $encoding")
        }
        require(inputBytes % bytesPerSample == 0) { "El decoder produjo una muestra PCM incompleta" }
        return Math.multiplyExact(inputBytes.toLong() / bytesPerSample, Short.SIZE_BYTES.toLong())
    }

    fun write(input: ByteBuffer, encoding: Int, output: OutputStream) {
        encodedByteCount(input.remaining(), encoding)
        when (encoding) {
            AudioFormat.ENCODING_PCM_16BIT -> {
                val bytes = ByteArray(input.remaining())
                input.get(bytes)
                output.write(bytes)
            }
            AudioFormat.ENCODING_PCM_FLOAT -> while (input.hasRemaining()) {
                val sample = input.float
                val value = when {
                    sample.isNaN() -> 0
                    sample <= -1f -> Short.MIN_VALUE.toInt()
                    sample >= 1f -> Short.MAX_VALUE.toInt()
                    else -> (sample * Short.MAX_VALUE).roundToInt()
                }
                output.write(value and 0xFF)
                output.write(value ushr 8 and 0xFF)
            }
            AudioFormat.ENCODING_PCM_8BIT -> while (input.hasRemaining()) {
                val value = ((input.get().toInt() and 0xFF) - 128) shl 8
                output.write(value and 0xFF)
                output.write(value ushr 8 and 0xFF)
            }
            AudioFormat.ENCODING_PCM_24BIT_PACKED -> while (input.hasRemaining()) {
                input.get() // Discard the least-significant byte when reducing 24 -> 16 bit.
                output.write(input.get().toInt() and 0xFF)
                output.write(input.get().toInt() and 0xFF)
            }
            AudioFormat.ENCODING_PCM_32BIT -> while (input.hasRemaining()) {
                val value = input.int shr 16
                output.write(value and 0xFF)
                output.write(value ushr 8 and 0xFF)
            }
        }
    }
}
