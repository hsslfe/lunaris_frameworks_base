/*
 * Copyright (C) 2026 Lunaris AOSP
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.statusbar.notification.liquidisland

import android.content.Context
import android.database.ContentObserver
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.os.Handler
import android.os.Looper
import android.os.SystemProperties
import android.provider.Settings
import android.util.Log
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.max
import kotlin.math.min

/** Track the user switch independently of temporary compositor availability. */
class IslandGlassMode(context: Context, private val onChange: () -> Unit) {
    private val resolver = context.contentResolver
    private val key = Settings.Global.DISABLE_WINDOW_BLURS
    private val defaultDisabled = if (SystemProperties.getBoolean("ro.custom.blur.enable", true)) 0 else 1
    var blurDisabled = false
        private set
    private var observing = false
    private val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            if (observing) refresh()
        }
    }

    private fun refresh() {
        val disabled = Settings.Global.getInt(resolver, key, defaultDisabled) != 0
        if (blurDisabled == disabled) return
        blurDisabled = disabled
        onChange()
    }

    fun start() {
        if (observing) return
        observing = true
        resolver.registerContentObserver(Settings.Global.getUriFor(key), false, observer)
        refresh()
    }

    fun stop() {
        if (!observing) return
        observing = false
        resolver.unregisterContentObserver(observer)
    }
}

class LiquidShape {
    var bodyCenterX = 0f
    var bodyCenterY = 0f
    var bodyHalfWidth = 0f
    var bodyHalfHeight = 0f
    var bodyRadius = 0f
    var sourceX = 0f
    var sourceY = 0f
    var sourceRadius = 0f
    var smoothing = 0f

    val bodyLeft: Float
        get() = bodyCenterX - bodyHalfWidth

    val bodyTop: Float
        get() = bodyCenterY - bodyHalfHeight

    val bodyRight: Float
        get() = bodyCenterX + bodyHalfWidth

    val bodyBottom: Float
        get() = bodyCenterY + bodyHalfHeight

    val hasBody: Boolean
        get() = bodyHalfWidth >= 0.5f && bodyHalfHeight >= 0.5f

    val isEmpty: Boolean
        get() = !hasBody && sourceRadius < 0.5f

    /** Shared by the notification window and the Settings preview. */
    fun updateDrop(
        e: Float, anchorX: Float, anchorY: Float, anchorRadius: Float,
        cx: Float, top: Float, w: Float, h: Float, radius: Float, pillH: Float,
    ) {
        if (e >= 1f) {
            setBody(cx, top + h / 2f, w, h, radius)
            sourceRadius = 0f
            smoothing = 0f
        } else {
            val source = anchorRadius
            val grow = smooth(0f, 0.42f, e)
            val travel = smooth(0.2f, 0.78f, e)
            val spread = smooth(0.56f, 1f, e)
            val dropRadius = lerp(source * 0.55f, pillH * 0.5f, grow) * smooth(0f, 0.08f, e)
            val stretch = sin(PI.toFloat() * travel) * 0.45f * (1f - spread)
            val bodyW = lerp(2f * dropRadius * (1f - 0.3f * stretch), w, spread)
            val bodyH = lerp(2f * dropRadius * (1f + stretch), h, spread)
            val bodyRadius = lerp(min(bodyW, bodyH) / 2f, radius, spread)
            val startY = anchorY + source * 0.2f
            setBody(
                lerp(anchorX, cx, travel),
                lerp(startY, top + bodyH / 2f, travel),
                bodyW,
                bodyH,
                bodyRadius,
            )
            sourceX = anchorX
            sourceY = anchorY
            sourceRadius = source * 0.95f * smooth(0f, 0.1f, e) * (1f - smooth(0.5f, 0.86f, e))
            smoothing = (source * 2.6f + dropRadius) * (1f - smooth(0.4f, 0.7f, e))
        }
    }

    private fun setBody(cx: Float, cy: Float, width: Float, height: Float, radius: Float) {
        bodyCenterX = cx
        bodyCenterY = cy
        bodyHalfWidth = max(width, 0f) / 2f
        bodyHalfHeight = max(height, 0f) / 2f
        bodyRadius = radius
    }

    private fun lerp(start: Float, end: Float, t: Float) = start + (end - start) * t

    private fun smooth(start: Float, end: Float, value: Float): Float {
        val t = ((value - start) / (end - start)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    fun bounds(out: RectF) {
        out.setEmpty()
        if (hasBody) out.set(bodyLeft, bodyTop, bodyRight, bodyBottom)
        if (sourceRadius >= 0.5f) {
            out.union(
                sourceX - sourceRadius,
                sourceY - sourceRadius,
                sourceX + sourceRadius,
                sourceY + sourceRadius,
            )
        }
        out.inset(-(smoothing * 0.25f + 2f), -(smoothing * 0.25f + 2f))
    }
}

class LiquidDropRenderer(private val highlightBand: Float) {
    private val shader: RuntimeShader? =
        try {
            RuntimeShader(SOURCE)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Liquid shader unavailable, using path fallback", e)
            null
        }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = highlightBand / 2f
        }
    private val bounds = RectF()
    private val body = RectF()
    private val neck = Path()

    fun drawGlass(canvas: Canvas, shape: LiquidShape, progress: Float) {
        // Keep fill opacity fixed from drop to pill. Motion only changes the sheen.
        draw(canvas, shape, 0xd91b273c.toInt(), 0.34f, 0.52f, 1f - progress.coerceIn(0f, 1f))
    }

    fun draw(
        canvas: Canvas, shape: LiquidShape, fillColor: Int, rim: Float, gloss: Float,
        glassMotion: Float = -1f,
    ) {
        if (shape.isEmpty) return
        val shader = shader
        if (shader == null) {
            drawFallback(canvas, shape, fillColor, rim)
            return
        }
        shape.bounds(bounds)
        shader.setFloatUniform(
            "uBody",
            shape.bodyCenterX,
            shape.bodyCenterY,
            max(shape.bodyHalfWidth, 0f),
            max(shape.bodyHalfHeight, 0f),
        )
        shader.setFloatUniform(
            "uRadius",
            min(shape.bodyRadius, min(shape.bodyHalfWidth, shape.bodyHalfHeight)).coerceAtLeast(0f),
        )
        shader.setFloatUniform("uSource", shape.sourceX, shape.sourceY, shape.sourceRadius)
        shader.setFloatUniform("uSmooth", shape.smoothing)
        shader.setFloatUniform(
            "uFill",
            Color.red(fillColor) / 255f,
            Color.green(fillColor) / 255f,
            Color.blue(fillColor) / 255f,
            Color.alpha(fillColor) / 255f,
        )
        shader.setFloatUniform("uLight", rim, gloss)
        shader.setFloatUniform("uBand", highlightBand)
        shader.setFloatUniform("uGlass", glassMotion)
        paint.shader = shader
        canvas.drawRect(bounds, paint)
    }

    private fun drawFallback(canvas: Canvas, shape: LiquidShape, fillColor: Int, rim: Float) {
        paint.shader = null
        paint.color = fillColor
        if (shape.hasBody) {
            body.set(shape.bodyLeft, shape.bodyTop, shape.bodyRight, shape.bodyBottom)
            val radius = min(shape.bodyRadius, min(shape.bodyHalfWidth, shape.bodyHalfHeight))
            canvas.drawRoundRect(body, radius, radius, paint)
            if (rim > 0f) {
                rimPaint.color = Color.argb((rim * 255).toInt().coerceIn(0, 255), 255, 255, 255)
                canvas.drawRoundRect(body, radius, radius, rimPaint)
            }
        }
        val sourceRadius = shape.sourceRadius
        if (sourceRadius < 0.5f) return
        canvas.drawCircle(shape.sourceX, shape.sourceY, sourceRadius, paint)
        val top = shape.bodyTop
        val gap = top - shape.sourceY
        if (!shape.hasBody || shape.smoothing <= 0f || gap <= 0f) return
        val start = sourceRadius * 0.85f
        val end = min(shape.bodyHalfWidth, max(sourceRadius * 1.6f, shape.smoothing * 0.5f))
        val waist =
            min(start, end) * (shape.smoothing / (shape.smoothing + gap)).coerceIn(0.1f, 1f)
        val midX = (shape.sourceX + shape.bodyCenterX) / 2f
        val midY = (shape.sourceY + top) / 2f
        neck.rewind()
        neck.moveTo(shape.sourceX - start, shape.sourceY)
        neck.quadTo(midX - waist, midY, shape.bodyCenterX - end, top + 1f)
        neck.lineTo(shape.bodyCenterX + end, top + 1f)
        neck.quadTo(midX + waist, midY, shape.sourceX + start, shape.sourceY)
        neck.close()
        canvas.drawPath(neck, paint)
    }

    private companion object {
        const val TAG = "LiquidDropRenderer"

        const val SOURCE =
            """
            uniform float4 uBody;
            uniform float uRadius;
            uniform float3 uSource;
            uniform float uSmooth;
            uniform float4 uFill;
            uniform float2 uLight;
            uniform float uBand;
            uniform float uGlass;

            float roundBox(float2 p, float2 b, float r) {
                float2 q = abs(p) - b + float2(r);
                return length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - r;
            }

            float liquid(float2 p) {
                float body = roundBox(p - uBody.xy, uBody.zw, uRadius);
                if (uSource.z <= 0.0) {
                    return body;
                }
                float drop = length(p - uSource.xy) - uSource.z;
                if (uSmooth <= 0.0) {
                    return min(body, drop);
                }
                float h = max(uSmooth - abs(body - drop), 0.0) / uSmooth;
                return min(body, drop) - h * h * uSmooth * 0.25;
            }

            half4 main(float2 p) {
                float d = liquid(p);
                float coverage = clamp(0.5 - d, 0.0, 1.0);
                if (coverage <= 0.0) {
                    return half4(0.0);
                }
                float4 color = float4(uFill.rgb * uFill.a, uFill.a);
                if (uGlass >= 0.0) {
                    float2 uv = (p - uBody.xy) / max(uBody.zw, float2(1.0));
                    float top = 1.0 - smoothstep(-1.0, 0.1, uv.y);
                    float2 spot = (uv + float2(0.37, 0.58)) * float2(2.4, 5.0);
                    float shine = max(0.0, 1.0 - dot(spot, spot));
                    float sheen = 0.085 * top + uGlass * (0.11 + 0.43 * shine * shine);
                    color.rgb = mix(color.rgb, float3(0.83, 0.9, 1.0) * color.a, sheen);
                }
                if (d > -uBand) {
                    float2 g = float2(
                        liquid(p + float2(1.0, 0.0)) - liquid(p - float2(1.0, 0.0)),
                        liquid(p + float2(0.0, 1.0)) - liquid(p - float2(0.0, 1.0)));
                    float2 n = g / max(length(g), 0.0001);
                    float band = 1.0 - smoothstep(0.0, uBand, -d);
                    float spec = pow(max(dot(n, float2(-0.28, -0.96)), 0.0), 4.0);
                    float glow = clamp(band * (uLight.x + uLight.y * spec), 0.0, 1.0);
                    color = float4(float3(glow) + color.rgb * (1.0 - glow),
                                   glow + color.a * (1.0 - glow));
                }
                return half4(color * coverage);
            }
            """
    }
}
