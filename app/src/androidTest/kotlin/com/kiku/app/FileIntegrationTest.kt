package com.kiku.app

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kiku.app.files.AudioImport
import com.kiku.pipeline.audio.PcmTape
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** A provisioned non-silent speech fixture exercises Android's actual extractor/decoder, not a fake codec. */
@RunWith(AndroidJUnit4::class)
class FileIntegrationTest {
    @Test fun realSpeechImportsIntoNonSilentSixteenKilohertzTape() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val fixture = File(context.getExternalFilesDir(null), "import-speech.wav")
        assumeTrue("Provision externalFilesDir/import-speech.wav before this device test", fixture.isFile)
        val output = File(context.cacheDir, "import-test-${System.nanoTime()}.pcm")
        try {
            var progress = 0.0
            val result = AudioImport(context).decode(Uri.fromFile(fixture), output) { progress = it }
            assertTrue(result.durationMs > 1_000)
            assertEquals(1.0, progress, 0.0)
            val samples = PcmTape(output).read(0, 16_000 * 10)
            assertTrue(samples.any { kotlin.math.abs(it.toInt()) > 200 })
            assertEquals(output.length() / 32, result.durationMs)
        } finally { output.delete() }
    }
}
