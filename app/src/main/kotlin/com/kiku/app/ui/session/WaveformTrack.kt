package com.kiku.app.ui.session

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiku.app.audio.readWaveform
import com.kiku.app.ui.KikuColors
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.formatClock
import com.kiku.core.Utterance
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlinx.coroutines.delay

/** The window stays fixed under the finger. Gestures use the original range, never accumulated rounding. */
@Composable
internal fun WaveformTrack(
    file: File?, window: TurnRange, selection: TurnRange, lines: List<Utterance>,
    playhead: Long?, onEdit: (TurnRange, Boolean) -> Unit
) {
    val colors = KikuTheme.colors
    var bars by remember(file, window) { mutableStateOf<FloatArray?>(null) }
    var loading by remember(file, window) { mutableStateOf(file != null) }
    LaunchedEffect(file, window) {
        if (file != null) {
            delay(90) // Coalesce scrubbing over a long recording. Never keep a stale waveform.
            bars = readWaveform(file, window.start, window.end, 112)
            loading = false
        }
    }
    val label = when {
        file == null -> "No recording · timeline only"
        loading -> "Reading audio…"
        bars == null -> "Waveform unavailable · timeline only"
        else -> null
    }
    val nearby = remember(window, lines) {
        lines.filter { it.endMs > window.start && it.startMs < window.end }
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp)) {
        Text(formatClock(window.start), Modifier.weight(1f), color = colors.inkMuted, fontSize = 12.sp)
        Text(formatClock(window.end), color = colors.inkMuted, fontSize = 12.sp)
    }
    Box(Modifier.fillMaxWidth().height(104.dp).background(colors.surface, RoundedCornerShape(12.dp))
        .testTag("waveform-track").semantics {
            contentDescription = "Time range from ${preciseClock(selection.start)} to ${preciseClock(selection.end)}"
        }.trimGestures(window, selection, onEdit), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize().padding(horizontal = 9.dp).then(
            if (bars == null) Modifier else Modifier.testTag("timing-waveform-ready")
        )) {
            fun x(t: Long) = ((t - window.start).toFloat() / window.length).coerceIn(0f, 1f) * size.width
            val left = x(selection.start)
            val right = x(selection.end)
            drawRect(colors.live.copy(alpha = .14f), Offset(left, 0f), Size(right - left, size.height))
            nearby.forEach { line ->
                val from = x(line.startMs)
                val to = x(line.endMs)
                drawLine(colors.inkMuted.copy(alpha = .5f), Offset(from, 8.dp.toPx()),
                    Offset(to, 8.dp.toPx()), 3.dp.toPx())
                val a = maxOf(left, from)
                val b = minOf(right, to)
                if (b > a) drawLine(colors.warn, Offset(a, 8.dp.toPx()), Offset(b, 8.dp.toPx()), 3.dp.toPx())
            }
            drawPeaks(bars, left, right, colors)
            drawGrip(left, colors)
            drawGrip(right, colors)
            if (playhead != null && playhead in window.start..window.end) {
                drawLine(colors.ink, Offset(x(playhead), 0f), Offset(x(playhead), size.height), 2.dp.toPx())
            }
        }
        if (label != null) Text(label, fontSize = 12.sp, color = colors.ink,
            modifier = Modifier.background(colors.surface, RoundedCornerShape(6.dp)).padding(5.dp))
    }
}

private fun DrawScope.drawPeaks(bars: FloatArray?, left: Float, right: Float, colors: KikuColors) {
    if (bars == null) {
        drawLine(colors.edge, Offset(0f, center.y), Offset(size.width, center.y), 2.dp.toPx())
        return
    }
    val step = size.width / bars.size
    bars.forEachIndexed { i, peak ->
        val x = (i + .5f) * step
        val h = maxOf(1.dp.toPx(), peak * size.height * .34f)
        val color = if (x in left..right) colors.live else colors.inkMuted.copy(alpha = .58f)
        drawLine(color, Offset(x, center.y - h), Offset(x, center.y + h), step * .62f, StrokeCap.Round)
    }
}

private fun DrawScope.drawGrip(x: Float, colors: KikuColors) {
    val w = 7.dp.toPx()
    drawLine(colors.live, Offset(x, 0f), Offset(x, size.height), 2.dp.toPx())
    drawRoundRect(colors.live, Offset(x - w, center.y - 3 * w), Size(2 * w, 6 * w), CornerRadius(w))
    drawLine(colors.onLive, Offset(x, center.y - w), Offset(x, center.y + w), 2.dp.toPx(), StrokeCap.Round)
}

@Composable
private fun Modifier.trimGestures(
    window: TurnRange, selection: TurnRange, onEdit: (TurnRange, Boolean) -> Unit
): Modifier {
    val current by rememberUpdatedState(selection)
    val edit by rememberUpdatedState(onEdit)
    return pointerInput(window) {
        val margin = 9.dp.toPx()
        val scale = window.length / (size.width - 2 * margin).coerceAtLeast(1f)
        var start = selection
        var updated = start
        var delta = 0f
        var handle: Boolean? = true
        detectHorizontalDragGestures(
            onDragStart = { at ->
                start = current
                updated = start
                delta = 0f
                val time = window.start + ((at.x - margin) * scale).roundToLong()
                val inside = minOf(time - start.start, start.end - time)
                handle = if (inside > minOf(22.dp.toPx() * scale, start.length * .29f)) null
                    else abs(time - start.start) < abs(time - start.end)
            },
            onDragEnd = { edit(updated, true) },
            onDragCancel = { edit(start, true) }
        ) { change, amount ->
            change.consume()
            delta += amount
            val ms = (delta * scale / 10).roundToLong() * 10
            updated = when (handle) {
                true -> start.edge(true, maxOf(window.start, start.start + ms), window.end)
                false -> start.edge(false, start.end + ms, window.end)
                null -> start.move(maxOf(ms, window.start - start.start), window.end)
            }
            edit(updated, false)
        }
    }.pointerInput(window) {
        detectTapGestures { at ->
            val margin = 9.dp.toPx()
            val fraction = ((at.x - margin) / (size.width - margin * 2).coerceAtLeast(1f)).coerceIn(0f, 1f)
            val time = window.start + (fraction * window.length).roundToLong()
            val left = abs(time - current.start) < abs(time - current.end)
            edit(current.edge(left, time, window.end), true)
        }
    }
}
