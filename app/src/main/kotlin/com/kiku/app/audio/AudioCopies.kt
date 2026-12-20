package com.kiku.app.audio

import com.kiku.core.Stream
import com.kiku.pipeline.asr.AudioSource
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardOpenOption.CREATE_NEW

/** Processed copies are local only. An approved online rerun always uses the original. */
enum class AudioVersion(val label: String) {
    ORIGINAL("Original"), CLEANED("Cleaned"), ENHANCED("Enhanced"), ROOM("Room recovery")
}

private const val PERSONAL_WAVE = "personal.wav"

internal data class AudioVersions(
    val original: File,
    val cleaned: File? = null,
    val communicationEffects: Boolean = false,
    val noiseSuppression: Boolean = false,
    val legacyCapture: Boolean = false,
    val enhanced: File? = null,
    val personalMic: Boolean = false,
    val microphoneCapture: Boolean = false,
    val room: File? = null,
    val canRecoverRoom: Boolean = false
) {
    // A later standard cleanup is not the personal filter that failed during capture.
    val useCleaned: Boolean
        get() = cleaned != null && if (personalMic) cleaned.name == PERSONAL_WAVE else noiseSuppression
    val preferred: AudioVersion get() = if (useCleaned) AudioVersion.CLEANED else AudioVersion.ORIGINAL
    val available: List<AudioVersion> get() = AudioVersion.entries.filter { file(it) != null }

    fun file(version: AudioVersion): File? = when (version) {
        AudioVersion.ORIGINAL -> original
        AudioVersion.CLEANED -> cleaned
        AudioVersion.ENHANCED -> enhanced
        AudioVersion.ROOM -> room
    }
}

/**
 * Only the original is visible to the existing session, export and voiceprint file pickers. The
 * private subdirectory travels with the meeting through trash/restore. All access is from IO workers.
 */
internal class AudioCopies(val original: File) {
    val directory: File = requireNotNull(original.absoluteFile.parentFile)
    val micTape = File(directory, "me.pcm")
    val phoneTape = File(directory, "them.pcm")
    private val playback = File(directory, "playback")
    private val cleaned = File(playback, "cleaned.wav")
    private val personal = File(playback, PERSONAL_WAVE)
    private val enhanced = File(playback, "enhanced.wav")
    private val room = File(playback, "room.wav")
    private val settings = File(directory, "capture-effects")

    /** Frozen facts, not today’s preferences. Old recordings have no marker. */
    fun recordSettings(communicationEffects: Boolean, noiseSuppression: Boolean, personalMic: Boolean = false) {
        if (directory.canonicalFile != directory) throw IOException("Unexpected capture directory")
        val filter = when {
            personalMic -> PERSONAL
            noiseSuppression -> SUPPRESSION
            else -> 0
        }
        val bits = (if (communicationEffects) COMMUNICATION else 0) or filter
        Files.write(settings.toPath(), byteArrayOf(bits.toByte()), CREATE_NEW)
    }

    fun versions(): AudioVersions {
        if (directory.canonicalFile != directory || !regular(original)) return AudioVersions(original)
        val saved = if (regular(settings) && settings.length() == 1L) settings.inputStream().use { it.read() } else -1
        val known = saved in 0..(COMMUNICATION or PERSONAL)
        val bits = if (known) saved else 0
        val safe = playback.canonicalFile == playback
        val personalMic = bits and PERSONAL != 0
        val clean = if (safe) ready(personal) ?: ready(cleaned) else null
        val legacy = !known && regular(micTape)
        return AudioVersions(original, clean,
            bits and COMMUNICATION != 0, bits and SUPPRESSION != 0,
            legacyCapture = legacy, enhanced = if (safe) ready(enhanced) else null,
            personalMic = personalMic, microphoneCapture = known || legacy,
            room = if (safe) ready(room) else null, canRecoverRoom = canRecoverRoom())
    }

    internal data class TapeStamp(val samples: Long, val modified: Long)

    private fun canRecoverRoom(): Boolean =
        (!Files.exists(playback.toPath(), NOFOLLOW_LINKS) || Files.isDirectory(playback.toPath(), NOFOLLOW_LINKS)) &&
            (!Files.exists(room.toPath(), NOFOLLOW_LINKS) || regular(room)) && roomInputs() != null

    /** Only two complete, retained PCM16 originals can supply a playback reference. */
    private fun roomInputs(): List<TapeStamp>? {
        if (!original.canRead() || original.length() == 0L) return null
        return listOf(micTape, phoneTape).map { tape ->
            if (!regular(tape) || !tape.canRead()) return null
            val bytes = tape.length()
            if (bytes <= 0 || bytes % 2 != 0L || bytes / 2 > (0xffffffffL - 36) / 4) return null
            TapeStamp(bytes / 2, tape.lastModified())
        }
    }

    private fun ready(file: File): File? = try {
        file.takeIf { regular(it) && playable(it) }
    } catch (_: IOException) {
        null // A damaged copy must not hide another healthy version.
    }

    /** A missing explicit choice must not silently transcribe different audio. Null uses capture policy. */
    fun processedChannels(version: AudioVersion? = null): Map<Stream, AudioSource>? {
        if (version == AudioVersion.ORIGINAL) return null
        val copies = versions()
        val selected = version ?: copies.preferred
        if (selected == AudioVersion.ORIGINAL) return null
        val wave = checkNotNull(copies.file(selected)) { "Selected audio is no longer available" }
        val channels = RandomAccessFile(wave, "r").use { it.seek(22); it.readUnsignedByte() }
        check(channels in 1..2)
        val first = WaveSource(wave, channels, 0)
        if (channels == 1) {
            // Imported recordings are mono too. Changing versions must not turn a file into the owner.
            val stream = if (copies.microphoneCapture) Stream.ME else Stream.THEM
            return mapOf(stream to first)
        }
        return linkedMapOf(Stream.THEM to WaveSource(wave, channels, 1), Stream.ME to first)
    }

    fun temporaryMic(): File = temporary("mic-")

    /** No publication before the header, last samples and fsync. Cancellation leaves no playable partial. */
    inline fun publish(
        checkActive: () -> Unit = {}, version: AudioVersion = AudioVersion.CLEANED,
        personalMic: Boolean = false, write: (CleanWave) -> Unit
    ) {
        require(!personalMic || version == AudioVersion.CLEANED)
        val target = when (version) {
            AudioVersion.ORIGINAL -> throw IllegalArgumentException("The original is read-only")
            AudioVersion.CLEANED -> if (personalMic) personal else cleaned
            AudioVersion.ENHANCED -> enhanced
            AudioVersion.ROOM -> room
        }
        check(regular(original) && original.length() > 0)
        val length = original.length()
        val modified = original.lastModified()
        val inputs = if (version == AudioVersion.ROOM) checkNotNull(roomInputs()) else null
        val temp = temporary("mix-")
        try {
            check(canPublish(target))
            RandomAccessFile(temp, "rw").use { output ->
                val wav = CleanWave(output)
                write(wav)
                wav.seal(stereoFrames = inputs?.maxOf { it.samples })
            }
            checkActive()
            check(regular(original) && length == original.length() && modified == original.lastModified())
            check(inputs == null || inputs == roomInputs())
            commit(temp, target)
        } finally {
            temp.delete()
        }
    }

    private fun commit(temp: File, target: File) {
        synchronized(publication) {
            check(temp.canonicalFile == temp && canPublish(target))
            Files.move(temp.toPath(), target.toPath(), ATOMIC_MOVE)
        }
    }

    /** Retry only a damaged derivative. Never overwrite another worker’s successful publication. */
    private fun canPublish(target: File) = !Files.exists(target.toPath(), NOFOLLOW_LINKS) ||
        (regular(target) && !playable(target))

    private fun temporary(prefix: String): File {
        check(directory.canonicalFile == directory && directory.isDirectory)
        check(playback.canonicalFile == playback && (playback.isDirectory || playback.mkdir()))
        return File.createTempFile(prefix, ".part", playback)
    }

    private fun regular(file: File) = Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS)

    private fun playable(file: File): Boolean {
        if (file.length() <= HEADER_SIZE) return false
        val bytes = ByteArray(HEADER_SIZE)
        RandomAccessFile(file, "r").use { it.readFully(bytes) }
        val header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val channels = header.getShort(22).toInt()
        if (file == room && channels != 2) return false
        val length = header.getInt(40).toLong() and 0xffffffffL
        return channels in 1..2 && length + HEADER_SIZE == file.length() && length % (channels * 2) == 0L &&
            bytes.contentEquals(waveHeader(channels, length))
    }

    private companion object {
        val publication = Any()
        const val COMMUNICATION = 1
        const val SUPPRESSION = 2
        const val PERSONAL = 4
    }
}

/** Lossless PCM16 avoids an extra AAC priming delay and keeps the right stream bit-for-bit intact. */
internal class CleanWave(private val output: RandomAccessFile) {
    private var channels = 0
    private val buffer = ByteBuffer.allocate(64 * 1024).order(ByteOrder.LITTLE_ENDIAN)
    private var size = 0L

    fun append(samples: ShortArray, channelCount: Int) {
        require(channelCount in 1..2 && samples.size % channelCount == 0)
        if (channels == 0) {
            channels = channelCount
            output.seek(HEADER_SIZE.toLong())
        }
        require(channels == channelCount)
        size += samples.size * 2L
        check(size <= 0xffffffffL - 36)
        var offset = 0
        while (offset < samples.size) {
            val count = minOf(samples.size - offset, buffer.capacity() / 2)
            buffer.asShortBuffer().put(samples, offset, count)
            output.write(buffer.array(), 0, count * 2)
            offset += count
        }
    }

    fun seal(stereoFrames: Long? = null) {
        if (stereoFrames != null) check(channels == 2 && size == stereoFrames * 4)
        check(size > 0 && output.length() == size + HEADER_SIZE)
        output.seek(0)
        output.write(waveHeader(channels, size))
        output.fd.sync()
    }
}

private const val HEADER_SIZE = 44

/** Random-access view of a single stream in our validated PCM16 WAV. Reads only the requested interval. */
private class WaveSource(private val file: File, channels: Int, private val index: Int) : AudioSource {
    private val stride = channels * 2
    override val sampleCount = (file.length() - HEADER_SIZE) / stride

    override fun read(startSample: Long, count: Int): FloatArray {
        if (count <= 0 || startSample >= sampleCount) return FloatArray(0)
        require(startSample >= 0)
        val output = FloatArray(minOf(count.toLong(), sampleCount - startSample).toInt())
        val buffer = ByteBuffer.allocate(minOf(output.size, 8192) * stride).order(ByteOrder.LITTLE_ENDIAN)
        RandomAccessFile(file, "r").use { input ->
            input.seek(HEADER_SIZE + stride * startSample)
            var offset = 0
            while (offset < output.size) {
                val frames = minOf(8192, output.size - offset)
                input.readFully(buffer.array(), 0, frames * stride)
                for (i in 0 until frames) output[offset++] = buffer.getShort(i * stride + index * 2) / 32768f
            }
        }
        return output
    }
}

private fun waveHeader(channels: Int, length: Long): ByteArray =
    ByteBuffer.allocate(HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("RIFF".toByteArray())
        putInt((36 + length).toInt())
        put("WAVEfmt ".toByteArray())
        putInt(16)
        putShort(1)
        putShort(channels.toShort())
        putInt(16000)
        putInt(32000 * channels)
        putShort((channels * 2).toShort())
        putShort(16)
        put("data".toByteArray())
        putInt(length.toInt())
    }.array()
