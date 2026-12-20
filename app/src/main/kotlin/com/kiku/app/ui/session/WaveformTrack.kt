package com.kiku.app.ui.session

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.text.style.TextAlign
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
    val label = waveformLabel(file, loading, bars, selection)
    val nearby = remember(window, lines) {
        lines.filter { it.endMs > window.start && it.startMs < window.end }
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(formatClock(window.start), color = colors.inkMuted, fontSize = 12.sp)
        Text(label, Modifier.weight(1f).padding(horizontal = 4.dp), textAlign = TextAlign.Center,
            color = if (bars == null) colors.inkMuted else colors.live, fontSize = 12.sp)
        Text(formatClock(window.end), color = colors.inkMuted, fontSize = 12.sp)
    }
    Box(Modifier.fillMaxWidth().height(144.dp).testTag("waveform-track").semantics {
        contentDescription = "Time range from ${preciseClock(selection.start)} to ${preciseClock(selection.end)}"
    }.trimGestures(window, selection, onEdit)) {
        Canvas(Modifier.fillMaxSize().padding(horizontal = 9.dp).then(
            if (bars == null) Modifier else Modifier.testTag("timing-waveform-ready")
        )) {
            fun x(t: Long) = ((t - window.start).toFloat() / window.length).coerceIn(0f, 1f) * size.width
            val left = x(selection.start)
            val right = x(selection.end)
            drawRect(colors.live.copy(alpha = .12f), Offset(left, 0f), Size(right - left, size.height))
            drawRuler(colors)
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
            val tight = right - left < 48.dp.toPx()
            drawGrip(left, if (tight) size.height / 6 else center.y, colors)
            drawGrip(right, if (tight) size.height * 5 / 6 else center.y, colors)
            if (playhead != null && playhead in window.start..window.end) {
                drawLine(colors.ink, Offset(x(playhead), 0f), Offset(x(playhead), size.height), 2.dp.toPx())
            }
        }
    }
}

private fun waveformLabel(file: File?, loading: Boolean, bars: FloatArray?, selection: TurnRange): String = when {
    file == null -> "No recording · timeline only"
    loading -> "Reading audio…"
    bars == null -> "Waveform unavailable · timeline only"
    else -> "${preciseClock(selection.length)} selected"
}

private fun DrawScope.drawRuler(colors: KikuColors) {
    for (tick in 0..20) {
        val x = size.width * tick / 20
        val major = tick % 5 == 0
        val length = if (major) 10.dp.toPx() else 5.dp.toPx()
        drawLine(if (major) colors.inkMuted else colors.edge, Offset(x, size.height - length),
            Offset(x, size.height), 1.dp.toPx())
    }
}

private fun DrawScope.drawPeaks(bars: FloatArray?, left: Float, right: Float, colors: KikuColors) {
    if (bars == null) {
        drawLine(colors.edge, Offset(0f, center.y), Offset(size.width, center.y), 2.dp.toPx())
        drawLine(colors.live, Offset(left, center.y), Offset(right, center.y), 3.dp.toPx())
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

private fun DrawScope.drawGrip(x: Float, y: Float, colors: KikuColors) {
    val w = 8.dp.toPx()
    drawLine(colors.live, Offset(x, 0f), Offset(x, size.height), 2.dp.toPx())
    drawRoundRect(colors.live, Offset(x - w, y - 3 * w), Size(2 * w, 6 * w), CornerRadius(w))
    drawLine(colors.onLive, Offset(x, y - w), Offset(x, y + w), 2.dp.toPx(), StrokeCap.Round)
}

private enum class DragPart { START, END, BOTH }

/** Stagger the grips for a short selection, leaving a full touch row for moving both edges. */
private fun TurnRange.dragPart(time: Long, radius: Float, heightFraction: Float): DragPart {
    val inside = minOf(time - start, end - time)
    return when {
        length < 2 * radius && inside >= -radius -> when {
            heightFraction < 1f / 3 -> DragPart.START
            heightFraction > 2f / 3 -> DragPart.END
            else -> DragPart.BOTH
        }
        inside > minOf(radius, length * .29f) -> DragPart.BOTH
        abs(time - start) < abs(time - end) -> DragPart.START
        else -> DragPart.END
    }
}

@Composable
private fun Modifier.trimGestures(
    window: TurnRange, selection: TurnRange, onEdit: (TurnRange, Boolean) -> Unit
): Modifier {
    val current by rememberUpdatedState(selection)
    val edit by rememberUpdatedState(onEdit)
    return pointerInput(window) {
        val margin = 9.dp.toPx()
        var scale = 0f
        var start = selection
        var updated = start
        var delta = 0f
        var handle = DragPart.START
        detectHorizontalDragGestures(
            onDragStart = { at ->
                start = current
                updated = start
                delta = 0f
                scale = window.length / (size.width - 2 * margin).coerceAtLeast(1f)
                val time = window.start + ((at.x - margin) * scale).roundToLong()
                handle = start.dragPart(time, 24.dp.toPx() * scale, at.y / size.height)
            },
            onDragEnd = { edit(updated, true) },
            onDragCancel = { edit(start, true) }
        ) { change, amount ->
            change.consume()
            delta += amount
            val ms = (delta * scale / 10).roundToLong() * 10
            updated = when (handle) {
                DragPart.START -> start.edge(true, maxOf(window.start, start.start + ms), window.end)
                DragPart.END -> start.edge(false, start.end + ms, window.end)
                DragPart.BOTH -> start.move(maxOf(ms, window.start - start.start), window.end)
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
