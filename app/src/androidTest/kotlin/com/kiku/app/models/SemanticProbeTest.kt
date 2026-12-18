package com.kiku.app.models

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kiku.app.BuildConfig
import com.kiku.app.KikuControllerHost
import com.kiku.app.controller.LlamaEmbedderAdapter
import com.kiku.core.SlotName
import com.kiku.ml.embedding.LlamaTextEmbedder
import com.kiku.pipeline.chat.HybridChatSearch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.system.measureTimeMillis

/** Synthetic sentences only. Run explicitly in the disposable, bundled full application. */
@RunWith(AndroidJUnit4::class)
class SemanticProbeTest {
    private val passages = listOf(
        "The invoice must be paid before Friday.",
        "Priya booked the hotel for our Tokyo trip.",
        "Daniel will interview the two engineering candidates.",
        "We moved the product launch to November.",
        "The clinic appointment was cancelled.",
        "The Wi-Fi password is changing after lunch."
    )
    private val queries = listOf(
        "When is money due?" to 0,
        "Who arranged accommodation?" to 1,
        "Who handles recruitment?" to 2,
        "Which month do we release?" to 3,
        "谁预订了住宿？" to 1,
        "Bila tarikh akhir pembayaran?" to 0,
        "யார் நேர்காணல் நடத்துவார்?" to 2,
        "What did the astronomers discover about Saturn?" to -1,
        "How do I grow basil?" to -1,
        "牛奶多少钱？" to -1,
        "Siapa juara bola sepak?" to -1,
        "What about our overdue bill?" to 0,
        "Who made travel reservations?" to 1,
        "When will the new item be available?" to 3
    )

    @Test fun measureParaphrases() = runBlocking {
        val instrument = InstrumentationRegistry.getInstrumentation()
        assumeTrue(InstrumentationRegistry.getArguments().getString("kiku.semanticProbe") == "1")
        val context = instrument.targetContext
        check(context.packageName == "com.kiku.app.offline.full" && BuildConfig.OFFLINE_EDITION == "full")
        val controller = checkNotNull(KikuControllerHost.controllerOrNull())
        withTimeout(180_000L) {
            controller.state.first { it.models.isNotEmpty() && it.models.all { row -> row.installed } }
        }
        val report = File(context.cacheDir, "semantic-probe.txt")
        report.writeText("query target lexical hybrid ms\n")
        val search = HybridChatSearch()
        AndroidModelRepository(context).use { repo ->
            val pack = repo.packs().single { it.slot == SlotName.EMBEDDING }
            val lease = checkNotNull(repo.lease(pack.id))
            LlamaEmbedderAdapter(LlamaTextEmbedder.open(lease), pack).use { model ->
                var better = 0
                for ((i, pair) in queries.withIndex()) {
                    val (query, target) = pair
                    val base = search.rankTexts(passages, query, 3, null).indices.firstOrNull() ?: -1
                    val elapsed = measureTimeMillis {
                        val result = search.rankTexts(passages, query, 3, model)
                        assertTrue(result.usedSemantic && !result.partialSemantic)
                        val top = result.indices.firstOrNull() ?: -1
                        if (base != target && top == target) better++
                        report.appendText("$i $target $base $top ")
                    }
                    report.appendText("$elapsed\n")
                }
                val documents = model.embed(passages.map { "title: none | text: $it" }).requireNoNulls()
                for ((i, pair) in queries.withIndex()) {
                    val vector = checkNotNull(model.embed(listOf("task: search result | query: ${pair.first}")).single())
                    val scores = documents.map { document ->
                        vector.indices.sumOf { j -> vector[j].toDouble() * document[j] }
                    }
                    report.appendText("scores $i " + scores.joinToString(" ") { (it * 1000).toInt().toString() } + "\n")
                }
                assertTrue("No improvement over lexical search", better > 0)
            }
        }
    }
}
