// SPDX-License-Identifier: Apache-2.0
package com.android.systemui.statusbar.policy

import android.animation.ValueAnimator
import android.graphics.Color
import android.graphics.RectF
import android.view.View
import android.view.ViewTreeObserver
import android.widget.TextView
import com.android.systemui.statusbar.featurepods.popups.ui.compose.WeatherIslandRegion
import com.android.systemui.statusbar.featurepods.popups.ui.view.DynamicIslandIconFader
import kotlin.math.roundToInt

/** Fade the compound drawable and the temperature without relayout or changing chip width. */
internal class WeatherVisibility(private val root: View, private val panel: CenteredWeatherPanel) {
    private var target: TextView? = null
    private var reduced = false
    private var speed = 1f
    private val location = IntArray(2)
    private val bounds = RectF()
    private var observer: ViewTreeObserver? = null
    private val preDraw = ViewTreeObserver.OnPreDrawListener {
        if (target === panel.view) panel.syncVisibility()
        update()
        true
    }
    private val changed: (Boolean, Float) -> Unit = { reduce, scale ->
        reduced = reduce
        speed = scale.coerceIn(0.5f, 2f)
        trackLayout()
        update()
    }

    private var tint = Color.WHITE
    private var weatherIcon: android.graphics.drawable.Drawable? = null
    private val icon = Part { opacity ->
        weatherIcon?.alpha = (255 * opacity).roundToInt()
    }
    private val temperature = Part { opacity ->
        val color = (tint and 0x00ffffff) or ((Color.alpha(tint) * opacity).roundToInt() shl 24)
        target?.let { if (it.currentTextColor != color) it.setTextColor(color) }
    }

    fun setTint(color: Int) {
        tint = color
        temperature.applyOpacity()
    }

    fun bind(view: TextView) {
        if (target !== view) {
            unbind()
            target = view
            if (view === panel.view) panel.show {
                trackLayout()
                update()
            }
            weatherIcon = view.compoundDrawablesRelative[0]
            WeatherIslandRegion.observe(changed)
        } else {
            weatherIcon = view.compoundDrawablesRelative[0]
        }
        trackLayout()
        update()
        icon.applyOpacity()
        temperature.applyOpacity()
    }

    fun unbind() {
        WeatherIslandRegion.remove(changed)
        icon.reset()
        temperature.reset()
        target = null
        weatherIcon = null
        trackLayout()
    }

    private fun trackLayout() {
        val needed = target != null && !(target === panel.view && panel.followsDecoration) &&
            (target === panel.view ||
            WeatherIslandRegion.active(root.display?.displayId ?: -1))
        if (needed && observer?.isAlive != true) {
            observer = root.viewTreeObserver.also { it.addOnPreDrawListener(preDraw) }
        } else if (!needed) {
            observer?.takeIf { it.isAlive }?.removeOnPreDrawListener(preDraw)
            observer = null
        }
    }

    fun update() {
        val view = target ?: return
        val display = root.display?.displayId ?: -1
        if (view === panel.view && panel.followsDecoration) {
            // The decoration already accounts for Island, ring and shade handoffs.
            if (!icon.atRest) icon.reset()
            if (!temperature.atRest) temperature.reset()
            return
        }
        if (!WeatherIslandRegion.active(display) || !view.isShown || view.width <= 0) {
            icon.show(true)
            temperature.show(true)
            return
        }
        view.getLocationOnScreen(location)
        val x = location[0].toFloat()
        val y = location[1].toFloat()
        val drawable = weatherIcon
        if (drawable != null) {
            val w = drawable.bounds.width()
            val h = drawable.bounds.height()
            val left = x + if (view.layoutDirection == View.LAYOUT_DIRECTION_RTL)
                view.width - view.paddingRight - w else view.paddingLeft
            val top = y + (view.height - h) / 2f
            bounds.set(left, top, left + w, top + h)
            icon.test(display)
        } else icon.show(true)

        val layout = view.layout
        if (!view.text.isNullOrEmpty() && layout != null && layout.lineCount > 0) {
            val left = x + view.compoundPaddingLeft - view.scrollX
            val baseline = y + view.baseline - view.scrollY
            bounds.set(left + layout.getLineLeft(0), baseline + view.paint.ascent(),
                left + layout.getLineRight(0), baseline + view.paint.descent())
            temperature.test(display)
        } else temperature.show(true)
    }

    private inner class Part(private val draw: (Float) -> Unit) {
        private var opacity = 1f
        private var visible = true
        private var animator: ValueAnimator? = null

        val atRest get() = visible && opacity == 1f

        fun applyOpacity() = draw(opacity)

        fun test(display: Int) {
            // No extra threshold on entry. Require a little clearance before restoring.
            val margin = if (visible) 0f else 2f * root.resources.displayMetrics.density
            show(!WeatherIslandRegion.covers(display, bounds, margin))
        }

        fun show(value: Boolean) {
            if (visible == value && !(reduced && animator?.isRunning == true)) return
            visible = value
            animator?.cancel()
            val end = if (value) 1f else 0f
            if (reduced || !ValueAnimator.areAnimatorsEnabled() || opacity == end) {
                opacity = end
                applyOpacity()
                return
            }
            val millis = if (value) DynamicIslandIconFader.SHOW_DURATION
                else DynamicIslandIconFader.HIDE_DURATION
            animator = ValueAnimator.ofFloat(opacity, end).apply {
                duration = (millis / speed * kotlin.math.abs(end - opacity)).toLong()
                addUpdateListener {
                    opacity = it.animatedValue as Float
                    applyOpacity()
                }
                start()
            }
        }

        fun reset() {
            animator?.cancel()
            animator = null
            visible = true
            opacity = 1f
            applyOpacity()
        }
    }
}
