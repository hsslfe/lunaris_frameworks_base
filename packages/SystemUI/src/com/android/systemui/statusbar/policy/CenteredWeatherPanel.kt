// SPDX-License-Identifier: Apache-2.0
package com.android.systemui.statusbar.policy

import android.graphics.PixelFormat
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.widget.TextView
import com.android.systemui.cutoutprogress.NotchDecorationVisibility
import com.android.systemui.statusbar.notification.stack.MistDropStatusBar
import com.android.systemui.res.R
import kotlin.math.roundToInt

/** A small non-interactive window can extend below the status bar without enlarging its touch area. */
internal class CenteredWeatherPanel(private val root: View) {
    private val wm = root.context.getSystemService(WindowManager::class.java)
    private val density = root.resources.displayMetrics.density
    val view = TextView(root.context).apply {
        typeface = root.requireViewById<TextView>(R.id.status_bar_weather_start).typeface
        gravity = Gravity.CENTER
        includeFontPadding = false
        setSingleLine()
        compoundDrawablePadding = (2 * density).roundToInt()
        isClickable = false
        isFocusable = false
        visibility = View.GONE
        MistDropStatusBar.follow(this)
    }
    private var params: LayoutParams? = null
    private val location = IntArray(2)
    private var dx = 0
    private var dy = 0
    private var anchor: View? = null
    private var locked = false
    private val windowVisibility = android.view.ViewTreeObserver.OnWindowVisibilityChangeListener {
        syncVisibility()
    }
    private val rootLayout = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
        updatePosition()
    }

    private val decorationAlpha get() =
        if (anchor == null) NotchDecorationVisibility.alpha(root.display?.displayId ?: -1) else null
    val followsDecoration get() = decorationAlpha != null
    private var onPolicyChanged: (() -> Unit)? = null
    private var following = false
    private val decorationChanged: () -> Unit = {
        if (following != followsDecoration) {
            following = followsDecoration
            onPolicyChanged?.invoke()
        }
        syncVisibility()
    }

    fun show(onChange: () -> Unit) {
        onPolicyChanged = onChange
        following = followsDecoration
        NotchDecorationVisibility.observe(decorationChanged)
        if (params != null) return
        // Keep one window while switching policy. Reparenting to the status bar
        // during a profile change can leave the label detached or clipped.
        val manager = wm ?: return
        val p = LayoutParams(
            LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
            LayoutParams.TYPE_NAVIGATION_BAR_PANEL,
            LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCHABLE or
                LayoutParams.FLAG_LAYOUT_IN_SCREEN or LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            setFitInsetsTypes(0)
            windowAnimations = 0
            setTitle("StatusBarWeather")
        }
        syncVisibility()
        place(p)
        try {
            manager.addView(view, p)
        } catch (e: RuntimeException) {
            Log.w("StatusBarWeather", "Unable to attach centered weather", e)
            return
        }
        params = p
        view.addOnLayoutChangeListener(rootLayout)
        root.addOnLayoutChangeListener(rootLayout)
        root.viewTreeObserver.addOnWindowVisibilityChangeListener(windowVisibility)
    }

    fun position(x: Int, y: Int, slot: View?, onLockScreen: Boolean) {
        dx = (x.coerceIn(-60, 60) * density).roundToInt()
        dy = (y.coerceIn(-60, 60) * density).roundToInt()
        anchor = slot
        locked = onLockScreen
        syncVisibility()
        if (slot == null) updatePosition()
    }

    private fun updatePosition() {
        val p = params ?: return
        val oldX = p.x
        val oldY = p.y
        place(p)
        if ((oldX != p.x || oldY != p.y) && view.isAttachedToWindow) {
            wm?.updateViewLayout(view, p)
        }
    }

    private fun place(p: LayoutParams) {
        root.getLocationOnScreen(location)
        val center = location[0] + root.width / 2
        val slot = anchor
        if (slot != null) {
            val barY = location[1]
            slot.getLocationOnScreen(location)
            p.x = location[0] + slot.width / 2 - center + dx
            p.y = if (locked) barY + (root.height - view.height) / 2 + dy
                else location[1] + (slot.height - view.height) / 2 + dy
        } else {
            val cutout = root.rootWindowInsets?.displayCutout?.boundingRectTop?.takeUnless { it.isEmpty }
            p.x = (cutout?.centerX() ?: center) - center + dx
            p.y = (cutout?.bottom ?: (location[1] + root.height)) + dy
        }
    }

    fun syncVisibility() {
        if (anchor != null) updatePosition()
        decorationAlpha?.let {
            if (view.alpha != it) view.alpha = it
            return
        }
        // The unlocked status bar itself is invisible while keyguard is showing.
        if (locked) {
            view.alpha = 1f
            return
        }
        var opacity = if (root.isShown && root.windowVisibility == View.VISIBLE) 1f else 0f
        var parent: View? = root
        while (parent != null && opacity > 0f) {
            opacity *= parent.alpha
            parent = parent.parent as? View
        }
        if (view.alpha != opacity) view.alpha = opacity
    }

    fun dismiss() {
        NotchDecorationVisibility.remove(decorationChanged)
        onPolicyChanged = null
        removeWindow()
    }

    private fun removeWindow() {
        if (params == null) return
        params = null
        view.removeOnLayoutChangeListener(rootLayout)
        root.removeOnLayoutChangeListener(rootLayout)
        root.viewTreeObserver.removeOnWindowVisibilityChangeListener(windowVisibility)
        try {
            wm?.removeViewImmediate(view)
        } catch (e: IllegalArgumentException) {
            // The parent window already removed its panels.
        }
    }
}
