package com.kiku.app.ui

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

/**
 * Reduce-motion is a hard requirement in `docs/design/ui-language.md`: expressive motion collapses to a
 * fade when the system animation scale is zero. The scale is observed rather than read once, because a
 * reader can turn animations off while Kiku is open.
 */
val LocalReduceMotion = staticCompositionLocalOf { false }

@Composable
fun rememberReduceMotion(): Boolean {
    val context = LocalContext.current
    var reduce by remember { mutableStateOf(animationScale(context) == 0f) }
    DisposableEffect(context) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                reduce = animationScale(context) == 0f
            }
        }
        context.contentResolver.registerContentObserver(
            Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE),
            false,
            observer
        )
        onDispose { context.contentResolver.unregisterContentObserver(observer) }
    }
    return reduce
}

private fun animationScale(context: Context): Float =
    Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)

@Composable
internal fun Modifier.destinationMotion(tab: KikuTab, live: Boolean): Modifier =
    screenEntrance(tab.ordinal, live)

/** Animate just the incoming page. Never keep an outgoing recorder, sheet or BackHandler alive. */
@Composable
internal fun Modifier.screenEntrance(destination: Int, live: Boolean): Modifier {
    val reduced = LocalReduceMotion.current
    var previous by remember { mutableIntStateOf(destination) }
    val direction = remember(destination) { destination.compareTo(previous) }
    val progress = remember(destination) { Animatable(if (direction == 0) 1f else 0f) }
    LaunchedEffect(destination, reduced) {
        previous = destination
        if (reduced) progress.snapTo(1f)
        else progress.animateTo(1f, tween(if (live) 120 else 200, easing = LinearOutSlowInEasing))
    }
    val sign = if (LocalLayoutDirection.current == LayoutDirection.Ltr) direction else -direction
    return graphicsLayer {
        alpha = progress.value
        translationX = if (reduced) 0f else sign * 24.dp.toPx() * (1f - progress.value)
    }
}
