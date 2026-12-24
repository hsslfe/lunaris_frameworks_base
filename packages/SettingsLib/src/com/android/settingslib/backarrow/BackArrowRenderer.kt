/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.settingslib.backarrow

import android.graphics.DashPathEffect
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

class BackArrowRenderer {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val rect = RectF()
    private val radii = FloatArray(8)
    private val glassOnDark =
        LinearGradient(0f, -24f, 0f, 24f, 0x4DFFFFFF, 0x1AFFFFFF, Shader.TileMode.CLAMP)
    private val glassOnLight =
        LinearGradient(0f, -24f, 0f, 24f, 0x57281E22, 0x2E281E22, Shader.TileMode.CLAMP)
    private val glassRim =
        LinearGradient(
            0f,
            -24f,
            52f,
            24f,
            intArrayOf(0xE6FFFFFF.toInt(), 0x29FFFFFF, 0x6BFFFFFF),
            floatArrayOf(0f, .5f, 1f),
            Shader.TileMode.CLAMP,
        )

    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
    }
    private var indicatorColor: Int? = null
    private var rimColor = 0
    private var rimEnabled = false
    private var background = true
    private var fillOpacity: Float? = null

    fun setBackgroundOpacity(percent: Int?) {
        fillOpacity = percent?.coerceIn(0, 100)?.div(100f)
    }

    private fun fillBubble(color: Int, alpha: Float) {
        val opacity = fillOpacity
        if (opacity == null) fill(color, alpha) else fill(color or Color.BLACK, alpha * opacity)
    }

    private var arrowScale = 1f
    private var waveHeight = 1f
    private var waveWidth = 1f

    fun setGeometry(options: ArrowOptions) {
        arrowScale = options.size / 100f
        waveHeight = options.waveHeight / 100f
        waveWidth = options.waveWidth / 100f
    }

    // Each style draws its indicator last. The caller restores the canvas after draw().
    private fun scaleIndicator(c: Canvas, center: Float) {
        if (arrowScale != 1f) c.scale(arrowScale, arrowScale, center, 0f)
    }

    fun configure(options: ArrowOptions, accent: Int, showBackground: Boolean) {
        setGeometry(options)
        indicatorColor = if (options.monetIndicator) accent else options.indicatorColor
        background = showBackground
        rimEnabled = showBackground && options.rim != Rim.OFF
        rimColor = options.color ?: accent
        val width = options.width * .5f
        rimPaint.strokeWidth = width
        rimPaint.strokeCap = if (options.rim == Rim.DOTTED) Paint.Cap.ROUND else Paint.Cap.BUTT
        rimPaint.pathEffect = when (options.rim) {
            Rim.DASHED -> DashPathEffect(floatArrayOf(4f + width, 2f + width), 0f)
            Rim.DOTTED -> DashPathEffect(floatArrayOf(.05f, 2f + width), 0f)
            else -> null
        }
    }

    private fun outline(c: Canvas, alpha: Float) {
        if (!rimEnabled) return
        rimPaint.color = tone(rimColor, alpha)
        c.drawPath(path, rimPaint)
    }

    fun draw(
        c: Canvas,
        style: BackArrowStyle,
        f: BackArrowFrame,
        p: BackArrowPalette,
        tip: Boolean,
    ) {
        if (f.alpha <= 0f) return
        paint.clearShadowLayer()
        when (style) {
            BackArrowStyle.STOCK -> stock(c, f, p, tip)
            BackArrowStyle.CLASSIC -> classic(c, f, p, tip)
            BackArrowStyle.RING -> ring(c, f, p, tip)
            BackArrowStyle.WAVE -> wave(c, f, p, tip)
            BackArrowStyle.GLASS -> glass(c, f, p, tip)
            BackArrowStyle.NEON -> neon(c, f, p, tip)
            BackArrowStyle.ARROW -> arrow(c, f, p, tip)
            BackArrowStyle.WEDGE -> wedge(c, f, p, tip)
            BackArrowStyle.DOTS -> dots(c, f, p, tip)
            BackArrowStyle.NONE -> {}
        }
    }

    private fun stock(c: Canvas, f: BackArrowFrame, p: BackArrowPalette, tip: Boolean) {
        body(c, f, f.width)
        bubble(f.width, f.height, f.edgeRadius, f.farRadius)
        if (background) {
            fillBubble(p.bubble, f.alpha)
            c.drawPath(path, paint)
            outline(c, f.alpha)
        }
        stroke(indicatorColor ?: (if (background) p.on else p.line), min(f.arrowAlpha, f.alpha), 4f, false)
        scaleIndicator(c, f.width / 2)
        chevron(f.width / 2, f.arrowLength, f.arrowHeight, tip, if (f.twin) 8f else 0f)
        c.drawPath(path, paint)
    }

    private fun classic(c: Canvas, f: BackArrowFrame, p: BackArrowPalette, tip: Boolean) {
        val ink = indicatorColor ?: p.line
        val grow = sat(f.width / 44f)
        val bend = sat(max(f.arm, grow * .45f))
        val alpha = min(1f, grow * 1.6f) * f.alpha
        c.translate(f.translation + f.width / 2 + 1f + 7f * f.out, 0f)
        c.scale(f.scale, f.scale)
        stroke(ink, alpha, 2.6f)
        if (ink == Color.WHITE) shadow(2.4f, Color.BLACK, .5f * alpha)
        scaleIndicator(c, 0f)
        chevron(0f, .6f + 8.4f * bend, 10f + 1.5f * f.arm, tip, if (f.twin) 6f else 0f)
        c.drawPath(path, paint)
    }

    private fun ring(c: Canvas, f: BackArrowFrame, p: BackArrowPalette, tip: Boolean) {
        val grow = sat(f.width / 46f)
        val arm = f.arm
        val radius = 20f * f.scale + 12f * f.out
        val alpha = min(1f, grow * 1.5f) * f.alpha
        c.translate(f.translation + max(f.width, 40f) / 2, 0f)
        if (background) {
            val opacity = fillOpacity ?: 1f
            fill(if (p.dark) 0x99140E10.toInt() else 0xC7FFFFFF.toInt(),
                alpha * (1f - arm) * opacity)
            c.drawCircle(0f, 0f, radius, paint)
            stroke(if (p.dark) 0x3DFFFFFF else 0x2E000000, alpha, 2.6f)
            c.drawCircle(0f, 0f, radius, paint)
            fill(p.accent, alpha * arm * opacity)
            c.drawCircle(0f, 0f, radius, paint)
            stroke(p.accent, alpha, 2.6f)
            rect.set(-radius, -radius, radius, radius)
            c.drawArc(rect, -90f, 360f * max(grow, arm), false, paint)
            if (rimEnabled) {
                path.rewind()
                path.addCircle(0f, 0f, radius + 2.5f + rimPaint.strokeWidth / 2, Path.Direction.CW)
                outline(c, alpha)
            }
        }
        stroke(indicatorColor ?: p.mono, alpha * (1f - arm), 2.6f)
        scaleIndicator(c, 0f)
        chevron(0f, 6.4f, 7f, tip, if (f.twin) 5f else 0f)
        c.drawPath(path, paint)
        stroke(indicatorColor ?: (if (background) p.onAccent else p.line), alpha * arm, 2.6f)
        c.drawPath(path, paint)
    }

    private fun wave(c: Canvas, f: BackArrowFrame, p: BackArrowPalette, tip: Boolean) {
        val keep = 1f - f.out * f.out
        val swell = 10f * (1f - exp(-f.pull / 90f))
        val reach = ((f.translation + f.width) * .74f + swell) * keep * f.scale
        val depth = reach * waveWidth
        val half = (64f + 18f * sat(f.pull / 200f)) * waveHeight
        val alpha = if (f.out > 0f) keep else f.alpha
        path.rewind()
        path.moveTo(0f, -half)
        path.cubicTo(0f, -half * .45f, depth, -half * .42f, depth, 0f)
        path.cubicTo(depth, half * .42f, 0f, half * .45f, 0f, half)
        // Fill closes implicitly. Keep the rim open along the display edge.
        if (background) {
            fillBubble(p.bubble, alpha)
            c.drawPath(path, paint)
            outline(c, alpha)
        }
        stroke(indicatorColor ?: (if (background) p.on else p.line), alpha * min(f.arrowAlpha, sat((reach - 18f) / 14f)), 2.4f)
        val center = depth * .48f
        scaleIndicator(c, center)
        chevron(center, 5.2f, 6.2f, tip, if (f.twin) 5f else 0f)
        c.drawPath(path, paint)
    }

    private fun glass(c: Canvas, f: BackArrowFrame, p: BackArrowPalette, tip: Boolean) {
        val w = f.width
        val h = f.height
        if (w < 1f) return
        body(c, f, w)
        bubble(w, h, f.edgeRadius, f.farRadius)
        if (background) {
            // Keep the original glass at its native opacity. Fade its layers together
            // below that point and add a solid backing above it, leaving the rim alone.
            val native = BackArrowSettings.glassOpacity(p.tinted) / 100f
            val opacity = fillOpacity ?: native
            if (opacity > native) {
                val backing = (opacity - native) / (1f - native)
                fill(if (p.dark) BackArrowPalette.INK else Color.WHITE, f.alpha * backing)
                c.drawPath(path, paint)
            }
            val glassAlpha = f.alpha * min(1f, opacity / native)
            fill(Color.BLACK, glassAlpha)
            paint.shader = if (p.dark) glassOnDark else glassOnLight
            shadow(8f, Color.BLACK, .4f * glassAlpha, 3f)
            c.drawPath(path, paint)
            paint.clearShadowLayer()
            if (p.tinted) {
                fill(p.accent, .34f * glassAlpha)
                c.drawPath(path, paint)
            }
            c.save()
            c.clipPath(path)
            c.rotate(-17f, w * .4f, -h * .36f)
            fill(Color.WHITE, .2f * glassAlpha)
            rect.set(w * .04f, -h * .51f, w * .76f, -h * .21f)
            c.drawOval(rect, paint)
            c.restore()
            if (!rimEnabled) {
                stroke(Color.BLACK, f.alpha, 1.1f)
                paint.shader = glassRim
                c.drawPath(path, paint)
            }
            outline(c, f.alpha)
        }
        stroke(indicatorColor ?: (if (p.dark) Color.WHITE else BackArrowPalette.INK), min(f.arrowAlpha, f.alpha), 2.6f)
        scaleIndicator(c, w / 2)
        chevron(w / 2, f.arrowLength, f.arrowHeight, tip, if (f.twin) 6f else 0f)
        c.drawPath(path, paint)
    }

    private fun neon(c: Canvas, f: BackArrowFrame, p: BackArrowPalette, tip: Boolean) {
        val ink = indicatorColor ?: p.line
        val grow = sat(f.width / 44f)
        val arm = f.arm
        val alpha = min(1f, grow * 1.6f) * f.alpha
        val halo = alpha * (.35f + .25f * arm)
        c.translate(f.translation + f.width / 2 + 1f, 0f)
        c.scale(f.scale, f.scale)
        scaleIndicator(c, 0f)
        chevron(0f, 1.5f + 7.5f * sat(max(arm, grow * .5f)), 10f, tip, if (f.twin) 7f else 0f)
        stroke(ink, halo, 5f)
        shadow(6f + 11f * arm, ink, halo)
        c.drawPath(path, paint)
        stroke(ink, alpha, 3f)
        shadow(3f + 6f * arm, ink, alpha)
        c.drawPath(path, paint)
        paint.clearShadowLayer()
        stroke(indicatorColor ?: Color.WHITE, alpha * (.5f + .45f * arm), 1.2f)
        c.drawPath(path, paint)
        if (f.out > 0f && f.out < 1f) {
            val flash = (1f - f.out) * .8f
            val burst = 1f + 1.6f * f.out
            stroke(ink, flash, 2f)
            shadow(9f, ink, flash)
            c.scale(burst, burst)
            c.drawPath(path, paint)
        }
    }

    private fun arrow(c: Canvas, f: BackArrowFrame, p: BackArrowPalette, tip: Boolean) {
        val reach = min(34f * (1f - exp(-f.pull / 70f)), max(0f, f.room - 20f - f.width))
        val w = f.width + reach
        val h = f.height * .84f
        body(c, f, w)
        bubble(w, h, min(f.edgeRadius, h / 2), h / 2)
        if (background) {
            fillBubble(p.bubble, f.alpha)
            c.drawPath(path, paint)
            outline(c, f.alpha)
        }
        if (w < 34f) return
        scaleIndicator(c, w / 2)
        val head = if (tip) 15f else w - 15f
        val wing = if (tip) 6f else -6f
        path.rewind()
        path.moveTo(15f, 0f)
        path.lineTo(w - 15f, 0f)
        path.moveTo(head + wing, -6f)
        path.lineTo(head, 0f)
        path.lineTo(head + wing, 6f)
        if (f.twin) {
            path.moveTo(head + 2 * wing, -6f)
            path.lineTo(head + wing, 0f)
            path.lineTo(head + 2 * wing, 6f)
        }
        stroke(indicatorColor ?: (if (background) p.on else p.line), min(f.arrowAlpha, f.alpha), 2.6f)
        c.drawPath(path, paint)
    }

    private fun wedge(c: Canvas, f: BackArrowFrame, p: BackArrowPalette, tip: Boolean) {
        val ink = indicatorColor ?: p.line
        val grow = sat(f.width / 44f)
        val length = (10f + 4f * f.arm) * grow
        val half = (8.5f + 2.5f * f.arm) * (.4f + .6f * grow)
        val front = if (tip) -length / 2 else length / 2
        val alpha = min(1f, grow * 1.5f) * f.alpha
        c.translate(f.translation + f.width / 2, 0f)
        c.scale(f.scale, f.scale)
        path.rewind()
        scaleIndicator(c, 0f)
        path.moveTo(front, 0f)
        path.lineTo(-front, -half)
        path.lineTo(-front, half)
        path.close()
        if (f.twin) {
            val lead = 2.4f * front
            path.moveTo(front + lead, 0f)
            path.lineTo(-front + lead, -half)
            path.lineTo(-front + lead, half)
            path.close()
        }
        stroke(ink, alpha, 4f)
        paint.style = Paint.Style.FILL_AND_STROKE
        shadow(3.2f, Color.BLACK, .45f * alpha)
        c.drawPath(path, paint)
    }

    private fun dots(c: Canvas, f: BackArrowFrame, p: BackArrowPalette, tip: Boolean) {
        val ink = indicatorColor ?: p.line
        val grow = sat(f.width / 46f)
        val length = max(0f, 14f * grow - 2f * f.arm - sat(f.pull / 360f))
        val half = 13.5f - 2f * grow + 2f * f.arm
        val centre = f.translation + f.width / 2 + 1f
        val front = if (tip) centre - length / 2 else centre + length / 2
        val step = if (tip) length / 3 else -length / 3
        val alpha = min(f.arrowAlpha, f.alpha)
        path.rewind()
        scaleIndicator(c, centre)
        trail(front, step, half)
        if (f.twin) trail(front + if (tip) -6f else 6f, step, half)
        fill(ink, alpha)
        if (ink == Color.WHITE) shadow(1.6f, Color.BLACK, .5f * alpha)
        c.drawPath(path, paint)
    }

    private fun trail(front: Float, step: Float, half: Float) {
        path.addCircle(front, 0f, 1.5f, Path.Direction.CW)
        for (i in 1..3) {
            path.addCircle(front + step * i, half * i / 3, 1.5f, Path.Direction.CW)
            path.addCircle(front + step * i, -half * i / 3, 1.5f, Path.Direction.CW)
        }
    }

    private fun body(c: Canvas, f: BackArrowFrame, width: Float) {
        c.translate(f.translation + width / 2, 0f)
        c.scale(f.scale, f.scale)
        c.translate(-width / 2, 0f)
    }

    private fun bubble(width: Float, height: Float, edge: Float, far: Float) {
        rect.set(0f, -height / 2, width, height / 2)
        radii[0] = edge
        radii[1] = edge
        radii[2] = far
        radii[3] = far
        radii[4] = far
        radii[5] = far
        radii[6] = edge
        radii[7] = edge
        path.rewind()
        path.addRoundRect(rect, radii, Path.Direction.CW)
    }

    private fun chevron(centre: Float, length: Float, half: Float, tip: Boolean, twin: Float) {
        val back = if (tip) centre + length / 2 else centre - length / 2
        val front = if (tip) centre - length / 2 else centre + length / 2
        path.rewind()
        path.moveTo(back, -half)
        path.lineTo(front, 0f)
        path.lineTo(back, half)
        if (twin > 0f) {
            val lead = if (tip) -twin else twin
            path.moveTo(back + lead, -half)
            path.lineTo(front + lead, 0f)
            path.lineTo(back + lead, half)
        }
    }

    private fun fill(color: Int, alpha: Float) {
        paint.shader = null
        paint.style = Paint.Style.FILL
        paint.color = tone(color, alpha)
    }

    private fun stroke(color: Int, alpha: Float, width: Float, round: Boolean = true) {
        paint.shader = null
        paint.style = Paint.Style.STROKE
        paint.color = tone(color, alpha)
        paint.strokeWidth = width
        paint.strokeCap = if (round) Paint.Cap.ROUND else Paint.Cap.SQUARE
        paint.strokeJoin = if (round) Paint.Join.ROUND else Paint.Join.MITER
    }

    private fun shadow(radius: Float, color: Int, alpha: Float, dy: Float = 0f) {
        paint.setShadowLayer(radius, 0f, dy, tone(color, alpha))
    }

    private fun tone(color: Int, alpha: Float): Int {
        val a = (Color.alpha(color) * sat(alpha) + .5f).toInt()
        return (color and 0xFFFFFF) or (a shl 24)
    }

    private fun sat(value: Float): Float = value.coerceIn(0f, 1f)

}
