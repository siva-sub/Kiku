package com.kiku.ml.litertlm

import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.SamplerConfig
import com.kiku.core.SlotStatus
import com.kiku.pipeline.asr.AsrCapabilities
import com.kiku.pipeline.asr.AsrOptions
import com.kiku.pipeline.asr.AsrSlot
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Qwen3-ASR through LiteRT-LM for the meeting final pass.
 *
 * The 0.6B bundle transcribes a fixed 5 s window; longer saved spans are cut into consecutive windows and the
 * texts joined. This slot intentionally exposes no word timings and no speaker identity — Kiku's final pass
 * keeps the saved VAD/span times, the final diarizer assigns speakers, and WeSpeaker resolves names.
 *
 * Compiled only with `-Pkiku.litertlm=true`; the model is a normal catalogue download.
 */
class LiteRtLmAsr @JvmOverloads constructor(
    private val model: File,
    override val displayName: String = "Qwen3-ASR 0.6B (LiteRT-LM)",
    private val cacheDir: File = model.parentFile ?: File("/tmp"),
    private val threads: Int = 4,
    private val gpu: Boolean = false,
    private val windowSamples: Int = 5 * 16_000
) : AsrSlot {

    override val capabilities: AsrCapabilities = AsrCapabilities()
    private val lock = Mutex()
    private var engine: Engine? = null

    override fun status(): SlotStatus = when {
        !model.isFile -> SlotStatus.Error("the Qwen3-ASR bundle is not installed", "model_file_missing")
        else -> SlotStatus.Ready
    }

    override suspend fun prepare(onStatus: (String) -> Unit, onProgress: (Double) -> Unit) {
        lock.withLock {
            if (engine != null) return
            if (!model.isFile) error("the Qwen3-ASR bundle is missing: ${model.absolutePath}")
            onStatus("Loading Qwen3-ASR 0.6B")
            val active = Engine(
                EngineConfig(
                    modelPath = model.absolutePath,
                    backend = if (gpu) Backend.GPU() else Backend.CPU(threads, threads),
                    audioBackend = Backend.CPU(threads, threads),
                    cacheDir = cacheDir.absolutePath
                )
            )
            try {
                active.initialize()
            } catch (failure: Exception) {
                runCatching { active.close() }
                throw failure
            }
            engine = active
            onProgress(1.0)
        }
    }

    override suspend fun transcribe(
        samples: FloatArray,
        previousContext: String?,
        options: AsrOptions
    ): String = lock.withLock {
        val active = engine ?: error("prepare() must load the Qwen3-ASR engine first")
        if (samples.size < 320) return@withLock ""
        val chunks = mutableListOf<FloatArray>()
        var offset = 0
        while (offset < samples.size) {
            val until = minOf(samples.size, offset + windowSamples)
            chunks += samples.copyOfRange(offset, until)
            offset = until
        }
        val texts = mutableListOf<String>()
        for (chunk in chunks) {
            val wav = File.createTempFile("kiku-qwen3asr-", ".wav", cacheDir)
            try {
                writeWav(chunk, wav)
                val conversation = active.createConversation(
                    ConversationConfig(
                        samplerConfig = SamplerConfig(1, 1.0, 0.0, 0),
                        maxOutputToken = 512
                    )
                )
                try {
                    val reply = conversation.sendMessage(
                        Message.user(Contents.of(Content.AudioFile(wav.absolutePath)))
                    )
                    val raw = reply.contents.contents
                        .filterIsInstance<Content.Text>()
                        .joinToString(separator = "") { it.text }
                    texts += raw.substringAfter("<asr_text>", raw).trim()
                } finally {
                    conversation.close()
                }
            } finally {
                wav.delete()
            }
        }
        texts.filter { it.isNotBlank() }.joinToString(" ").trim()
    }

    override fun close() {
        runCatching { engine?.close() }
        engine = null
    }

    private fun writeWav(samples: FloatArray, file: File) {
        val pcm = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (sample in samples) {
            val value = (sample.coerceIn(-1f, 1f) * 32_767f).toInt()
            pcm.putShort(value.toShort())
        }
        val data = pcm.array()
        file.outputStream().use { out ->
            out.write("RIFF".toByteArray(Charsets.US_ASCII))
            out.write(intLe(36 + data.size))
            out.write("WAVEfmt ".toByteArray(Charsets.US_ASCII))
            out.write(intLe(16))
            out.write(shortLe(1))
            out.write(shortLe(1))
            out.write(intLe(16_000))
            out.write(intLe(32_000))
            out.write(shortLe(2))
            out.write(shortLe(16))
            out.write("data".toByteArray(Charsets.US_ASCII))
            out.write(intLe(data.size))
            out.write(data)
        }
    }

    private fun intLe(value: Int) = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array()
    private fun shortLe(value: Int) = ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort(value.toShort()).array()
}
