package com.kiku.app.controller

import com.kiku.pipeline.retrieval.CachedDocument
import com.kiku.pipeline.retrieval.KnowledgeChunk
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Persistence seam for the incremental index cache, kept narrow so the index is testable without Android. */
internal interface KnowledgeCacheStore {
    fun load(): List<CachedDocument>
    fun save(documents: List<CachedDocument>)
}

/**
 * Binary cache for [CachedDocument]s (ADR-0009): chunks, content hashes and optional vectors.
 *
 * A text/JSON format would need base64 for every float and inflate the cache, so this is a versioned fixed
 * little-endian stream. Every count and length is bounded on read: a corrupt or hostile file is discarded as a
 * whole by [FileKnowledgeCacheStore] rather than being allowed to allocate an arbitrary array.
 */
internal object KnowledgeCacheCodec {
    private const val MAGIC = 0x4B4B4943 // "KKIC"
    private const val VERSION = 1
    private const val MAX_DOCUMENTS = 10_000
    private const val MAX_CHUNKS = 200_000
    private const val MAX_STRING_BYTES = 4 * 1024 * 1024
    private const val MAX_EMBEDDING = 8_192

    fun encode(documents: List<CachedDocument>): ByteArray {
        val out = ByteArrayOutputStream()
        write(documents, out)
        return out.toByteArray()
    }

    fun write(documents: List<CachedDocument>, output: OutputStream) {
        val data = DataOutputStream(output)
        data.writeInt(MAGIC)
        data.writeInt(VERSION)
        data.writeInt(documents.size)
        documents.forEach { document -> writeDocument(data, document) }
        data.flush()
    }

    fun decode(bytes: ByteArray): List<CachedDocument> = decode(ByteArrayInputStream(bytes))

    fun decode(input: InputStream): List<CachedDocument> {
        val data = DataInputStream(input)
        require(data.readInt() == MAGIC) { "not a Kiku knowledge cache" }
        require(data.readInt() == VERSION) { "unsupported knowledge cache version" }
        val documents = data.readInt()
        require(documents in 0..MAX_DOCUMENTS) { "knowledge cache document count is invalid" }
        return List(documents) { readDocument(data) }
    }

    private fun writeDocument(data: DataOutputStream, document: CachedDocument) {
        writeString(data, document.cacheKey)
        writeString(data, document.relativePath)
        writeString(data, document.contentHash)
        writeString(data, document.embeddingModelId ?: "")
        data.writeInt(document.chunks.size)
        document.chunks.forEach { writeChunk(data, it) }
        data.writeInt(document.embeddings.size)
        document.embeddings.forEach { vector ->
            data.writeBoolean(vector != null)
            if (vector != null) {
                data.writeInt(vector.size)
                vector.forEach(data::writeFloat)
            }
        }
    }

    private fun readDocument(data: DataInputStream): CachedDocument {
        val cacheKey = readString(data)
        val relativePath = readString(data)
        val contentHash = readString(data)
        val modelId = readString(data).takeIf { it.isNotEmpty() }
        val chunkCount = data.readInt()
        require(chunkCount in 0..MAX_CHUNKS) { "knowledge cache chunk count is invalid" }
        val chunks = List(chunkCount) { readChunk(data) }
        val embeddingCount = data.readInt()
        require(embeddingCount == chunkCount) { "knowledge cache embedding count does not match its chunks" }
        val embeddings = List(embeddingCount) {
            if (!data.readBoolean()) {
                null
            } else {
                val size = data.readInt()
                require(size in 1..MAX_EMBEDDING) { "knowledge cache vector size is invalid" }
                FloatArray(size) { data.readFloat() }
            }
        }
        return CachedDocument(cacheKey, relativePath, contentHash, chunks, embeddings, modelId)
    }

    private fun writeChunk(data: DataOutputStream, chunk: KnowledgeChunk) {
        writeString(data, chunk.id)
        writeString(data, chunk.sourceFile)
        writeString(data, chunk.relativePath)
        writeString(data, chunk.folderBreadcrumb)
        writeString(data, chunk.documentTitle)
        writeString(data, chunk.headerBreadcrumb)
        writeString(data, chunk.text)
    }

    private fun readChunk(data: DataInputStream): KnowledgeChunk = KnowledgeChunk(
        id = readString(data),
        sourceFile = readString(data),
        relativePath = readString(data),
        folderBreadcrumb = readString(data),
        documentTitle = readString(data),
        headerBreadcrumb = readString(data),
        text = readString(data)
    )

    private fun writeString(data: DataOutputStream, value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        data.writeInt(bytes.size)
        data.write(bytes)
    }

    private fun readString(data: DataInputStream): String {
        val size = data.readInt()
        require(size in 0..MAX_STRING_BYTES) { "knowledge cache string length is invalid" }
        val bytes = ByteArray(size)
        try {
            data.readFully(bytes)
        } catch (error: EOFException) {
            throw IllegalArgumentException("knowledge cache is truncated", error)
        }
        return bytes.toString(Charsets.UTF_8)
    }
}

/**
 * The persistent half of ADR-0009's cache. Writes are atomic (`tmp` then rename), and any unreadable file is
 * deleted so a crash mid-write costs one re-index instead of making the knowledge base permanently unusable.
 */
internal class FileKnowledgeCacheStore(private val file: File) : KnowledgeCacheStore {

    override fun load(): List<CachedDocument> =
        runCatching {
            if (!file.isFile) emptyList() else file.inputStream().buffered().use(KnowledgeCacheCodec::decode)
        }.getOrElse {
            file.delete()
            emptyList()
        }

    override fun save(documents: List<CachedDocument>) {
        file.parentFile?.mkdirs()
        val temporary = File(file.parentFile, ".${file.name}.tmp")
        val stream = FileOutputStream(temporary)
        try {
            KnowledgeCacheCodec.write(documents, stream)
            stream.fd.sync()
        } finally {
            stream.close()
        }
        Files.move(
            temporary.toPath(),
            file.toPath(),
            StandardCopyOption.ATOMIC_MOVE,
            StandardCopyOption.REPLACE_EXISTING
        )
    }
}
