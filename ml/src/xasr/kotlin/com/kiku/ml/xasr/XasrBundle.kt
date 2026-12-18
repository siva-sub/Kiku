package com.kiku.ml.xasr

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest

internal enum class XasrPrecision { Fp32, MixedInt8 }

internal class XasrBundle private constructor(
    val encoder: File,
    val decoder: File,
    val joiner: File,
    val tokenizer: File,
    val tokens: File,
    val stateShapes: List<List<Int>>,
    val checkpointSha256: String,
) {
    companion object {
        /**
         * Verifies the r56 manifest and selected artifacts before inference opens any graph.
         * The caller must keep the directory unchanged until inference has finished using the returned paths.
         */
        fun load(directory: File, precision: XasrPrecision): XasrBundle {
            val root = bundleRoot(directory)
            val manifest = loadManifest(root)
            val stateShapes = loadStateShapes(manifest.getAsJsonObject("layout"))
            val artifacts = manifest.getAsJsonObject("artifacts")
            val suffix = when (precision) {
                XasrPrecision.Fp32 -> ".onnx"
                XasrPrecision.MixedInt8 -> ".int8.onnx"
            }
            return XasrBundle(
                encoder = verifyArtifact(root, artifacts, "encoder$suffix"),
                decoder = verifyArtifact(root, artifacts, "decoder$suffix"),
                joiner = verifyArtifact(root, artifacts, "joiner$suffix"),
                tokenizer = verifyArtifact(root, artifacts, "bpe.model"),
                tokens = verifyArtifact(root, artifacts, "tokens.txt"),
                stateShapes = stateShapes,
                checkpointSha256 = manifest.getAsJsonObject("candidate").get("sha256").asString,
            )
        }

        private fun bundleRoot(directory: File): Path {
            val absolute = directory.toPath().toAbsolutePath()
            require(absolute.none { it.toString() == ".." }) { "X-ASR bundle directory contains parent traversal" }
            val root = absolute.normalize()
            var component = checkNotNull(root.root)
            for (segment in root) {
                component = component.resolve(segment)
                require(!Files.isSymbolicLink(component)) { "X-ASR bundle directory contains a symlink: $component" }
            }
            require(Files.isDirectory(root, NOFOLLOW_LINKS)) { "Not an X-ASR bundle directory: $root" }
            return root
        }

        private fun loadManifest(root: Path): JsonObject {
            val contents = ByteArray(MANIFEST_BYTES)
            verifyFile(root.resolve("bundle.json"), MANIFEST_BYTES.toLong(), MANIFEST_SHA256, contents)
            // Parse the bytes that were checked, not a second read of the manifest path.
            val manifest = JsonParser.parseString(contents.toString(Charsets.UTF_8)).asJsonObject
            require(manifest.get("protocol").asString == "xasr-causal56-fixed-b1-onnx-v1") {
                "Unsupported X-ASR bundle protocol"
            }
            return manifest
        }

        private fun loadStateShapes(layout: JsonObject): List<List<Int>> {
            val inputs = List(STATE_COUNT) { "state_${it.toString().padStart(3, '0')}" }
            val outputs = inputs.map { "next_$it" }
            require(layout.getAsJsonArray("encoder_inputs").map { it.asString } ==
                listOf("fbanks", "processed", "valid") + inputs) { "Unexpected X-ASR encoder input order" }
            require(layout.getAsJsonArray("encoder_outputs").map { it.asString } ==
                listOf("encoder_out", "encoder_valid") + outputs) { "Unexpected X-ASR encoder output order" }
            val states = layout.getAsJsonArray("states")
            require(states.size() == STATE_COUNT) { "Unexpected X-ASR encoder state count" }
            return states.mapIndexed { index, element ->
                val state = element.asJsonObject
                require(state.get("input").asString == inputs[index] &&
                    state.get("output").asString == outputs[index] &&
                    state.get("dtype").asString == "float32") { "Unexpected X-ASR encoder state at index $index" }
                val shape = state.getAsJsonArray("shape").map { it.asInt }
                require(shape.isNotEmpty() && shape.all { it > 0 }) { "Invalid X-ASR state shape at index $index" }
                shape
            }
        }

        private fun verifyArtifact(root: Path, artifacts: JsonObject, name: String): File {
            // Only fixed names reach disk. The authenticated manifest provides their length and digest, not a path.
            val path = root.resolve(name)
            val pin = artifacts.getAsJsonObject(name)
            verifyFile(path, pin.get("bytes").asLong, pin.get("sha256").asString)
            return path.toFile()
        }

        private fun verifyFile(path: Path, size: Long, sha256: String, contents: ByteArray? = null) {
            val name = path.fileName.toString()
            val digest = MessageDigest.getInstance("SHA-256")
            try {
                val attributes = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
                require(!attributes.isSymbolicLink) { "X-ASR artifact must not be a symlink: $name" }
                require(attributes.isRegularFile) { "Not a regular X-ASR artifact: $name" }
                require(attributes.size() == size) { "Incorrect X-ASR artifact size: $name" }
                Files.newInputStream(path, NOFOLLOW_LINKS).use { input ->
                    val block = ByteArray(HASH_BLOCK_BYTES)
                    var remaining = size
                    while (remaining > 0) {
                        val count = input.read(block, 0, minOf(remaining, block.size.toLong()).toInt())
                        require(count > 0) { "Incorrect X-ASR artifact size: $name" }
                        digest.update(block, 0, count)
                        contents?.let { block.copyInto(it, (size - remaining).toInt(), endIndex = count) }
                        remaining -= count
                    }
                    require(input.read() == -1) { "Incorrect X-ASR artifact size: $name" }
                }
            } catch (error: IOException) {
                throw IllegalArgumentException("Cannot read X-ASR artifact: $name", error)
            }
            require(digest.digest().toHexString() == sha256) { "Incorrect X-ASR artifact SHA-256: $name" }
        }

        // docs/verification/asr-xasr-stream56-onnx-bundle.json and companion SHA256SUMS, checked 2026-11-23.
        private const val MANIFEST_BYTES = 28_768
        private const val MANIFEST_SHA256 = "d7968705fedfc6e8deaf130f9ff9b8defae77eb53bfe60c5a52a92a55acd9340"
        private const val STATE_COUNT = 115
        private const val HASH_BLOCK_BYTES = 64 * 1024
    }
}
