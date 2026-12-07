/*
 * Copyright (C) 2026 Lunaris AOSP
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.statusbar.pipeline.shared.ui.binder

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.net.Uri
import android.os.UserHandle
import android.provider.Settings
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** Independent per-user profiles for preset and custom-gradient clock chips. */
data class ClockChipAppearance(
    val shape: Int = 0,
    val backgroundMode: Int = 0,
    val backgroundColor: Int = -12232092,
    val fillStart: Int = -38037,
    val fillEnd: Int = -11612732,
    val fillAngle: Int = 0,
    val backgroundOpacity: Int = 100,
    val radius: Int = -1,
    val outlineEnabled: Int = 0,
    val outlineMode: Int = 0,
    val outlineColor: Int = -16722451,
    val outlineStart: Int = -16719635,
    val outlineEnd: Int = -16740921,
    val outlineAngle: Int = 0,
    val outlineWidth: Int = 4,
    val outlineOpacity: Int = 100,
    val outlinePattern: Int = 0,
    val paddingX: Int = -1,
    val paddingY: Int = -1,
    val offsetX: Int = 0,
    val offsetY: Int = 0,
) {
    companion object {
        private const val PRESET = "statusbar_clock_chip_appearance_"
        private const val CUSTOM = "statusbar_clock_chip_custom_appearance_"
        private val defaults = linkedMapOf(
            "shape" to 0,
            "background_mode" to 0,
            "background_color" to -12232092,
            "fill_start" to -38037,
            "fill_end" to -11612732,
            "fill_angle" to 0,
            "background_opacity" to 100,
            "radius" to -1,
            "outline_enabled" to 0,
            "outline_mode" to 0,
            "outline_color" to -16722451,
            "outline_start" to -16719635,
            "outline_end" to -16740921,
            "outline_angle" to 0,
            "outline_width" to 4,
            "outline_opacity" to 100,
            "outline_pattern" to 0,
            "padding_x" to -1,
            "padding_y" to -1,
            "offset_x" to 0,
            "offset_y" to 0,
        )
        private fun prefix(style: Int) = if (style == 13) CUSTOM else PRESET

        @JvmStatic fun uris(): List<Uri> = listOf(PRESET, CUSTOM).flatMap { prefix ->
            defaults.keys.map { Settings.System.getUriFor(prefix + it) }
        }

        fun matchesProfile(uri: Uri, style: Int): Boolean =
            uri.lastPathSegment?.startsWith(prefix(style)) == true

        @JvmStatic fun defaultsFor(style: Int): Map<String, Int> =
            defaults.mapKeys { prefix(style) + it.key }

        @JvmStatic fun read(context: Context, style: Int): ClockChipAppearance {
            fun get(key: String) = Settings.System.getIntForUser(context.contentResolver,
                prefix(style) + key, defaults.getValue(key), UserHandle.USER_CURRENT)
            return ClockChipAppearance(
                shape = get("shape").coerceIn(0, 11),
                backgroundMode = get("background_mode").coerceIn(0, 3),
                backgroundColor = get("background_color"),
                fillStart = get("fill_start"),
                fillEnd = get("fill_end"),
                fillAngle = get("fill_angle").coerceIn(0, 360),
                backgroundOpacity = get("background_opacity").coerceIn(0, 100),
                radius = get("radius").coerceIn(-1, 28),
                outlineEnabled = get("outline_enabled").coerceIn(0, 1),
                outlineMode = get("outline_mode").coerceIn(0, 2),
                outlineColor = get("outline_color"),
                outlineStart = get("outline_start"),
                outlineEnd = get("outline_end"),
                outlineAngle = get("outline_angle").coerceIn(0, 360),
                outlineWidth = get("outline_width").coerceIn(0, 10),
                outlineOpacity = get("outline_opacity").coerceIn(0, 100),
                outlinePattern = get("outline_pattern").coerceIn(0, 2),
                paddingX = get("padding_x").coerceIn(-1, 32),
                paddingY = get("padding_y").coerceIn(-1, 12),
                offsetX = get("offset_x").coerceIn(-20, 20),
                offsetY = get("offset_y").coerceIn(-10, 10),
            )
        }
    }

    fun wrap(context: Context, original: Drawable?, style: Int, nativeRadius: Float,
        gradientStart: Int, gradientEnd: Int, gradientAngle: Float): Drawable? {
        if (style !in 1..13) return original
        val changed = shape != 0 || radius >= 0 || backgroundMode != 0 ||
            backgroundOpacity != 100 || outlineEnabled != 0
        if (!changed && original != null) return original
        return AppearanceDrawable(context, original, style, nativeRadius,
            gradientStart, gradientEnd, gradientAngle, this)
    }
}

private class AppearanceDrawable(
    context: Context,
    private val base: Drawable?,
    private val styleId: Int,
    private val nativeRadius: Float,
    private val gradientStart: Int,
    private val gradientEnd: Int,
    private val gradientAngle: Float,
    private val c: ClockChipAppearance,
) : Drawable() {
    private val density = context.resources.displayMetrics.density
    private val accent = context.getColor(android.R.color.system_accent1_300)
    private val blue = context.getColor(android.R.color.holo_blue_light)
    private val shapePath = Path()
    // Both border masks are derived from the exact same outer silhouette.
    private val strokePath = Path()
    private val nativePath = Path()
    private val strokeGeometry = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
    }
    private val rect = RectF()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG)
    private val nativeStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = if (styleId == 2) accent else blue
    }
    private val geometry = c.shape != 0 || c.radius >= 0
    private val outlineOnly = styleId == 2 || styleId == 8
    private val useBase = c.backgroundMode == 0 && styleId != 13 &&
        !(outlineOnly && (geometry || c.outlineEnabled != 0))
    private val useNativeStroke = outlineOnly && geometry && c.backgroundMode == 0 &&
        c.outlineEnabled == 0
    private var drawableAlpha = 255

    init { if (geometry && useBase) flatten(base) }

    private fun flatten(d: Drawable?) {
        when (d) {
            is GradientDrawable -> d.cornerRadius = 0f
            is LayerDrawable -> for (i in 0 until d.numberOfLayers) flatten(d.getDrawable(i))
        }
    }

    override fun onBoundsChange(bounds: Rect) {
        base?.setBounds(bounds)
        rect.set(bounds)
        path(shapePath, rect)
        val width = min(c.outlineWidth * density / 2f,
            min(rect.width(), rect.height()) / 2f).coerceAtLeast(0f)
        fill.shader = null
        fill.color = Color.WHITE
        when (c.backgroundMode) {
            1 -> fill.color = accent
            2 -> fill.color = c.backgroundColor
            3 -> fill.shader = gradient(c.fillStart, c.fillEnd, c.fillAngle.toFloat())
            else -> if (styleId == 13) fill.shader = gradient(gradientStart, gradientEnd, gradientAngle)
        }
        stroke.shader = null
        stroke.color = if (c.outlineMode == 1) c.outlineColor else accent
        if (c.outlineMode == 2) {
            stroke.color = Color.WHITE
            stroke.shader = gradient(c.outlineStart, c.outlineEnd, c.outlineAngle.toFloat())
        }
        // A centered stroke on a scaled-down copy is not an inset contour:
        // diagonal, asymmetric and concave edges can visibly diverge. Instead
        // build the stroke on the real boundary, then keep its inner half.
        strokePath.reset()
        nativePath.reset()
        if (c.outlineEnabled != 0 && width > 0f) {
            buildInsideStroke(strokePath, width, c.outlinePattern)
        }
        if (useNativeStroke) {
            val nativeWidth = min((if (styleId == 2) 1f else 2f) * density,
                min(rect.width(), rect.height()) / 2f).coerceAtLeast(0f)
            buildInsideStroke(nativePath, nativeWidth, 0)
        }
        updateAlpha()
    }

    private fun buildInsideStroke(result: Path, width: Float, pattern: Int) {
        if (shapePath.isEmpty || width <= 0f) return
        strokeGeometry.strokeWidth = width * 2f
        strokeGeometry.strokeCap = if (pattern == 2) Paint.Cap.ROUND else Paint.Cap.BUTT
        val unit = width.coerceAtLeast(density)
        strokeGeometry.pathEffect = when (pattern) {
            1 -> DashPathEffect(floatArrayOf(unit * 3f, unit * 2f), 0f)
            2 -> DashPathEffect(floatArrayOf(unit * 0.15f, unit * 2.5f), 0f)
            else -> null
        }
        // Cache the filled intersection on bounds changes, not on every draw.
        if (strokeGeometry.getFillPath(shapePath, result)) {
            if (!result.op(shapePath, Path.Op.INTERSECT)) result.reset()
        } else {
            result.reset()
        }
    }

    private fun gradient(start: Int, end: Int, angle: Float): Shader? {
        if (rect.isEmpty) return null
        val rad = Math.toRadians(angle.toDouble())
        val dx = sin(rad).toFloat()
        val dy = -cos(rad).toFloat()
        val length = (abs(rect.width() * dx) + abs(rect.height() * dy)) / 2f
        return LinearGradient(rect.centerX() - dx * length, rect.centerY() - dy * length,
            rect.centerX() + dx * length, rect.centerY() + dy * length,
            start, end, Shader.TileMode.CLAMP)
    }

    private fun path(p: Path, r: RectF) {
        p.reset()
        if (r.isEmpty) return
        val l = r.left; val t = r.top; val x = r.right; val b = r.bottom
        val w = r.width(); val h = r.height()
        val half = min(w, h) / 2f
        val radius = if (c.radius >= 0) min(c.radius * density, half) else half
        val cut = min(w / 4f, h * 0.30f)
        fun round(a: Float, z: Float, q: Float, v: Float) {
            p.addRoundRect(r, floatArrayOf(a,a,z,z,q,q,v,v), Path.Direction.CW)
        }
        fun poly(vararg xy: Float) {
            p.moveTo(xy[0], xy[1])
            var i = 2
            while (i < xy.size) { p.lineTo(xy[i], xy[i+1]); i += 2 }
            p.close()
        }
        when (c.shape) {
            1 -> round(radius,radius,radius,radius)
            2 -> {
                val v = if (c.radius >= 0) radius else min(5f*density,half)
                round(v,v,v,v)
            }
            3 -> {
                p.moveTo(l+radius,t); p.lineTo(x-radius,t)
                p.cubicTo(x,t,x,t,x,t+radius); p.lineTo(x,b-radius)
                p.cubicTo(x,b,x,b,x-radius,b); p.lineTo(l+radius,b)
                p.cubicTo(l,b,l,b,l,b-radius); p.lineTo(l,t+radius)
                p.cubicTo(l,t,l,t,l+radius,t); p.close()
            }
            4 -> poly(l+cut,t,x,t,x,b-cut,x-cut,b,l,b,l,t+cut)
            5 -> {
                // Swept shoulders and sharp opposing corners, independent of paint.
                val sweep = min(w*0.30f,h*0.82f)
                val tip = min(w*0.08f,h*0.16f)
                p.moveTo(l+sweep,t); p.lineTo(x-tip,t)
                p.quadTo(x,t,x-tip*0.20f,t+tip)
                p.cubicTo(x-tip,b-sweep*0.12f,x-sweep*0.55f,b,x-sweep,b)
                p.lineTo(l+tip,b); p.quadTo(l,b,l+tip*0.20f,b-tip)
                p.cubicTo(l+tip,t+sweep*0.12f,l+sweep*0.55f,t,l+sweep,t); p.close()
            }
            6 -> poly(l+cut,t,x-cut,t,x,r.centerY(),x-cut,b,l+cut,b,l,r.centerY())
            7 -> poly(l+cut,t,x-cut,t,x,t+cut,x,b-cut,x-cut,b,l+cut,b,l,b-cut,l,t+cut)
            8 -> round(radius*0.2f,radius,radius*0.2f,radius)
            9 -> {
                val n = min(h*0.2f,w*0.12f)
                p.moveTo(l,t); p.lineTo(x,t); p.lineTo(x,r.centerY()-n)
                p.quadTo(x-2*n,r.centerY(),x,r.centerY()+n); p.lineTo(x,b)
                p.lineTo(l,b); p.lineTo(l,r.centerY()+n)
                p.quadTo(l+2*n,r.centerY(),l,r.centerY()-n); p.close()
            }
            10 -> round(radius,0f,radius,0f)
            // Exact corner radii from sb_date_bg8 and sb_date_bg11. Let
            // Path normalize the radii together for the actual chip bounds.
            11 -> round(28f*density,8f*density,28f*density,8f*density)
            else -> {
                val v = if (c.radius >= 0) c.radius*density else when (styleId) {
                    4 -> 16*density
                    5,6,7,12 -> 24*density
                    8,9,10,11 -> 28*density
                    else -> nativeRadius
                }
                if (styleId == 8 || styleId == 11) {
                    val small = if (c.radius >= 0) v*(8f/28f) else 8f*density
                    round(v,small,v,small)
                } else round(v,v,v,v)
            }
        }
    }

    override fun draw(canvas: Canvas) {
        if (bounds.isEmpty) return
        if (useBase) {
            if (geometry) {
                val save = canvas.save()
                canvas.clipPath(shapePath)
                base?.draw(canvas)
                canvas.restoreToCount(save)
            } else base?.draw(canvas)
        } else if (c.backgroundMode != 0 || styleId == 13) {
            canvas.drawPath(shapePath, fill)
        } else if (useNativeStroke) canvas.drawPath(nativePath, nativeStroke)
        if (c.outlineEnabled != 0 && !strokePath.isEmpty) canvas.drawPath(strokePath, stroke)
    }

    private fun updateAlpha() {
        val bg = drawableAlpha * c.backgroundOpacity / 100
        base?.alpha = bg
        fill.alpha = bg * (if (c.backgroundMode == 2) Color.alpha(c.backgroundColor) else 255) / 255
        nativeStroke.alpha = bg
        stroke.alpha = drawableAlpha * c.outlineOpacity / 100 *
            (if (c.outlineMode == 1) Color.alpha(c.outlineColor) else 255) / 255
    }

    override fun setAlpha(alpha: Int) {
        drawableAlpha = alpha.coerceIn(0,255)
        updateAlpha()
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        base?.colorFilter = colorFilter
        fill.colorFilter = colorFilter
        stroke.colorFilter = colorFilter
        nativeStroke.colorFilter = colorFilter
        invalidateSelf()
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
