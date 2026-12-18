package com.kiku.app.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File

/** Standalone fixtures need the same full-bleed surface and safe area that KikuRoot supplies. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun FixtureWindow(content: @Composable () -> Unit) {
    KikuTheme {
        val bars = WindowInsets.systemBars.union(WindowInsets.statusBarsIgnoringVisibility)
            .union(WindowInsets.displayCutout)
        Box(Modifier.fillMaxSize().background(KikuTheme.colors.surface).windowInsetsPadding(bars),
            contentAlignment = Alignment.TopCenter) { content() }
    }
}

/** Explicit, local-only photo run. Never photograph a background app or save notification icons. */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
internal fun SemanticsNodeInteraction.fixturePhoto(name: String) {
    if (InstrumentationRegistry.getArguments().getString("kiku.fixturePhoto") != "1") return
    val registry = InstrumentationRegistry.getInstrumentation()
    val context = registry.targetContext
    check(context.packageName == "com.kiku.app.offline.speech")
    val view = (fetchSemanticsNode().root as ViewRootForTest).view
    val automation = registry.uiAutomation
    // Compose is idle before the system has finished fading in a new Dialog window.
    automation.waitForIdle(350, 5_000)
    fun ownsWindow() = view.hasWindowFocus() && view.isShown &&
        automation.rootInActiveWindow?.packageName?.toString() == context.packageName
    check(ownsWindow()) { "Not the fixture window" }
    val ime = view.rootWindowInsets.getInsets(android.view.WindowInsets.Type.ime()).bottom
    if (name.startsWith("ime-")) check(ime > 0)
    val image = requireNotNull(automation.takeScreenshot())
    check(ownsWindow()) { "Fixture lost focus" }
    val height = view.rootWindowInsets.getInsetsIgnoringVisibility(android.view.WindowInsets.Type.statusBars()).top
    check(height > 0 && image.width == view.rootView.width)
    val copy = image.copy(Bitmap.Config.ARGB_8888, true)
    val paint = Paint().apply { color = image.getPixel(0, height / 2) }
    Canvas(copy).drawRect(image.width * .16f, 0f, image.width * .55f, height.toFloat(), paint)
    // Do not retain the keyboard’s private suggestion/clipboard strip.
    if (ime > 0) {
        val top = image.height - ime.toFloat()
        Canvas(copy).drawRect(0f, top, image.width.toFloat(), top + ime * .30f, paint)
    }
    File(context.cacheDir, "geometry-$name.png").outputStream().use {
        copy.compress(Bitmap.CompressFormat.PNG, 100, it)
    }
    copy.recycle()
    image.recycle()
}
