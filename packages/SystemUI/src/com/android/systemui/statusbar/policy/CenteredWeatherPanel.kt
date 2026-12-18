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
import com.android.systemui.res.R
import kotlin.math.roundToInt

/** A small child window can extend below the status bar without enlarging its touch area. */
internal class CenteredWeatherPanel(private val root: View) {
    private val wm = root.context.getSystemService(WindowManager::class.java)
    private val anchor = root.requireViewById<View>(R.id.status_bar_end_side_content)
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
    }
    private var params: LayoutParams? = null
    private val location = IntArray(2)
    private var offset = 0
    private val windowVisibility = android.view.ViewTreeObserver.OnWindowVisibilityChangeListener {
        syncVisibility()
    }
    private val rootLayout = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
        position(offset)
    }

    private val decorationAlpha get() =
        NotchDecorationVisibility.alpha(root.display?.displayId ?: -1)
    val followsDecoration get() = decorationAlpha != null
    private var onPolicyChanged: (() -> Unit)? = null
    private val decorationChanged: () -> Unit = {
        val overlay = params?.type == LayoutParams.TYPE_NAVIGATION_BAR_PANEL
        if (overlay != followsDecoration) {
            removeWindow()
            attachWindow()
            onPolicyChanged?.invoke()
        }
        syncVisibility()
    }

    fun show(onChange: () -> Unit) {
        onPolicyChanged = onChange
        NotchDecorationVisibility.observe(decorationChanged)
        attachWindow()
    }

    private fun attachWindow() {
        if (params != null) return
        // A status bar child disappears when its parent is hidden, even if the
        // active decoration profile allows fullscreen or lockscreen display.
        val overlay = followsDecoration
        val token = if (overlay) null else (root.applicationWindowToken ?: return)
        val manager = wm ?: return
        val p = LayoutParams(
            LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
            if (overlay) LayoutParams.TYPE_NAVIGATION_BAR_PANEL else LayoutParams.TYPE_APPLICATION_PANEL,
            LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCHABLE or
                LayoutParams.FLAG_LAYOUT_IN_SCREEN or LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            this.token = token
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
        root.addOnLayoutChangeListener(rootLayout)
        root.viewTreeObserver.addOnWindowVisibilityChangeListener(windowVisibility)
    }

    fun position(dp: Int) {
        offset = dp.coerceIn(-20, 60)
        val p = params ?: return
        val oldX = p.x
        val oldY = p.y
        place(p)
        if ((oldX != p.x || oldY != p.y) && view.isAttachedToWindow) {
            wm?.updateViewLayout(view, p)
        }
    }

    private fun place(p: LayoutParams) {
        val cutout = root.rootWindowInsets?.displayCutout?.boundingRectTop?.takeUnless { it.isEmpty }
        root.getLocationOnScreen(location)
        val center = location[0] + root.width / 2
        p.x = (cutout?.centerX() ?: center) - center
        p.y = ((cutout?.bottom ?: (location[1] + root.height)) +
            (offset * density).roundToInt()).coerceAtLeast(0)
    }

    fun syncVisibility() {
        decorationAlpha?.let {
            if (view.alpha != it) view.alpha = it
            return
        }
        var opacity = if (anchor.isShown && root.windowVisibility == View.VISIBLE) 1f else 0f
        var parent: View? = anchor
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
        root.removeOnLayoutChangeListener(rootLayout)
        root.viewTreeObserver.removeOnWindowVisibilityChangeListener(windowVisibility)
        try {
            wm?.removeViewImmediate(view)
        } catch (e: IllegalArgumentException) {
            // The parent window already removed its panels.
        }
    }
}
