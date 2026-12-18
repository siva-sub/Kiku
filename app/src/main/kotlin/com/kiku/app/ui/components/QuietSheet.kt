package com.kiku.app.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiku.app.ui.KikuSpacing
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.LocalReduceMotion

/**
 * The phone's bottom sheet: 55 % when it opens, draggable to full, dismissible by swiping down. It is
 * deliberately not a dialog — only permissions and egress consent block a decision (ADR-0025).
 *
 * [expanded] is owned by the caller so an Ask field can push the sheet to full height while the reader types.
 */
@Composable
fun QuietSheet(
    title: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    expanded: Boolean = false,
    onExpandedChange: (Boolean) -> Unit = {},
    fraction: Float = 0.55f,
    footer: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val colors = KikuTheme.colors
    val reduceMotion = LocalReduceMotion.current
    val target = if (expanded) 1f else fraction
    val heightFraction by animateFloatAsState(
        targetValue = target,
        animationSpec = if (reduceMotion) tween(0) else tween(240),
        label = "quietSheetHeight"
    )
    BackHandler { onDismiss() }
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.30f))) {
        // The scrim consumes taps outside the sheet. The sheet consumes taps on itself so a background tap
        // cannot dismiss a sheet the reader is interacting with.
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(Unit) { detectTapGestures { onDismiss() } }
        )
        Surface(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                // Constrain the sheet to the unobscured area, not the scrim or the screen behind it.
                .imePadding()
                .then(modifier)
                .fillMaxWidth()
                .fillMaxHeight(heightFraction)
                .pointerInput(Unit) { detectTapGestures { } },
            shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
            color = colors.surfaceRaised,
            border = androidx.compose.foundation.BorderStroke(1.dp, colors.edge)
        ) {
            Column(Modifier.fillMaxSize()) {
                SheetHandle(
                    expanded = expanded,
                    onExpandedChange = onExpandedChange,
                    onDismiss = onDismiss
                )
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = KikuSpacing.screen, vertical = KikuSpacing.hairline),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        title,
                        color = colors.ink,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f)
                    )
                    QuietIconAction("Close sheet", onDismiss, icon = com.kiku.app.R.drawable.ic_close)
                }
                Column(
                    Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        // Leave room for the focus ring above the keyboard, outside the scroll range.
                        .padding(bottom = KikuSpacing.medium)
                        .verticalScroll(rememberScrollState())
                        .padding(start = KikuSpacing.screen, end = KikuSpacing.screen, bottom = KikuSpacing.section)
                ) {
                    content()
                }
                if (footer != null) {
                    Box(Modifier.fillMaxWidth().padding(horizontal = KikuSpacing.screen)
                        .padding(bottom = KikuSpacing.medium)) { footer() }
                }
            }
        }
    }
}

@Composable
private fun SheetHandle(
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = KikuTheme.colors
    var dragged by remember { mutableFloatStateOf(0f) }
    Box(
        Modifier
            .fillMaxWidth()
            .height(32.dp)
            .pointerInput(expanded) {
                detectVerticalDragGestures(
                    onDragEnd = {
                        when {
                            dragged < -40f && !expanded -> onExpandedChange(true)
                            dragged > 60f && expanded -> onExpandedChange(false)
                            dragged > 60f && !expanded -> onDismiss()
                        }
                        dragged = 0f
                    },
                    onDragCancel = { dragged = 0f },
                    onVerticalDrag = { change, amount ->
                        change.consume()
                        dragged += amount
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        Spacer(Modifier.size(width = 40.dp, height = 4.dp).clip(RoundedCornerShape(2.dp)).background(colors.edge))
    }
}
