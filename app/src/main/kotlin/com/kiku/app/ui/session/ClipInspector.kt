package com.kiku.app.ui.session

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.sp
import com.kiku.app.controller.AppController
import com.kiku.app.controller.ClipCheck
import com.kiku.app.controller.SessionDocument
import com.kiku.app.controller.canCheckExpression
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.QuietTextAction

@Composable
internal fun ClipInspector(
    document: SessionDocument, controller: AppController, id: String, range: TurnRange
) {
    val colors = KikuTheme.colors
    var open by remember { mutableStateOf(false) }
    var requested by remember(range) { mutableStateOf<Boolean?>(null) }
    var report by remember(range) { mutableStateOf<ClipCheck?>(null) }
    val canClassify = remember(document, id, range) {
        canCheckExpression(document.transcript, id, range.start, range.end)
    }
    LaunchedEffect(open, range, requested) {
        val expression = requested ?: return@LaunchedEffect
        if (open) {
            report = controller.checkTurnAudio(document.id, id, range.start, range.end, expression)
            requested = null
        }
    }
    QuietTextAction(if (open) "Close audio check" else "Check audio on device", {
        open = !open
        requested = null
        report = null
    }, Modifier.testTag("timing-check"))
    if (!open) return
    Column {
        Text("Only this selection. Results aren’t saved or shared.", color = colors.inkMuted, fontSize = 13.sp)
        Row {
            QuietTextAction("Sound events", { requested = false }, Modifier.testTag("clip-events"),
                enabled = requested == null && range.length in 975L..30000L)
            QuietTextAction("Vocal expression", { requested = true }, Modifier.testTag("clip-expression"),
                enabled = requested == null && canClassify)
        }
        val hint = when {
            range.length !in 975L..30000L -> "Select 1–30 seconds of audio."
            !canClassify -> "Expression needs 1–6 seconds of one clear voice inside the saved turn."
            else -> "Expression estimates vocal style, not how a person feels."
        }
        Text(hint, color = colors.inkMuted, fontSize = 12.sp)
        if (requested != null) Text("Checking selection…", color = colors.live, fontSize = 13.sp)
        else report?.let { result ->
            Text(result.summary(), color = colors.ink, fontSize = 14.sp, modifier = Modifier.testTag("clip-report"))
        }
    }
}

private fun ClipCheck.summary(): String = problem ?: expression?.let { "Vocal pattern: $it (estimate)" }
    ?: events.joinToString("\n", limit = 6) {
        "${preciseClock(it.startMs)} – ${preciseClock(it.endMs)}  ·  ${it.label}"
    }.ifEmpty { "No clear match for this selection." }
