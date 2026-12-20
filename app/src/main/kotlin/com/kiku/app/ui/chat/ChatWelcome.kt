package com.kiku.app.ui.chat

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiku.app.R
import com.kiku.app.controller.ChatProgress
import com.kiku.app.ui.KikuTheme
import com.kiku.app.ui.LocalReduceMotion
import com.kiku.app.ui.components.QuietTextAction
import kotlin.math.sin

private val starters = listOf(
    R.drawable.ic_chat_decision to "What did we decide?",
    R.drawable.ic_chat_todos to "Who’s doing what next?",
    R.drawable.ic_chat_question to "What’s still unresolved?"
)

@Composable
internal fun ChatWelcome(
    hasModel: Boolean, hasMeetings: Boolean, showPrompts: Boolean, onPrompt: (String) -> Unit,
    onSettings: (() -> Unit)?, modifier: Modifier = Modifier
) {
    val colors = KikuTheme.colors
    Column(modifier.fillMaxWidth().padding(horizontal = 27.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        if (showPrompts) {
            ChatMark(Modifier.size(52.dp))
            Spacer(Modifier.height(20.dp))
        }
        Text("Ask your meetings", fontSize = 27.sp, lineHeight = 34.sp, letterSpacing = (-0.7).sp,
            fontWeight = FontWeight.Medium, color = colors.ink, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        when {
            !hasModel -> {
                WelcomeHint("Choose a chat model to get started.")
                if (onSettings != null) QuietTextAction("Open settings", onSettings)
            }
            !hasMeetings -> WelcomeHint("Record or import a meeting first. Your answers will link back to it.")
            showPrompts -> {
                WelcomeHint("Get answers with links to the original words.")
                Spacer(Modifier.height(32.dp))
                starters.forEachIndexed { index, (icon, label) ->
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).testTag("chat-prompt-$index")
                        .clickable(role = Role.Button, onClick = { onPrompt(label) })
                        .heightIn(min = 54.dp).padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Icon(painterResource(icon), null, Modifier.size(20.dp), tint = colors.info)
                        Spacer(Modifier.width(14.dp))
                        Text(label, color = colors.ink, fontSize = 16.sp, lineHeight = 22.sp,
                            modifier = Modifier.weight(1f))
                        Icon(painterResource(R.drawable.ic_follow_arrow), null, Modifier.size(18.dp),
                            tint = colors.inkMuted)
                    }
                }
            }
        }
    }
}

@Composable
private fun WelcomeHint(label: String) {
    Text(label, color = KikuTheme.colors.inkMuted, fontSize = 14.sp, lineHeight = 20.sp, textAlign = TextAlign.Center)
}

@Composable
internal fun ChatChevron(expanded: Boolean) {
    val color = KikuTheme.colors.inkMuted
    Canvas(Modifier.size(14.dp).graphicsLayer { rotationZ = if (expanded) 180f else 0f }) {
        val mid = Offset(size.width / 2, size.height * 0.66f)
        listOf(0.17f, 0.83f).forEach {
            drawLine(color, Offset(size.width * it, size.height * 0.32f), mid, 1.6.dp.toPx(), StrokeCap.Round)
        }
    }
}

/** An audio waveform in the app accent. Motion never controls whether a result can be read. */
@Composable
internal fun ChatMark(modifier: Modifier, moving: Boolean = false) {
    val color = KikuTheme.colors.info
    val phase = if (moving && !LocalReduceMotion.current) {
        rememberInfiniteTransition(label = "Speaking").animateFloat(0f, 6.283185f,
            infiniteRepeatable(tween(1250, easing = LinearEasing)), label = "Wave")
    } else null
    val heights = remember { listOf(0.19f, 0.50f, 0.85f, 0.58f, 0.33f, 0.62f, 0.21f) }
    Canvas(modifier) {
        heights.forEachIndexed { index, h ->
            val x = size.width * (index + 0.5f) / heights.size
            val scale = phase?.let { 0.76f + 0.24f * sin(it.value + index * 0.92f) } ?: 1f
            val dy = size.height * h * scale / 2f
            drawLine(color, Offset(x, center.y - dy), Offset(x, center.y + dy),
                size.width * 0.089f, StrokeCap.Round)
        }
    }
}

@Composable
internal fun AnswerProgress(progress: ChatProgress?, modifier: Modifier = Modifier) {
    val colors = KikuTheme.colors
    Row(modifier.heightIn(min = 44.dp).semantics { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically) {
        ChatMark(Modifier.size(24.dp), moving = true)
        Spacer(Modifier.width(10.dp))
        val label = when (progress) {
            ChatProgress.READING -> "Reading excerpts…"
            ChatProgress.WRITING -> "Writing an answer…"
            ChatProgress.CHECKING -> "Checking sources…"
            null -> "Working on your question…"
        }
        Crossfade(label, animationSpec = tween(if (LocalReduceMotion.current) 0 else 150), label = "Chat progress") {
            Text(it, color = colors.inkMuted, fontSize = 15.sp)
        }
    }
}
