package com.kiku.app.ui.session

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiku.app.ui.KikuTheme
import com.kiku.core.Utterance

/** One mixed source, separate timeline strips. Never draw artificial sources for unseparated words. */
@Composable
internal fun OverlapLanes(window: TurnRange, selected: TurnRange, lines: List<Utterance>) {
    val colors = KikuTheme.colors
    for (line in lines.take(2)) {
        val start = maxOf(selected.start, line.startMs)
        val end = minOf(selected.end, line.endMs)
        Column(Modifier.fillMaxWidth().testTag("overlap-lane-${line.id}")) {
            Row {
                Text("${line.speaker.display}  ·  ${line.displayText}", color = colors.ink, fontSize = 13.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Text("Overlap ${preciseClock(end - start)}", color = colors.warn, fontSize = 12.sp,
                    modifier = Modifier.padding(start = 8.dp))
            }
            Canvas(Modifier.fillMaxWidth().height(10.dp).padding(horizontal = 9.dp)) {
                fun x(ms: Long) = ((ms - window.start).toFloat() / window.length).coerceIn(0f, 1f) * size.width
                val top = 3.dp.toPx()
                val radius = CornerRadius(2.dp.toPx())
                drawRoundRect(colors.edge, Offset(0f, top), Size(size.width, 4.dp.toPx()), radius)
                drawRoundRect(colors.inkMuted, Offset(x(line.startMs), top),
                    Size(x(line.endMs) - x(line.startMs), 4.dp.toPx()), radius)
                drawRoundRect(colors.warn, Offset(x(start), top), Size(x(end) - x(start), 4.dp.toPx()), radius)
            }
        }
    }
}
