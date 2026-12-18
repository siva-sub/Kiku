package com.kiku.app.overlay

import android.content.Context
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import com.kiku.app.BuildConfig
import androidx.compose.runtime.State
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.view.doOnLayout
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.kiku.app.controller.LiveSurfaceAction
import com.kiku.app.controller.LiveSurfaceState
import com.kiku.app.ui.KikuTheme

/**
 * One real overlay window. It owns the `TYPE_APPLICATION_OVERLAY` params, the Compose owners, the normalised
 * position and the drag state. It is not a service and it has no microphone; removing the view destroys every
 * owner in one place.
 */
internal class OverlayWindow(
    private val context: Context,
    private val state: State<LiveSurfaceState>,
    private val onAction: (LiveSurfaceAction) -> Unit,
    private val positionStore: OverlayPositionStore,
    private val onFailure: (LiveSurfaceState) -> Unit
) {
    private val windowManager: WindowManager? = context.getSystemService(WindowManager::class.java)
    private var view: ComposeView? = null
    private var owners: OverlayComposeOwners? = null
    private var params: WindowManager.LayoutParams? = null
    private var position = positionStore.load()
    private var dragOrigin = OverlayPoint(0, 0)
    private var dragTotalX = 0f
    private var dragTotalY = 0f
    private var dragging = false

    val isVisible: Boolean get() = view != null

    /** Adds the window. Returns false when the platform refused it; [onFailure] has already run. */
    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    // WindowManager and Compose surface failures are runtime exceptions with no useful common subtype;
    // the host maps every one of them to the same named window-failure fallback.
    fun show(): Boolean {
        if (view != null) return true
        val manager = windowManager
        if (manager == null) {
            onFailure(state.value)
            return false
        }
        position = positionStore.load()
        val owner = OverlayComposeOwners()
        val compose = ComposeView(context)
        view = compose
        owners = owner
        try {
            compose.setViewTreeLifecycleOwner(owner)
            compose.setViewTreeSavedStateRegistryOwner(owner)
            compose.setViewTreeViewModelStoreOwner(owner)
            compose.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            compose.setContent {
                KikuTheme {
                    LiveSurfacePanel(
                        state = state.value,
                        onAction = onAction,
                        drag = dragCallbacks
                    )
                }
            }
            val layout = newParams()
            val (container, insets) = geometry()
            val initial = position.placement(container, OverlaySize(dp(56), dp(56)), insets, marginPx())
            layout.x = initial.x
            layout.y = initial.y
            compose.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(changed: View) = Unit

                override fun onViewDetachedFromWindow(changed: View) {
                    if (view !== changed) return
                    view = null
                    owners?.destroy()
                    owners = null
                    params = null
                    dragging = false
                    onFailure(state.value)
                }
            })
            compose.addOnLayoutChangeListener {
                    changed, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
                if (changed === compose &&
                    (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop)
                ) {
                    applyPosition()
                }
            }
            params = layout
            manager.addView(compose, layout)
        } catch (failure: RuntimeException) {
            hide()
            onFailure(state.value)
            return false
        }
        compose.doOnLayout { if (view === compose) applyPosition() }
        return true
    }

    /** Idempotent: removes the view, destroys the lifecycle/saved-state/view-model owners and stops the drag. */
    fun hide() {
        val previous = view
        val previousOwners = owners
        view = null
        owners = null
        params = null
        dragging = false
        if (previous != null) runCatching { windowManager?.removeViewImmediate(previous) }
        previousOwners?.destroy()
    }

    fun applyPosition() {
        // Meter ticks must not snap a moving window back to the last saved anchor.
        if (dragging) return
        val compose = view ?: return
        val layout = params ?: return
        val manager = windowManager ?: return
        if (compose.width <= 0 || compose.height <= 0) return
        val (container, insets) = geometry()
        val point = position.placement(container, OverlaySize(compose.width, compose.height), insets, marginPx())
        if (layout.x == point.x && layout.y == point.y) return
        layout.x = point.x
        layout.y = point.y
        updateLayout(manager, compose, layout)
    }

    private val dragCallbacks = LiveSurfaceDragCallbacks(
        onDragStart = ::beginDrag,
        onDragBy = ::dragBy,
        onDragEnd = ::endDrag,
        onDragCancel = ::cancelDrag
    )

    private fun beginDrag() {
        val layout = params ?: return
        dragOrigin = OverlayPoint(layout.x, layout.y)
        dragTotalX = 0f
        dragTotalY = 0f
        dragging = true
    }

    private fun dragBy(dx: Float, dy: Float) {
        if (!dragging) return
        val compose = view ?: return
        val layout = params ?: return
        val manager = windowManager ?: return
        dragTotalX += dx
        dragTotalY += dy
        val (container, insets) = geometry()
        val panel = OverlaySize(compose.width.coerceAtLeast(1), compose.height.coerceAtLeast(1))
        val desired = OverlayPoint(dragOrigin.x + dragTotalX.toInt(), dragOrigin.y + dragTotalY.toInt())
        val point = OverlayPosition.fromPlacement(desired, container, panel, insets, marginPx())
            .placement(container, panel, insets, marginPx())
        if (layout.x == point.x && layout.y == point.y) return
        layout.x = point.x
        layout.y = point.y
        updateLayout(manager, compose, layout)
    }

    private fun endDrag() {
        if (!dragging) return
        dragging = false
        val compose = view ?: return
        val layout = params ?: return
        val manager = windowManager ?: return
        if (compose.width <= 0 || compose.height <= 0) return
        val (container, insets) = geometry()
        val panel = OverlaySize(compose.width, compose.height)
        val anchor = OverlayPosition.fromPlacement(
            placement = OverlayPoint(layout.x, layout.y),
            container = container,
            panel = panel,
            insets = insets,
            marginPx = marginPx()
        ).snappedToEdge()
        val point = anchor.placement(container, panel, insets, marginPx())
        layout.x = point.x
        layout.y = point.y
        updateLayout(manager, compose, layout)
        position = anchor
        positionStore.save(anchor)
    }

    private fun cancelDrag() {
        dragging = false
        val compose = view ?: return
        val layout = params ?: return
        val manager = windowManager ?: return
        if (layout.x == dragOrigin.x && layout.y == dragOrigin.y) return
        layout.x = dragOrigin.x
        layout.y = dragOrigin.y
        updateLayout(manager, compose, layout)
    }

    private fun updateLayout(manager: WindowManager, compose: ComposeView, layout: WindowManager.LayoutParams) {
        runCatching { manager.updateViewLayout(compose, layout) }
            .onFailure {
                hide()
                onFailure(state.value)
            }
    }

    private fun newParams(): WindowManager.LayoutParams = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WINDOW_FLAGS,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        title = "Kiku live controls"
        setFitInsetsTypes(0)
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_NEVER
    }

    private fun geometry(): Pair<OverlaySize, OverlayInsets> {
        val metrics = windowManager?.currentWindowMetrics ?: return OverlaySize(0, 0) to OverlayInsets(0, 0, 0, 0)
        val bounds = metrics.bounds
        val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
            WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
        )
        return OverlaySize(bounds.width(), bounds.height()) to
            OverlayInsets(insets.left, insets.top, insets.right, insets.bottom)
    }

    private fun marginPx(): Int = (MARGIN_DP * context.resources.displayMetrics.density).toInt()

    private fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).toInt()

    private companion object {
        const val MARGIN_DP = 8
        // FLAG_SECURE hides the live transcript from screen capture/recents in release. Debug keeps the
        // window capturable so UI tests and development screenshots show the surface.
        val WINDOW_FLAGS: Int
            get() = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                (if (BuildConfig.DEBUG) 0 else WindowManager.LayoutParams.FLAG_SECURE) or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
    }
}
