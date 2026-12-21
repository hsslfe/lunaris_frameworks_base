// SPDX-License-Identifier: Apache-2.0
package com.android.systemui.statusbar.pipeline.mobile.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.ShapeDrawable
import android.graphics.drawable.shapes.RectShape
import android.graphics.drawable.shapes.Shape
import android.text.TextPaint
import android.text.TextUtils
import com.android.systemui.common.shared.model.Icon
import com.android.systemui.statusbar.core.NewStatusBarIcons

/**
 * A text-shaped icon. Let the existing ImageView or Compose painter own the height, tint,
 * visibility and overlap with the signal bars, including the compact 6sp layout.
 */
internal class NetworkTypeLabelDrawable(label: String) : ShapeDrawable(RectShape()) {
    private val text: String
    private val originX: Float
    private val baseline: Float

    init {
        val metrics = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
            textSize = 64f
        }
        paint.set(metrics)
        // Bound even wide glyphs without stretching the status bar or breaking text clusters.
        text = TextUtils.ellipsize(label, metrics, metrics.textSize * 4.5f, TextUtils.TruncateAt.END)
            .toString()
        val ink = Rect()
        metrics.getTextBounds(text, 0, text.length, ink)
        val cap = Rect()
        metrics.getTextBounds("5G", 0, 2, cap)
        // Legacy RAT artwork includes vertical padding. Updated artwork fills its viewport.
        val padding = if (NewStatusBarIcons.isEnabled) 1 else cap.height() / 4
        val top = minOf(ink.top, cap.top)
        val bottom = maxOf(ink.bottom, cap.bottom)
        setIntrinsicHeight(bottom - top + 2 * padding)
        setIntrinsicWidth(ink.width().coerceAtLeast(1) + 2 * padding)
        originX = (padding - ink.left).toFloat()
        baseline = (padding - top).toFloat()
    }

    override fun onDraw(shape: Shape, canvas: Canvas, paint: Paint) {
        canvas.scale(shape.width / intrinsicWidth, shape.height / intrinsicHeight)
        canvas.drawText(text, originX, baseline, paint)
    }
}

internal fun Icon.Resource.withNetworkLabel(label: String?): Icon =
    if (label == null) this else Icon.Loaded(NetworkTypeLabelDrawable(label), contentDescription)
