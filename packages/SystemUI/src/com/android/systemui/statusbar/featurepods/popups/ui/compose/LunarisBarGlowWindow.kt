/*
 * Copyright (C) 2026 Lunaris AOSP
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.statusbar.featurepods.popups.ui.compose

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.PixelFormat
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.Canvas as ComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.android.systemui.statusbar.notification.stack.MistDropStatusBar
import kotlin.math.ceil
import kotlinx.coroutines.flow.collect

internal val LocalBarGlowHost = compositionLocalOf<BarWindowGlowHost?> { null }
internal val LocalBarGlowTargetsEnabled = compositionLocalOf { false }
internal val LocalBarChipGlow = compositionLocalOf<BarChipGlow?> { null }

internal class BarChipGlow(
    val host: BarWindowGlowHost?,
    val role: Int,
    val opacity: () -> Float,
)

private fun Outline.toGlowPath(): Path = Path().apply {
    when (val outline = this@toGlowPath) {
        is Outline.Generic -> addPath(outline.path)
        is Outline.Rounded -> addRoundRect(outline.roundRect)
        is Outline.Rectangle -> addRect(outline.rect)
    }
}

/** Use the intersection of the real body shape and the legacy compact morph clip. */
internal fun barLegacyMorphShape(state: DynamicIslandCollapseState, body: Shape): Shape =
    object : Shape {
        override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
            val rest = (state.restDiameterPx ?: size.height * 0.45f).coerceAtMost(size.minDimension)
            val w = (rest + (size.width - rest) * state.widthFraction).coerceAtLeast(0f)
            val h = (rest + (size.height - rest) * state.heightFraction).coerceAtLeast(0f)
            val l = (size.width - w) / 2f
            val t = (size.height - h) / 2f
            val path = body.createOutline(size, layoutDirection, density).toGlowPath()
            val clip = Path().apply {
                addRoundRect(RoundRect(l, t, l + w, t + h, CornerRadius(minOf(w, h) / 2f)))
            }
            path.asAndroidPath().op(clip.asAndroidPath(), android.graphics.Path.Op.INTERSECT)
            return Outline.Generic(path)
        }
    }

/** Registers only actual, enabled chips. No layout padding or input-region changes. */
@Composable
internal fun barWindowOuterGlow(
    scope: BarChipGlow,
    effects: BarEffects,
    shape: Shape,
    rotation: State<Float>?,
): Modifier {
    if (!effects.outerGlow || effects.glowStrength <= 0f || effects.glowRadius <= 0 ||
        (scope.role and effects.outerGlowTarget) == 0) return Modifier
    val host = scope.host
    // Keyguard already has a full-height drawing surface. If a device rejects
    // the subwindow, retain the old inline halo rather than losing the feature.
    if (host == null || !host.canUseWindow) {
        return Modifier.barOuterGlow(effects, shape, rotation)
    }
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val entry = remember(host) { BarWindowGlowHost.Entry() }
    DisposableEffect(host, entry) {
        host.add(entry)
        onDispose { host.remove(entry) }
    }
    // The halo is drawn by another ViewRoot. A layer-only fade can finish without
    // another layout or pre-draw on the chip, especially after shade or recents.
    val currentOpacity by rememberUpdatedState(scope.opacity)
    LaunchedEffect(host, entry) {
        snapshotFlow { currentOpacity() }.collect { host.requestRefresh() }
    }
    SideEffect {
        entry.configure(shape, effects, rotation, scope.opacity, density, direction)
        host.requestRefresh()
    }
    return Modifier.onGloballyPositioned {
        entry.coordinates = it
        host.requestRefresh()
    }
}

/**
 * One trusted, non-touchable subwindow for the status-bar halo. The actual chip stays in the
 * status-bar window, which retains its original height, insets, gesture and touch handling.
 * Entries follow the transformed layout coordinates and are updated by existing draw traversal;
 * no repeating frame callback or polling is installed.
 */
internal class BarWindowGlowHost(private val source: View) {
    internal class Entry {
        var coordinates: LayoutCoordinates? = null
        private var shape: Shape? = null
        private var effects: BarEffects? = null
        private var rotation: State<Float>? = null
        private var opacity: () -> Float = { 0f }
        private var density: Density = Density(1f)
        private var direction = LayoutDirection.Ltr
        private var recordKey: RecordKey? = null
        private var pose: Pose? = null
        private var active = false
        private var path: Path? = null
        private var node: RenderNode? = null
        private var pad = 0
        private var blurRadius = -1f
        private val matrix = Matrix()
        private val matrixValues = FloatArray(9).apply { this[8] = 1f }
        private val drawScope = CanvasDrawScope()

        private data class RecordKey(
            val shape: Shape, val width: Int, val height: Int, val effects: BarEffects,
            val angle: Int, val density: Density, val direction: LayoutDirection,
        )
        private data class Pose(
            val x: Float, val y: Float, val a: Float, val b: Float,
            val c: Float, val d: Float, val alpha: Float,
        )

        fun configure(shape: Shape, effects: BarEffects, rotation: State<Float>?,
            opacity: () -> Float, density: Density, direction: LayoutDirection) {
            this.shape = shape
            this.effects = effects
            this.rotation = rotation
            this.opacity = opacity
            this.density = density
            this.direction = direction
        }

        fun update(dx: Int, dy: Int): Boolean {
            val coord = coordinates
            val config = effects
            val contour = shape
            val alpha = opacity().coerceIn(0f, 1f)
            if (coord == null || !coord.isAttached || config == null || contour == null ||
                alpha <= 0f || coord.size.width <= 0 || coord.size.height <= 0) {
                val changed = active
                active = false
                return changed
            }
            val w = coord.size.width
            val h = coord.size.height
            val origin = coord.localToWindow(Offset.Zero)
            val endX = coord.localToWindow(Offset(w.toFloat(), 0f))
            val endY = coord.localToWindow(Offset(0f, h.toFloat()))
            if (!origin.x.isFinite() || !origin.y.isFinite() ||
                !endX.x.isFinite() || !endX.y.isFinite() ||
                !endY.x.isFinite() || !endY.y.isFinite()) {
                val changed = active
                active = false
                return changed
            }
            val x = origin.x + dx
            val y = origin.y + dy
            val a = (endX.x - origin.x) / w
            val b = (endX.y - origin.y) / w
            val c = (endY.x - origin.x) / h
            val d = (endY.y - origin.y) / h
            val previous = pose
            val moved = previous == null || previous.x != x || previous.y != y ||
                previous.a != a || previous.b != b || previous.c != c || previous.d != d
            val angle = if (config.glowFollowsOutline && config.outlineStyle in 2..6)
                (config.outlineAngle + (rotation?.value?.toInt() ?: 0)) % 360 else 0
            // This runs on every status bar traversal, including unrelated clock and icon draws.
            val key = recordKey
            var changed = !active
            if (key == null || key.shape != contour || key.width != w || key.height != h ||
                key.effects != config || key.angle != angle || key.density != density ||
                key.direction != direction || node?.hasDisplayList() != true) {
                val next = RecordKey(contour, w, h, config, angle, density, direction)
                record(next)
                recordKey = next
                changed = true
            }
            if (moved || previous?.alpha != alpha) {
                pose = Pose(x, y, a, b, c, d, alpha)
                changed = true
            }
            if (moved) {
                matrixValues[0] = a
                matrixValues[1] = c
                matrixValues[2] = x
                matrixValues[3] = b
                matrixValues[4] = d
                matrixValues[5] = y
                matrix.setValues(matrixValues)
            }
            active = true
            return changed
        }

        private fun record(key: RecordKey) {
            val size = Size(key.width.toFloat(), key.height.toFloat())
            // A rotating gradient changes the brush, not the chip's clipping path.
            val old = recordKey
            val sameGeometry = old != null && old.width == key.width && old.height == key.height &&
                old.shape == key.shape && old.direction == key.direction && old.density == key.density
            val contour = (if (sameGeometry) path else null)
                ?: key.shape.createOutline(size, key.direction, key.density).toGlowPath().also { path = it }
            val radius = key.effects.glowRadius * key.density.density
            pad = ceil(radius * 2f).toInt().coerceAtLeast(2)
            val renderNode = node ?: RenderNode("LunarisBarOuterGlow").also { node = it }
            renderNode.setPosition(-pad, -pad, key.width + pad, key.height + pad)
            if (blurRadius != radius) {
                blurRadius = radius
                val sigma = (radius * 0.5f).coerceAtLeast(0.5f)
                renderNode.setRenderEffect(RenderEffect.createBlurEffect(sigma, sigma, Shader.TileMode.DECAL))
            }
            val canvas = renderNode.beginRecording()
            try {
                canvas.translate(pad.toFloat(), pad.toFloat())
                val brush = if (key.effects.glowFollowsOutline && key.effects.outlineStyle in 2..6)
                    outlineBrush(key.effects, size.width, size.height, key.angle)
                else SolidColor(key.effects.glowColor)
                drawScope.draw(key.density, key.direction, ComposeCanvas(canvas), size) {
                    drawPath(contour, brush)
                }
            } finally {
                renderNode.endRecording()
            }
        }

        fun isActive() = active

        fun bottom(): Float {
            val p = pose ?: return 0f
            val key = recordKey ?: return 0f
            return p.y + maxOf(0f, p.b * key.width, p.d * key.height,
                p.b * key.width + p.d * key.height) + pad * maxOf(1f, kotlin.math.abs(p.b) + kotlin.math.abs(p.d))
        }

        fun draw(canvas: Canvas, left: Int, top: Int) {
            if (!active || !canvas.isHardwareAccelerated) return
            // Window teardown can discard the list after update() but before the
            // replacement surface draws. The chip bounds and style can be identical.
            if (node?.hasDisplayList() != true) record(recordKey ?: return)
            val contour = path ?: return
            val renderNode = node ?: return
            val p = pose ?: return
            val config = effects ?: return
            val save = canvas.save()
            try {
                canvas.translate(-left.toFloat(), -top.toFloat())
                canvas.concat(matrix)
                // The glow is strictly outside the same silhouette, even for translucent chips.
                canvas.clipOutPath(contour.asAndroidPath())
                renderNode.setAlpha((config.glowStrength * p.alpha * 1.5f).coerceIn(0f, 1f))
                canvas.drawRenderNode(renderNode)
            } finally {
                canvas.restoreToCount(save)
            }
        }

        fun release() {
            active = false
            coordinates = null
            node?.discardDisplayList()
            node = null
            path = null
            recordKey = null
            blurRadius = -1f
        }
    }

    private val manager = source.context.getSystemService(WindowManager::class.java)
    private val entries = linkedSetOf<Entry>()
    private val screen = IntArray(2)
    private val window = IntArray(2)
    private val overlayLocation = IntArray(2)
    private var overlay: View? = null
    private var params: WindowManager.LayoutParams? = null
    private var observer: ViewTreeObserver? = null
    private var disposed = false
    private var pending = false
    private var windowPending = false
    private var wantedHeight = 0
    private var windowFailed by mutableStateOf(false)
    val canUseWindow: Boolean get() = !windowFailed
    private val preDraw = ViewTreeObserver.OnPreDrawListener { refresh(); true }
    private val statusBarAlphaListener = Runnable { syncStatusBarAlpha() }
    private val visibility = ViewTreeObserver.OnWindowVisibilityChangeListener { requestRefresh() }
    private val attach = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) {
            windowFailed = false
            listen()
            requestRefresh()
        }
        override fun onViewDetachedFromWindow(v: View) {
            cancelPendingTasks()
            unlisten()
            wantedHeight = 0
            removeWindow()
        }
    }
    private val refreshTask = Runnable { pending = false; refresh() }
    private val windowTask = Runnable { windowPending = false; updateWindow() }

    private fun cancelPendingTasks() {
        source.removeCallbacks(refreshTask)
        source.removeCallbacks(windowTask)
        pending = false
        windowPending = false
    }

    fun add(entry: Entry) {
        if (disposed || !entries.add(entry)) return
        if (entries.size == 1) {
            source.addOnAttachStateChangeListener(attach)
            listen()
        }
        requestRefresh()
    }

    fun remove(entry: Entry) {
        if (!entries.remove(entry)) return
        entry.release()
        if (entries.isEmpty()) {
            cancelPendingTasks()
            unlisten()
            source.removeOnAttachStateChangeListener(attach)
            wantedHeight = 0
            removeWindow()
        } else {
            // The remaining chips may be stationary, so clear the removed halo now.
            overlay?.invalidate()
            requestRefresh()
        }
    }

    private fun listen() {
        if (observer != null || !source.isAttachedToWindow || entries.isEmpty()) return
        observer = source.viewTreeObserver.also {
            it.addOnPreDrawListener(preDraw)
            it.addOnWindowVisibilityChangeListener(visibility)
        }
        MistDropStatusBar.addAlphaListener(statusBarAlphaListener)
        syncStatusBarAlpha()
    }

    private fun unlisten() {
        MistDropStatusBar.removeAlphaListener(statusBarAlphaListener)
        observer?.takeIf { it.isAlive }?.let {
            it.removeOnPreDrawListener(preDraw)
            it.removeOnWindowVisibilityChangeListener(visibility)
        }
        observer = null
    }

    // The halo is a separate window and does not inherit the root's RenderEffect.
    // Mirror only Liquid Drop's applied alpha; do not touch per-chip glow opacity.
    private fun syncStatusBarAlpha() {
        val view = overlay ?: return
        val alpha = MistDropStatusBar.getAlpha(source)
        if (view.alpha != alpha) view.alpha = alpha
    }

    fun requestRefresh() {
        if (disposed || pending || entries.isEmpty() || !source.isAttachedToWindow) return
        pending = true
        source.post(refreshTask)
    }

    private fun refresh() {
        if (disposed || entries.isEmpty()) return
        if (!source.isAttachedToWindow || !source.isShown || source.windowVisibility != View.VISIBLE) {
            wantedHeight = 0
            scheduleWindow()
            return
        }
        syncStatusBarAlpha()
        source.getLocationOnScreen(screen)
        source.getLocationInWindow(window)
        val dx = screen[0] - window[0]
        val dy = screen[1] - window[1]
        var changed = false
        var bottom = 0f
        for (entry in entries) {
            if (entry.update(dx, dy)) changed = true
            if (entry.isActive()) bottom = maxOf(bottom, entry.bottom())
        }
        wantedHeight = if (bottom > 0f) {
            // Keep a small top band instead of allocating a full-screen transparent surface.
            val reserve = ceil(52f * source.resources.displayMetrics.density).toInt()
            maxOf(source.rootView.height + reserve, ceil(bottom).toInt())
                .coerceAtMost(source.resources.displayMetrics.heightPixels.coerceAtLeast(1))
        } else 0
        if (changed) overlay?.invalidate()
        if ((wantedHeight > 0 && overlay == null && !windowFailed) ||
            (overlay != null && (wantedHeight == 0 || params?.height != wantedHeight))) scheduleWindow()
    }

    private fun scheduleWindow() {
        if (windowPending || disposed) return
        windowPending = true
        source.post(windowTask)
    }

    private fun updateWindow() {
        if (disposed || wantedHeight <= 0 || !source.isAttachedToWindow ||
            !source.isShown || source.windowVisibility != View.VISIBLE) {
            removeWindow()
            return
        }
        if (windowFailed || manager == null) return
        val existing = overlay
        if (existing != null) {
            val p = params ?: return
            if (p.height != wantedHeight) {
                p.height = wantedHeight
                try { manager.updateViewLayout(existing, p) }
                catch (e: RuntimeException) { Log.w(TAG, "Unable to resize halo", e); removeWindow(); windowFailed = true }
            }
            return
        }
        val token = source.applicationWindowToken ?: return
        val p = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, wantedHeight,
            WindowManager.LayoutParams.TYPE_APPLICATION_PANEL,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            this.token = token
            gravity = Gravity.TOP or Gravity.LEFT
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            setFitInsetsTypes(0)
            privateFlags = privateFlags or WindowManager.LayoutParams.PRIVATE_FLAG_TRUSTED_OVERLAY
            windowAnimations = 0
            setTitle("LunarisBarOuterGlow")
        }
        val view = object : View(source.context) {
            override fun onWindowVisibilityChanged(visibility: Int) {
                super.onWindowVisibilityChanged(visibility)
                if (visibility == View.VISIBLE) {
                    requestRefresh()
                    invalidate()
                }
            }

            override fun onDraw(canvas: Canvas) {
                super.onDraw(canvas)
                getLocationOnScreen(overlayLocation)
                for (entry in entries) entry.draw(canvas, overlayLocation[0], overlayLocation[1])
            }
        }.apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            isClickable = false
            isFocusable = false
            // A halo created during the heads-up fade must not flash at full opacity.
            alpha = MistDropStatusBar.getAlpha(source)
        }
        try {
            manager.addView(view, p)
            overlay = view
            params = p
        } catch (e: RuntimeException) {
            Log.w(TAG, "Unable to attach non-interactive halo", e)
            windowFailed = true
        }
    }

    private fun removeWindow() {
        val view = overlay ?: return
        overlay = null
        params = null
        try { manager?.removeViewImmediate(view) }
        catch (e: RuntimeException) { Log.w(TAG, "Unable to detach halo", e) }
    }

    fun dispose() {
        if (disposed) return
        disposed = true
        cancelPendingTasks()
        unlisten()
        source.removeOnAttachStateChangeListener(attach)
        entries.forEach { it.release() }
        entries.clear()
        removeWindow()
    }

    private companion object { const val TAG = "LunarisBarGlow" }
}
