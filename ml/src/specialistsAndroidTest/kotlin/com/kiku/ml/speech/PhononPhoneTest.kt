package com.kiku.ml.speech

import android.annotation.SuppressLint
import android.os.SystemClock
import android.util.Base64
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.k2fsa.sherpa.onnx.WaveReader
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Local evaluation only. No browser bridge, network, microphone or transcript logging. */
@RunWith(AndroidJUnit4::class)
class PhononPhoneTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val root = context.filesDir
    private val report = root.resolve("measurements.txt")

    @Test
    fun compareEnglish() {
        assumeTrue(root.resolve("pn.wasm").isFile && context.packageName == "com.kiku.ml.specialists.test")
        report.writeText("English-only, single 5000 ms recording; time in ms\n")
        val wave = WaveReader.readWave(root.resolve("en.wav").path)
        check(wave.sampleRate == 16_000 && wave.samples.size >= 80_000)
        val samples = wave.samples.copyOf(80_000)
        val buffer = ByteBuffer.allocate(4 * samples.size).order(ByteOrder.LITTLE_ENDIAN)
        buffer.asFloatBuffer().put(samples)
        val bytes = Base64.encodeToString(buffer.array(), Base64.NO_WRAP)
        val latch = CountDownLatch(1)
        lateinit var web: WebView
        var result = ""
        instrumentation.runOnMainSync {
            report.appendText("WebView=${WebView.getCurrentWebViewPackage()?.versionName}\n")
            web = browser(bytes) { aggregate -> result = aggregate; latch.countDown() }
            web.loadUrl("https://localhost/phonon_probe.html")
        }
        try {
            check(latch.await(100, TimeUnit.SECONDS)) { "WebAssembly demo did not complete" }
            check(result.matches(Regex("done[0-9.,:;]+"))) { "Worker failed to load or decode" }
            report.appendText("load, then full:fast pairs (elapsed:compute:linear memory bytes) $result\n")
        } finally {
            instrumentation.runOnMainSync { web.destroy() }
        }
        runBlocking { nativeControl(samples) }
    }

    @SuppressLint("SetJavaScriptEnabled") // Test-only local assets, no native interface or outbound requests.
    private fun browser(bytes: String, complete: (String) -> Unit) = WebView(context).apply {
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.javaScriptEnabled = true
        settings.blockNetworkLoads = true
        webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                val file = request.url.lastPathSegment
                val mime = when (file) {
                    "phonon_probe.html" -> "text/html"
                    "pn-worker.js" -> "application/javascript"
                    "pn.wasm" -> "application/wasm"
                    "phonon_nano.fmn", "tokenizer.model" -> "application/octet-stream"
                    else -> null
                }
                if (mime == null || request.url.toString() != "https://localhost/$file") {
                    return WebResourceResponse("text/plain", "UTF-8", ByteArrayInputStream(ByteArray(0)))
                }
                return WebResourceResponse(mime, null, root.resolve(requireNotNull(file)).inputStream())
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (url == "https://localhost/phonon_probe.html") view.evaluateJavascript(probe(bytes), null)
            }
        }
        webChromeClient = object : WebChromeClient() {
            override fun onReceivedTitle(view: WebView, title: String) {
                if (title.startsWith("done") || title == "failed") complete(title)
            }
        }
    }

    private fun probe(bytes: String) = """
        (async () => {
          try {
            const start = performance.now();
            await loadModel("ca003905dbedc97f2fae7bbec58dbf9852b0b35212475fe4f40fdca30b7d7a88");
            let values = [performance.now() - start];
            for (let i = 0; i < 3; i++) for (const mode of ["full", "fast"]) {
              const r = await recognize({bytes: "$bytes", mode});
              if (!r.text.trim() || r.audioSeconds !== 5) throw Error();
              values.push([r.elapsed * 1000, r.computeSeconds * 1000, r.memoryBytes].join(":"));
            }
            document.title = "done" + values.join(";");
          } catch { document.title = "failed"; }
        })();
    """.trimIndent()

    private suspend fun nativeControl(samples: FloatArray) {
        val files = SherpaStreamingAsr.REQUIRED_FILES.associateWith { component ->
            val ext = if (component == "tokens") "txt" else "onnx"
            root.resolve("en-$component.$ext")
        }
        val model = SherpaStreamingAsr(files, modelType = "", numThreads = 1,
            decodingMethod = "modified_beam_search", tailSamples = 24_000)
        try {
            val start = SystemClock.elapsedRealtime()
            model.prepare({}, {})
            report.appendText("Vox load_ms=${SystemClock.elapsedRealtime() - start}\n")
            repeat(3) {
                val begin = SystemClock.elapsedRealtime()
                model.startStream()
                model.accept(samples)
                check(model.finishSegment().isNotBlank())
                report.appendText("Vox run_ms=${SystemClock.elapsedRealtime() - begin}\n")
            }
        } finally {
            model.close()
        }
    }
}
