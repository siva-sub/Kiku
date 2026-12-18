package com.kiku.app.models

import android.os.SystemClock
import androidx.core.content.FileProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.kiku.app.KikuControllerHost
import com.kiku.app.controller.MeetingLanguage
import com.kiku.core.SpeakerLabel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/** Public five-minute meeting only. Never run against a user install. */
class ContinuousImportTest {
    private fun edits(ref: List<String>, text: String): Int {
        val normalized = java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFKC)
        val words = android.icu.lang.UCharacter.foldCase(normalized, true).replace(Regex("\\p{P}"), "")
            .split(Regex("\\s+")).filter { it.isNotEmpty() }
        var last = IntArray(words.size + 1) { it }
        ref.forEachIndexed { i, token ->
            val row = IntArray(last.size)
            row[0] = i + 1
            words.forEachIndexed { j, word ->
                row[j + 1] = minOf(row[j] + 1, last[j + 1] + 1, last[j] + if (token == word) 0 else 1)
            }
            last = row
        }
        return last.last()
    }

    @Test fun throughTheRecorderPath() = runBlocking {
        assumeTrue(OfflineSpeech.bundled && InstrumentationRegistry.getArguments().getString("kiku.offlineProbe") == "1")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertTrue(context.packageName.startsWith("com.kiku.app.offline."))
        val file = File(context.filesDir, "public-ami.wav")
        assertEquals("2ccdfbf0c88f50baf0c34f0af3eb4c361724625d37123d36a8ebdb8a13994987",
            MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) })
        val c = checkNotNull(KikuControllerHost.controllerOrNull())
        withTimeout(180_000L) { c.state.first { it.models.isNotEmpty() && it.models.all { row -> row.installed } } }
        c.setAiEnabled(false)
        assertTrue("The bundled fast speaker path must be on by default", c.state.value.fastOverlap)
        c.chooseMeetingLanguages(setOf(MeetingLanguage.ENGLISH))
        val path = file.copyTo(File(context.cacheDir, "exports/ami.wav"))
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", path)
        val start = SystemClock.elapsedRealtime()
        val auto = InstrumentationRegistry.getArguments().getString("kiku.auto") == "1"
        c.importAudioFiles(listOf(uri), if (auto) null else MeetingLanguage.ENGLISH)
        val active = withTimeout(10_000L) { c.state.first { it.importingAudio } }
        val milestones = mutableMapOf<Int, Long>()
        val stages = mutableMapOf<String, MutableSet<String>>()
        var simultaneousDraft = false
        val result = withTimeout(1_700_000L) { c.state.first { s ->
            check(s.error == null) { s.error.orEmpty() }
            for (step in s.pendingSpeech) {
                stages.getOrPut(step.stage.name) { mutableSetOf() }.add(step.id)
                check(step.id != s.provisionalId)
                if (s.provisional.isNotBlank() && step.text.isNotBlank()) simultaneousDraft = true
            }
            if (s.elapsedMs > 0L) milestones.putIfAbsent((s.elapsedMs / 60_000L).toInt(), SystemClock.elapsedRealtime() - start)
            !s.importingAudio && s.document?.id == active.liveSessionId
        } }
        val elapsed = SystemClock.elapsedRealtime() - start
        val doc = checkNotNull(result.document)
        assertTrue(result.pendingSpeech.isEmpty())
        assertTrue(stages.isNotEmpty())
        assertTrue(checkNotNull(doc.audioFile).length() > 1024L)
        val lines = doc.transcript.filter { it.droppedReason == null && !it.hiddenByUser }
        assertTrue(lines.isNotEmpty())
        if (InstrumentationRegistry.getArguments().getString("kiku.diarization") == "1") {
            // No transcript text, names or ids leave the probe. Only stable anonymous indices count.
            File(context.filesDir, "report.tsv").printWriter().use { out ->
                out.println("# elapsedMs=$elapsed lines=${lines.size}")
                out.println("# stages=${stages.mapValues { it.value.size }} parallelDraft=$simultaneousDraft")
                val reference = File(context.filesDir, "reference.txt")
                if (reference.isFile) {
                    val words = reference.readLines()
                    assertEquals(798, words.size)
                    val errors = edits(words, lines.joinToString(" ") { it.displayText })
                    out.println("# edits=$errors words=${words.size}")
                }
                for (line in lines) {
                    val label = when (val s = line.speaker) {
                        is SpeakerLabel.Remote -> "remote-${s.n}"
                        is SpeakerLabel.Local -> "local-${s.n}"
                        SpeakerLabel.Overlap -> "overlap"
                        else -> "unassigned"
                    }
                    out.println("${line.startMs}\t${line.endMs}\t$label")
                }
            }
            return@runBlocking
        }
        File(context.filesDir, "report.tsv").printWriter().use { out ->
            out.println("# elapsedMs=$elapsed lines=${lines.size} milestones=$milestones")
            for (line in lines) out.println("${line.startMs}\t${line.endMs}\t${line.displayText.replace('\n', ' ')}")
        }
    }
}
