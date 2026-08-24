package com.thomrnowtea.livetracks.data

import com.thomrnowtea.livetracks.domain.MasterTrack
import com.thomrnowtea.livetracks.domain.MetronomeSettings
import com.thomrnowtea.livetracks.domain.Project
import com.thomrnowtea.livetracks.domain.SourceMetadata
import com.thomrnowtea.livetracks.domain.Track
import com.thomrnowtea.livetracks.domain.TrackType
import com.thomrnowtea.livetracks.domain.TimelineMarker
import com.thomrnowtea.livetracks.domain.TimelineMarkerKind
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

interface ProjectRepository {
    suspend fun getProjects(): List<Project>
    suspend fun replaceProjects(projects: List<Project>)
}

class FileProjectRepository(
    private val target: File,
    private val codec: ProjectStoreCodec = ProjectStoreCodec(),
) : ProjectRepository {
    private val mutex = Mutex()
    private val absoluteTarget = target.absoluteFile
    private val directory = requireNotNull(absoluteTarget.parentFile)
    private val temporary = File(directory, "${absoluteTarget.name}.tmp")
    private val backup = File(directory, "${absoluteTarget.name}.bak")

    override suspend fun getProjects(): List<Project> = mutex.withLock {
        withContext(Dispatchers.IO) {
            if (!absoluteTarget.exists() && !temporary.exists() && !backup.exists()) return@withContext emptyList()
            val pending = temporary.takeIf(File::isFile)?.let(::decodeCandidate)
            if (pending?.isSuccess == true) return@withContext pending.getOrThrow()
            if (pending?.isFailure == true) temporary.delete()
            val primary = absoluteTarget.takeIf(File::isFile)?.let(::decodeCandidate)
            if (primary?.isSuccess == true) {
                return@withContext primary.getOrThrow()
            }
            val recovered = backup.takeIf(File::isFile)?.let(::decodeCandidate)
            if (recovered?.isSuccess == true) return@withContext recovered.getOrThrow()
            primary?.getOrThrow()
            throw IllegalArgumentException("No valid project library copy is available")
        }
    }

    override suspend fun replaceProjects(projects: List<Project>): Unit = mutex.withLock {
        withContext(Dispatchers.IO) {
            val encoded = codec.encode(projects)
            check(directory.mkdirs() || directory.isDirectory) {
                "Project library directory is unavailable"
            }
            if (absoluteTarget.isFile && decodeCandidate(absoluteTarget).isSuccess) {
                val backupTemp = File(directory, "${backup.name}.tmp")
                Files.copy(absoluteTarget.toPath(), backupTemp.toPath(), StandardCopyOption.REPLACE_EXISTING)
                sync(backupTemp)
                moveReplacing(backupTemp, backup)
            }
            FileOutputStream(temporary).use { output ->
                output.write(encoded.toByteArray(Charsets.UTF_8))
                output.fd.sync()
            }
            moveReplacing(temporary, absoluteTarget)
        }
    }

    private fun decodeCandidate(file: File): Result<List<Project>> =
        runCatching {
            require(file.length() <= MAX_LIBRARY_FILE_BYTES) { "Project library is too large" }
            codec.decode(file.readText(Charsets.UTF_8))
        }

    private fun sync(file: File) {
        FileOutputStream(file, true).use { it.fd.sync() }
    }

    private fun moveReplacing(from: File, to: File) {
        try {
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private companion object {
        const val MAX_LIBRARY_FILE_BYTES = 64L * 1024L * 1024L
    }
}

class ProjectStoreCodec {
    fun encode(projects: List<Project>): String {
        val snapshot = projects.map { project ->
            project.copy(playlist = project.playlist.map { master ->
                master.copy(tracks = master.tracks.toList(), markers = master.markers.toList())
            })
        }
        require(snapshot.map(Project::id).distinct().size == snapshot.size) { "Duplicate project id" }
        val payload = buildString {
            appendLine("LIVETRACKS\t$SCHEMA_VERSION")
            snapshot.forEach { project ->
                appendLine(listOf("PROJECT", field(project.id), field(project.name), project.masterGainDb, project.masterPan) + encodeMetronome(project.defaultMetronome))
                project.playlist.forEach { master ->
                    appendLine(
                        (listOf("MASTER", field(master.id), field(master.name), master.gainDb, master.pan, master.metronomeOverride != null) +
                            encodeMetronome(master.metronomeOverride ?: project.defaultMetronome) +
                            listOf(master.tempoGridVisible, optionalField(master.clickReferenceTrackId))).joinToString("\t"),
                    )
                    master.tracks.forEach { appendLine(encodeTrack(it)) }
                    master.markers.forEach { appendLine(encodeMarker(it)) }
                    appendLine("ENDMASTER")
                }
                appendLine("ENDPROJECT")
            }
        }
        require(payload.length <= MAX_LIBRARY_CHARS) { "Project library is too large" }
        require(payload.count { it == '\n' } + 1 <= MAX_LIBRARY_RECORDS) { "Project library has too many records" }
        return payload + "CHECKSUM\t${sha256(payload)}\n"
    }

    private fun StringBuilder.appendLine(fields: List<Any>) = appendLine(fields.joinToString("\t"))

    fun decode(text: String): List<Project> {
        require(text.length <= MAX_LIBRARY_CHARS) { "Project library is too large" }
        val rawLines = text.lineSequence().filter(String::isNotBlank).toList()
        require(rawLines.size <= MAX_LIBRARY_RECORDS) { "Project library has too many records" }
        val header = rawLines.firstOrNull()?.split('\t')
        val schema = header?.takeIf { it.size == 2 && it[0] == "LIVETRACKS" }?.get(1)?.toIntOrNull()
            ?: throw IllegalArgumentException("Unsupported library schema")
        require(schema in 1..SCHEMA_VERSION) { "Unsupported library schema" }
        val lines = if (schema == SCHEMA_VERSION) verifiedCurrentLines(text) else rawLines
        val projects = if (schema >= 3) decodeModern(lines, schema) else migrateLegacy(lines, schema)
        require(projects.map(Project::id).distinct().size == projects.size) { "Duplicate project id" }
        return projects
    }

    private fun verifiedCurrentLines(text: String): List<String> {
        val lines = text.split('\n')
        require(lines.lastOrNull()?.isEmpty() == true) { "Missing project library checksum terminator" }
        val records = lines.dropLast(1)
        require(records.none(String::isBlank)) { "Blank records are not allowed" }
        val checksumRecord = records.lastOrNull()?.split('\t')
        require(checksumRecord?.size == 2 && checksumRecord[0] == "CHECKSUM" && SHA_256.matches(checksumRecord[1])) {
            "Missing project library checksum"
        }
        val payloadLines = records.dropLast(1)
        val payload = payloadLines.joinToString("\n", postfix = "\n")
        require(MessageDigest.isEqual(sha256(payload).hexToBytes(), checksumRecord[1].hexToBytes())) {
            "Project library checksum mismatch"
        }
        return payloadLines
    }

    private fun decodeModern(lines: List<String>, schema: Int): List<Project> {
        val projects = mutableListOf<Project>()
        var index = 1
        while (index < lines.size) {
            val projectFields = lines[index++].split('\t')
            require(projectFields.size == 11 && projectFields[0] == "PROJECT") { "Corrupt project record" }
            val playlist = mutableListOf<MasterTrack>()
            while (index < lines.size && lines[index] != "ENDPROJECT") {
                val masterFields = lines[index++].split('\t')
                val expectedMasterSize = if (schema >= 6) 14 else 12
                require(masterFields.size == expectedMasterSize && masterFields[0] == "MASTER") { "Corrupt master record" }
                val tracks = mutableListOf<Track>()
                val markers = mutableListOf<TimelineMarker>()
                while (index < lines.size && lines[index] != "ENDMASTER") {
                    val line = lines[index++]
                    if (schema >= 5 && line.startsWith("MARKER\t")) markers += decodeMarker(line) else tracks += decodeTrack(line, schema)
                }
                require(index < lines.size && lines[index++] == "ENDMASTER") { "Missing master terminator" }
                val hasOverride = masterFields[5].toBooleanStrict()
                playlist += MasterTrack(
                    id = unfield(masterFields[1]),
                    name = unfield(masterFields[2]),
                    tracks = tracks,
                    gainDb = masterFields[3].toFloat(),
                    pan = masterFields[4].toFloat(),
                    metronomeOverride = if (hasOverride) decodeMetronome(masterFields, 6) else null,
                    markers = markers,
                    tempoGridVisible = if (schema >= 6) masterFields[12].toBooleanStrict() else true,
                    clickReferenceTrackId = if (schema >= 6) optionalUnfield(masterFields[13])?.takeIf { id -> tracks.any { it.id == id } } else null,
                )
            }
            require(index < lines.size && lines[index++] == "ENDPROJECT") { "Missing project terminator" }
            projects += Project(
                id = unfield(projectFields[1]),
                name = unfield(projectFields[2]),
                playlist = playlist,
                masterGainDb = projectFields[3].toFloat(),
                masterPan = projectFields[4].toFloat(),
                defaultMetronome = decodeMetronome(projectFields, 5),
            )
        }
        return projects
    }

    private fun migrateLegacy(lines: List<String>, schema: Int): List<Project> {
        val projects = mutableListOf<Project>()
        var index = 1
        while (index < lines.size) {
            val song = lines[index++].split('\t')
            val expected = if (schema == 1) 6 else 9
            require(song.size == expected && song[0] == "SONG") { "Corrupt song record" }
            val tracks = mutableListOf<Track>()
            while (index < lines.size && lines[index] != "END") tracks += decodeTrack(lines[index++], schema)
            require(index < lines.size && lines[index++] == "END") { "Missing song terminator" }
            val legacyMetronome = MetronomeSettings(
                enabled = if (schema == 1) false else song[6].toBooleanStrict(),
                bpm = song[3].toDouble(),
                numerator = song[4].toInt(),
                denominator = song[5].toInt(),
                gainDb = if (schema == 1) -12f else song[7].toFloat(),
                mainEnabled = if (schema == 1) false else song[8].toBooleanStrict(),
            )
            val id = unfield(song[1])
            projects += Project(
                id = id,
                name = unfield(song[2]),
                playlist = listOf(MasterTrack("$id-master-1", "Pista 01", tracks, metronomeOverride = legacyMetronome)),
            )
        }
        return projects
    }

    private fun encodeMetronome(value: MetronomeSettings): List<Any> = listOf(
        value.enabled, value.bpm, value.numerator, value.denominator, value.gainDb, value.mainEnabled,
    )

    private fun decodeMetronome(fields: List<String>, start: Int) = MetronomeSettings(
        enabled = fields[start].toBooleanStrict(), bpm = fields[start + 1].toDouble(),
        numerator = fields[start + 2].toInt(), denominator = fields[start + 3].toInt(),
        gainDb = fields[start + 4].toFloat(), mainEnabled = fields[start + 5].toBooleanStrict(),
    )

    private fun encodeTrack(track: Track): String = listOf(
        "TRACK", field(track.id), field(track.name), optionalField(track.sourceUri),
        track.sourceMetadata?.channelCount ?: -1, track.sourceMetadata?.sampleRate ?: -1,
        track.sourceMetadata?.durationFrames ?: -1, track.sourceStartFrame, track.sourceEndFrameExclusive ?: -1,
        track.startOffsetFrames, track.gainDb, track.pan,
        track.muted, track.soloed, track.enabled, track.mainSendDb, track.monitorSendDb, track.type.name,
    ).joinToString("\t")

    private fun encodeMarker(marker: TimelineMarker): String = listOf(
        "MARKER", field(marker.id), field(marker.label), marker.positionFrames, marker.kind.name,
        marker.voiceCueEnabled, marker.voiceLeadBeats,
    ).joinToString("\t")

    private fun decodeMarker(line: String): TimelineMarker {
        val value = line.split('\t')
        require(value.size == 7 && value[0] == "MARKER") { "Corrupt marker record" }
        return TimelineMarker(
            id = unfield(value[1]),
            label = unfield(value[2]),
            positionFrames = value[3].toLong(),
            kind = TimelineMarkerKind.valueOf(value[4]),
            voiceCueEnabled = value[5].toBooleanStrict(),
            voiceLeadBeats = value[6].toInt(),
        )
    }

    private fun decodeTrack(line: String, schema: Int): Track {
        val value = line.split('\t')
        val expectedSize = if (schema >= 4) 18 else 16
        require(value.size == expectedSize && value[0] == "TRACK") { "Corrupt track record" }
        val channels = value[4].toInt()
        val modern = value.size == 18
        val offsetIndex = if (modern) 9 else 7
        return Track(
            id = unfield(value[1]), name = unfield(value[2]), sourceUri = optionalUnfield(value[3]),
            sourceMetadata = if (channels < 0) null else SourceMetadata(channels, value[5].toInt(), value[6].toLong()),
            sourceStartFrame = if (modern) value[7].toLong() else 0,
            sourceEndFrameExclusive = if (modern) value[8].toLong().takeIf { it >= 0 } else null,
            startOffsetFrames = value[offsetIndex].toLong(), gainDb = value[offsetIndex + 1].toFloat(), pan = value[offsetIndex + 2].toFloat(),
            muted = value[offsetIndex + 3].toBooleanStrict(), soloed = value[offsetIndex + 4].toBooleanStrict(), enabled = value[offsetIndex + 5].toBooleanStrict(),
            mainSendDb = value[offsetIndex + 6].toFloat(), monitorSendDb = value[offsetIndex + 7].toFloat(), type = TrackType.valueOf(value[offsetIndex + 8]),
        )
    }

    private fun field(value: String) = Base64.getUrlEncoder().withoutPadding().encodeToString(value.toByteArray())
    private fun unfield(value: String): String = Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(Base64.getUrlDecoder().decode(value)))
        .toString()
    private fun optionalField(value: String?) = value?.let(::field) ?: "-"
    private fun optionalUnfield(value: String) = value.takeUnless { it == "-" }?.let(::unfield)

    private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

    private fun String.hexToBytes(): ByteArray =
        ByteArray(length / 2) { index -> substring(index * 2, index * 2 + 2).toInt(16).toByte() }

    companion object {
        const val SCHEMA_VERSION = 7
        private const val MAX_LIBRARY_CHARS = 64 * 1024 * 1024
        private const val MAX_LIBRARY_RECORDS = 100_000
        private val SHA_256 = Regex("^[0-9a-f]{64}$")
    }
}
