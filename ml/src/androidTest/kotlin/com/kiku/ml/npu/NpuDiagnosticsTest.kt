package com.kiku.ml.npu

import androidx.test.platform.app.InstrumentationRegistry
import com.google.ai.edge.litert.Accelerator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The NPU path's deterministic checks (SoC, libraries, cache key) and its truthful reporting rule. */
class NpuDiagnosticsTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun `soc is named and the supported check is a table lookup`() {
        assertTrue("soc() must name the device", Npu.soc().isNotBlank())
        val hexagon = Npu.hexagon()
        if (hexagon == null) {
            assertNotNull("an unsupported SoC must have a sentence", Npu.unavailable(context))
        } else {
            assertTrue("Hexagon version must have known libraries", Npu.requiredLibraries(hexagon).isNotEmpty())
        }
    }

    @Test
    fun `an NPU request without a delegate log is reported as CPU`() {
        val noEvidence = Npu.evidence(Accelerator.NPU, null)
        assertFalse(noEvidence.tookNpu)
        assertEquals(Accelerator.CPU, noEvidence.reported)
        assertTrue(noEvidence.note.contains("CPU"))
    }

    @Test
    fun `a delegate log is the only thing that allows an NPU claim`() {
        val evidence = Npu.evidence(Accelerator.NPU, "LiteRT: Qualcomm dispatch delegate took the graph")
        assertTrue(evidence.tookNpu)
        assertEquals(Accelerator.NPU, evidence.reported)
    }

    @Test
    fun `the JIT cache is keyed by the model bytes and lives outside app cache`() {
        val file = java.io.File(context.cacheDir, "fixture-model.tflite")
        file.writeBytes(byteArrayOf(1, 2, 3, 4))
        try {
            val prepared = Npu.prepare(context, file)
            assertEquals(64, prepared.sha256.length)
            assertTrue(prepared.path.name.contains(prepared.sha12))
            assertTrue(prepared.cacheDir.parentFile == Npu.cacheRoot(context))
        } finally {
            file.delete()
        }
    }
}
