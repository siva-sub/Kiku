package com.kiku.ml.speech

import com.kiku.pipeline.asr.StreamingAsrSlot
import org.junit.Assert.assertNotSame
import org.junit.Test
import java.io.File

class RecognizerForkTest {
    @Test
    fun `specialists fork independent streams even through interface`() {
        val root: StreamingAsrSlot = SherpaStreamingAsr(SherpaStreamingAsr.REQUIRED_FILES.associateWith { File(it) })
        val other = root.fork()
        assertNotSame(root, other)
        other.close()
        root.close()
    }
}
