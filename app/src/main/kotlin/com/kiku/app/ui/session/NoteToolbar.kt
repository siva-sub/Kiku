package com.kiku.app.ui.session

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.components.QuietTextAction

/** Dock outside the scrolling content so the active editor always has a keyboard accessory. */
@Composable
internal fun NoteToolbar(editor: NoteEditor, onDone: () -> Unit) {
    val colors = KikuTheme.colors
    Column(Modifier.fillMaxWidth().background(colors.surfaceRaised).testTag("my-notes-toolbar")) {
        HorizontalDivider(color = colors.edge)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f).horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                NoteTool("undo", "Undo", undo, enabled = editor.canUndo, action = editor::undo)
                NoteTool("redo", "Redo", redo, enabled = editor.canRedo, action = editor::redo)
                for (format in NoteFormat.entries) {
                    if (format in groupStarts) Separator()
                    NoteTool(
                        format.name.lowercase(), format.label, glyphs.getValue(format),
                        active = editor.active(format), action = { editor.format(format) }
                    )
                }
                Spacer(Modifier.size(4.dp))
            }
            Separator()
            QuietTextAction("Done", onClick = onDone, modifier = Modifier.testTag("my-notes-save"))
        }
    }
}

@Composable
internal fun NoteScreenSizeButton(expanded: Boolean, onClick: () -> Unit) {
    if (expanded) NoteTool("collapse", "Collapse editor", collapse, action = onClick)
    else NoteTool("expand", "Expand editor", expand, action = onClick)
}

@Composable
private fun Separator() {
    VerticalDivider(Modifier.height(20.dp).padding(horizontal = 3.dp), color = KikuTheme.colors.edge)
}

@Composable
private fun NoteTool(
    tag: String,
    label: String,
    glyph: ImageVector,
    enabled: Boolean = true,
    active: Boolean? = null,
    action: () -> Unit
) {
    val colors = KikuTheme.colors
    val highlighted = active == true
    IconButton(
        onClick = action,
        enabled = enabled,
        modifier = Modifier.size(48.dp).testTag("my-notes-$tag").semantics { if (active != null) selected = active },
        colors = IconButtonDefaults.iconButtonColors(
            containerColor = if (highlighted) colors.live.copy(alpha = 0.13f) else Color.Transparent,
            contentColor = if (highlighted) colors.live else colors.ink,
            disabledContentColor = colors.inkMuted.copy(alpha = 0.38f)
        )
    ) { Icon(glyph, contentDescription = label) }
}

private val groupStarts = setOf(NoteFormat.BOLD, NoteFormat.HEADING_1, NoteFormat.BULLET, NoteFormat.STRIKE)

private fun glyph(path: String, weight: Float = 1.9f) = ImageVector.Builder(
    defaultWidth = 22.dp, defaultHeight = 22.dp, viewportWidth = 24f, viewportHeight = 24f
).addPath(
    pathData = PathParser().parsePathString(path).toNodes(),
    stroke = SolidColor(Color.Black), strokeLineWidth = weight,
    strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round
).build()

private val expand = glyph("M4 10V4H10 M14 4H20V10 M20 14V20H14 M10 20H4V14")
private val collapse = glyph("M4 10H10V4 M14 4V10H20 M20 14H14V20 M10 20V14H4")
private val undo = glyph("M8 5L3 10L8 15 M3 10H14C19 10 21 13 21 18")
private val redo = glyph("M16 5L21 10L16 15 M21 10H10C5 10 3 13 3 18")
private const val HEADING = "M3 5V19 M13 5V19 M3 12H13 "
private val glyphs = mapOf(
    NoteFormat.BOLD to glyph("M7 4H13A4 4 0 0 1 13 12H7 M7 4V20H14A4 4 0 0 0 14 12H10", 3f),
    NoteFormat.ITALIC to glyph("M10 4H19 M5 20H14 M15 4L9 20", 2.3f),
    NoteFormat.HEADING_1 to glyph(HEADING + "M17 13L20 11V19"),
    NoteFormat.HEADING_2 to glyph(HEADING + "M17 13C18 10 22 10 22 13Q22 15 17 19H22"),
    NoteFormat.HEADING_3 to glyph(HEADING + "M17 11H21L18 14Q22 14 22 17T17 19"),
    NoteFormat.BULLET to glyph("M4 5H5M4 12H5M4 19H5M10 5H21M10 12H21M10 19H21"),
    NoteFormat.NUMBER to glyph("M3 4L5 3V9 M3 15Q5 12 6 15Q6 17 3 20H6 M10 6H21M10 17H21", 1.7f),
    NoteFormat.TASK to glyph("M2 6L4 8L8 4 M2 16L4 18L8 14 M12 6H22 M12 16H22"),
    NoteFormat.CHECK to glyph("M19 11V19H4V4H15 M9 10L12 13L21 4"),
    NoteFormat.QUOTE to glyph("M4 14L4 11Q4 6 9 5M4 12H10V18H4Z M14 14V11Q14 6 19 5M14 12H20V18H14Z"),
    NoteFormat.STRIKE to glyph("M17 6Q15 3 11 4C6 5 6 10 11 11 M4 12H20 M16 15C18 20 9 22 6 17"),
    NoteFormat.CODE to glyph("M7 7L2 12L7 17 M17 7L22 12L17 17 M14 4L10 20")
)
