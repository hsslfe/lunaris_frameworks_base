/*
 * Copyright (C) 2026 Lunaris AOSP
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.statusbar.pipeline.shared.ui.binder

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.Drawable
import android.os.UserHandle
import android.provider.Settings
import android.util.AttributeSet
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.android.systemui.res.R
import com.android.systemui.statusbar.policy.Clock
import kotlin.math.max
import kotlin.math.roundToInt

internal data class ClockChipGrouping(
    val logo: Boolean = false,
    val weather: Boolean = false,
    val layout: Int = 0,
    val order: Int = 0,
) {
    companion object {
        private const val LOGO = "statusbar_clock_chip_logo"
        private const val WEATHER = "statusbar_clock_chip_weather"
        private const val LAYOUT = "statusbar_clock_chip_layout"
        private const val POSITION = "status_bar_weather_position"
        private const val LEGACY_ORDER = "status_bar_weather_order"
        val keys = listOf(LOGO, WEATHER, LAYOUT, POSITION, LEGACY_ORDER)

        fun read(context: Context): ClockChipGrouping {
            fun readInt(key: String) = Settings.System.getIntForUser(
                context.contentResolver, key, 0, UserHandle.USER_CURRENT
            )
            // Honor the previous order until Singularity migrates this user's position.
            val order = when (readInt(POSITION)) {
                0 -> readInt(LEGACY_ORDER).takeIf { it in 0..2 } ?: 0
                2 -> 2 // Before the logo
                3 -> 1 // Between the logo and clock
                else -> 0
            }
            return ClockChipGrouping(readInt(LOGO) == 1, readInt(WEATHER) == 1,
                readInt(LAYOUT).takeIf { it in 0..4 } ?: 0, order)
        }
    }
}

/** Keep the actual status views attached so changes never restart weather or logo loading. */
class ClockChipRow(context: Context, attrs: AttributeSet) : LinearLayout(context, attrs) {
    private val clock by lazy { requireViewById<Clock>(R.id.clock) }
    private val logo by lazy { requireViewById<ImageView>(R.id.statusbar_logo) }
    private val weather by lazy { requireViewById<TextView>(R.id.status_bar_weather_start) }
    private val forecast by lazy { requireViewById<View>(R.id.status_bar_weather_container) }
    private val logoPadding by lazy { logo.paddingEnd }
    private val weatherPadding by lazy { weather.paddingEnd }
    private var grouping = ClockChipGrouping()
    private val backgrounds = arrayOfNulls<Drawable>(3)
    private val divider = Paint(Paint.ANTI_ALIAS_FLAG)
    private val gap = (3 * resources.displayMetrics.density).roundToInt()
    private val members = arrayOfNulls<View>(3)

    internal fun configure(options: ClockChipGrouping, newPill: () -> Drawable?) {
        if (options.order != grouping.order) {
            // bringToFront reorders children without detaching their observers.
            when (options.order) {
                1 -> listOf(logo, forecast, clock)
                2 -> listOf(forecast, logo, clock)
                else -> listOf(logo, clock, forecast)
            }.forEach { it.bringToFront() }
        }
        grouping = options
        backgrounds.fill(null)
        if ((options.logo || options.weather) && clock.background != null) {
            backgrounds[0] = clock.background
            backgrounds[1] = newPill()
            if (options.logo && options.weather) backgrounds[2] = newPill()
            clock.background = null
        }
        // The mask must erase the shared background in the same isolated layer.
        val shared = backgrounds[0] != null
        // A hardware-accelerated child fade alone does not redraw its parent.
        clock.animate().setUpdateListener(if (shared) android.animation.ValueAnimator.AnimatorUpdateListener {
            invalidate()
        } else null)
        val mask = shared && clock.isMaskTextMode
        setLayerType(if (mask) LAYER_TYPE_SOFTWARE else LAYER_TYPE_NONE, null)
        if (mask) clock.setLayerType(LAYER_TYPE_NONE, null)
        for (child in listOf(logo, forecast)) {
            val included = shared && if (child === logo) options.logo else options.weather
            child.translationX = if (included) clock.translationX else 0f
            child.translationY = if (included) clock.translationY else 0f
        }
        setEndPadding(logo, logoPadding.takeUnless { shared && options.logo } ?: 0)
        setEndPadding(weather, weatherPadding.takeUnless { shared && options.weather } ?: 0)
        requestLayout()
        invalidate()
    }

    private fun setEndPadding(view: View, end: Int) {
        view.setPaddingRelative(view.paddingStart, view.paddingTop, end, view.paddingBottom)
    }

    private fun present(child: View): Boolean = child.visibility == VISIBLE && when (child) {
        forecast -> weather.visibility == VISIBLE
        logo -> logo.drawable != null
        else -> true
    }

    private fun included(child: View) = when (child) {
        logo -> grouping.logo
        forecast -> grouping.weather
        else -> true
    }

    private fun detached(child: View) = when (grouping.layout) {
        1 -> true
        3 -> child === forecast
        4 -> child === logo
        else -> false
    }

    private fun joined(first: View, second: View) =
        included(first) && included(second) && !detached(first) && !detached(second)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val active = backgrounds[0] != null && clock.visibility == VISIBLE
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            if (child === clock) continue
            val params = child.layoutParams as LayoutParams
            val pad = if (active && present(child) && included(child)) {
                max(gap, clock.paddingStart)
            } else 0
            params.leftMargin = pad
            params.rightMargin = pad
        }
        if (active && grouping.layout != 1) {
            // Only the outside edges need full pill padding. Count the clock's
            // own text insets once and preserve any user-set weather offset.
            var previous: View? = null
            for (index in 0 until childCount) {
                val child = getChildAt(index)
                if (!present(child)) continue
                val before = previous
                if (before != null && joined(before, child)) {
                    val right = if (layoutDirection == LAYOUT_DIRECTION_RTL) before else child
                    val left = if (right === before) child else before
                    if (left !== clock) {
                        (left.layoutParams as LayoutParams).rightMargin =
                            if (right === clock) gap - clock.paddingLeft else gap / 2
                    }
                    if (right !== clock) {
                        (right.layoutParams as LayoutParams).leftMargin =
                            if (left === clock) gap - clock.paddingRight else gap - gap / 2
                    }
                }
                previous = child
            }
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun drawPill(canvas: Canvas, index: Int, left: Int, right: Int) {
        val pill = backgrounds[index] ?: return
        if (right <= left) return
        pill.alpha = (255 * clock.alpha).roundToInt().coerceIn(0, 255)
        pill.setBounds(left, clock.top, right, clock.bottom)
        pill.draw(canvas)
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (backgrounds[0] != null && clock.visibility == VISIBLE && clock.alpha > 0f) {
            val saved = canvas.save()
            canvas.translate(clock.translationX, clock.translationY)
            drawGroups(canvas)
            canvas.restoreToCount(saved)
        }
        super.dispatchDraw(canvas)
    }

    private fun drawGroups(canvas: Canvas) {
        var count = 0
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (present(child) && child.width > 0) members[count++] = child
        }
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        var pill = 0
        var first = 0
        while (first < count) {
            val start = checkNotNull(members[first])
            if (!included(start)) {
                first++
                continue
            }
            var last = first
            // Never paint across a visible item excluded by the user or detached by the layout.
            while (last + 1 < count) {
                val next = checkNotNull(members[last + 1])
                if (!joined(checkNotNull(members[last]), next)) break
                last++
            }
            val end = checkNotNull(members[last])
            val left = if (rtl) end else start
            val right = if (rtl) start else end
            val inset = max(gap, clock.paddingStart)
            val x1 = left.left - if (left === clock) 0 else inset
            val x2 = right.right + if (right === clock) 0 else inset
            val before = if (first > 0 && included(checkNotNull(members[first - 1]))) gap else 0
            val after = if (last + 1 < count && included(checkNotNull(members[last + 1]))) gap else 0
            val startInset = before / 2
            val endInset = after - after / 2
            drawPill(canvas, pill++, x1 + (if (rtl) endInset else startInset),
                x2 - (if (rtl) startInset else endInset))
            if (grouping.layout == 2) {
                divider.color = clock.currentTextColor
                divider.alpha = (100 * clock.alpha).roundToInt().coerceIn(0, 255)
                divider.strokeWidth = resources.displayMetrics.density
                for (i in first until last) {
                    val child = checkNotNull(members[i])
                    val line = if (rtl) child.left + child.paddingLeft - gap / 2f
                        else child.right - child.paddingRight + gap / 2f
                    canvas.drawLine(line, clock.top + clock.height * .23f,
                        line, clock.bottom - clock.height * .23f, divider)
                }
            }
            first = last + 1
        }
    }
}
