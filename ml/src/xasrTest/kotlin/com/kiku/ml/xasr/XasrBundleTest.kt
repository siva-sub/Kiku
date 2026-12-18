package com.kiku.ml.xasr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files

class XasrBundleTest {
    @get:Rule
    val temporary = TemporaryFolder()

    @Test
    fun `truncated manifest fails before graph lookup`() {
        val directory = temporary.newFolder().canonicalFile
        directory.resolve("bundle.json").writeText("{}")

        assertRejected(directory, XasrPrecision.Fp32, "bundle.json", "size")
    }

    @Test
    fun `same-size renamed state input cannot establish trust`() {
        val directory = withManifest()
        val manifest = directory.resolve("bundle.json")
        val original = manifest.readText()
        val changed = original.replaceFirst("\"state_000\"", "\"state_001\"")
        assertTrue(changed != original)
        manifest.writeText(changed)
        assertEquals(pinnedReceipt().length(), manifest.length())

        assertRejected(directory, XasrPrecision.MixedInt8, "bundle.json", "SHA-256")
    }

    @Test
    fun `manifest cannot redirect an artifact to a sibling path`() {
        val directory = withManifest()
        val manifest = directory.resolve("bundle.json")
        manifest.writeText(manifest.readText().replace("\"encoder.onnx\"", "\"../evil.onnx\""))
        assertEquals(pinnedReceipt().length(), manifest.length())

        assertRejected(directory, XasrPrecision.Fp32, "bundle.json", "SHA-256")
    }

    @Test
    fun `each precision requires its own graph and not the other profile's graph`() {
        val directory = withManifest()
        val fp32 = directory.resolve("encoder.onnx")
        val int8 = directory.resolve("encoder.int8.onnx")
        Files.createSymbolicLink(fp32.toPath(), pinnedReceipt().toPath())

        assertRejected(directory, XasrPrecision.MixedInt8, int8.name)
        Files.createSymbolicLink(int8.toPath(), pinnedReceipt().toPath())
        assertRejected(directory, XasrPrecision.Fp32, fp32.name, "symlink")
    }

    @Test
    fun `selected graph rejects both incorrect size and same-size corrupt bytes`() {
        val directory = withManifest()
        val graph = directory.resolve("encoder.int8.onnx")
        graph.writeText("not an ONNX graph")
        assertRejected(directory, XasrPrecision.MixedInt8, graph.name, "size")

        RandomAccessFile(graph, "rw").use { it.setLength(153_272_834) }
        assertRejected(directory, XasrPrecision.MixedInt8, graph.name, "SHA-256")
    }

    @Test
    fun `symlink to the authentic manifest is rejected`() {
        val directory = temporary.newFolder().canonicalFile
        val alias = directory.resolve("bundle.json")
        Files.createSymbolicLink(alias.toPath(), pinnedReceipt().toPath())

        assertRejected(directory, XasrPrecision.Fp32, alias.name, "symlink")
    }

    @Test
    fun `symlink to any component of the bundle directory is rejected`() {
        val directory = withManifest()
        val alias = directory.parentFile.resolve("alias")
        Files.createSymbolicLink(alias.toPath(), directory.parentFile.toPath())

        assertRejected(alias.resolve(directory.name), XasrPrecision.Fp32, alias.name, "symlink")
    }

    @Test
    fun `parent traversal in the supplied directory is rejected`() {
        val directory = withManifest()
        assertTrue(directory.resolve("child").mkdir())

        assertRejected(directory.resolve("child/.."), XasrPrecision.Fp32, "traversal")
    }

    @Test
    fun `authentic mixed int8 bundle loads with both tokenizer files and ordered cache shapes`() {
        val path = System.getenv("KIKU_XASR_BUNDLE")
        assumeTrue("Set KIKU_XASR_BUNDLE to the downloaded r56 mixed INT8 bundle", !path.isNullOrEmpty())
        val directory = File(requireNotNull(path)).canonicalFile
        val bundle = XasrBundle.load(directory, XasrPrecision.MixedInt8)

        assertEquals(directory.resolve("encoder.int8.onnx"), bundle.encoder)
        assertEquals(directory.resolve("decoder.int8.onnx"), bundle.decoder)
        assertEquals(directory.resolve("joiner.int8.onnx"), bundle.joiner)
        assertEquals(directory.resolve("bpe.model"), bundle.tokenizer)
        assertEquals(directory.resolve("tokens.txt"), bundle.tokens)
        assertEquals("23155e6ba342db911676eb2c7f07c021a7d9088b2cd537073f06ea0ee841d451", bundle.checkpointSha256)
        assertEquals(115, bundle.stateShapes.size)
        assertEquals(listOf(1, 128, 3, 19), bundle.stateShapes.first())
        assertEquals(listOf(16, 1, 256), bundle.stateShapes[49])
        assertEquals(listOf(1, 256, 15), bundle.stateShapes.last())
    }

    private fun withManifest(): File = temporary.newFolder().canonicalFile.also { directory ->
        pinnedReceipt().copyTo(directory.resolve("bundle.json"))
    }

    private fun pinnedReceipt(): File = generateSequence(File("").absoluteFile) { it.parentFile }
        .map { it.resolve("docs/verification/asr-xasr-stream56-onnx-bundle.json") }
        .first(File::isFile)

    private fun assertRejected(directory: File, precision: XasrPrecision, vararg messageParts: String) {
        val failure = assertThrows(IllegalArgumentException::class.java) { XasrBundle.load(directory, precision) }
        messageParts.forEach { assertTrue(failure.message, failure.message.orEmpty().contains(it)) }
    }
}
