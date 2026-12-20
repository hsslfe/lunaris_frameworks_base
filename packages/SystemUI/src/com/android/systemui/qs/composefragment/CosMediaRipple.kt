/*
 * Copyright (C) 2026 The PenguinOS Project
 * Copyright (C) 2026 Lunaris AOSP
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.qs.composefragment

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RuntimeShader
import android.util.Log
import kotlin.math.hypot
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

@Composable
fun Modifier.cosMediaRipple(
    trigger: Any?,
    cornerRadius: Dp,
    enabled: Boolean,
    origin: DpOffset = DpOffset(40.dp, 40.dp),
    animateOnEnable: Boolean = true,
    suppressed: () -> Boolean = { false },
): Modifier {
    val progress = remember { Animatable(1f) }
    var lastTrigger by remember { mutableStateOf(trigger) }
    val rippleHolder = remember { MediaRippleHolder() }

    LaunchedEffect(trigger, enabled) {
        val triggerChanged = trigger != lastTrigger
        lastTrigger = trigger
        if (
            !enabled ||
                trigger == null ||
                (!triggerChanged && !animateOnEnable) ||
                suppressed()
        ) {
            progress.snapTo(1f)
            return@LaunchedEffect
        }
        progress.snapTo(0f)
        progress.animateTo(1f, tween(MediaRipple.DURATION_MS, easing = LinearEasing))
    }

    if (!enabled || trigger == null) return this
    return drawWithContent {
        drawContent()
        val p = progress.value
        if (p < 1f && size.width > 0f && size.height > 0f) {
            val ripple = rippleHolder.getOrCreate() ?: return@drawWithContent
            drawIntoCanvas {
                val canvas = it.nativeCanvas
                if (canvas.isHardwareAccelerated) {
                    val start = minOf(origin.x.toPx(), size.width / 2f)
                    ripple.draw(
                        canvas,
                        size.width,
                        size.height,
                        minOf(cornerRadius.toPx(), size.minDimension / 2f),
                        if (layoutDirection == LayoutDirection.Rtl) size.width - start else start,
                        minOf(origin.y.toPx(), size.height / 2f),
                        p,
                    )
                }
            }
        }
    }
}

internal class MediaRippleHolder {
    private var ripple: MediaRipple? = null
    private var failed = false

    fun getOrCreate(): MediaRipple? {
        if (failed) return null
        ripple?.let { return it }
        val created =
            runCatching { MediaRipple() }
                .onFailure {
                    failed = true
                    Log.w("CosMediaRipple", "Could not create the media ripple", it)
                }
                .getOrNull()
        ripple = created
        return created
    }
}

internal class MediaRipple {
    private val shader = RuntimeShader(SOURCE)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = this@MediaRipple.shader }

    fun draw(
        canvas: Canvas,
        width: Float,
        height: Float,
        cornerRadius: Float,
        centerX: Float,
        centerY: Float,
        progress: Float,
    ) {
        shader.setFloatUniform("uSize", width, height)
        shader.setFloatUniform("uRadius", cornerRadius)
        shader.setFloatUniform("uRippleCenter", centerX, centerY)
        // Move a single band completely past the farthest corner, including its tail.
        val reach = hypot(maxOf(centerX, width - centerX), maxOf(centerY, height - centerY))
        val halfWidth = width * 0.24f
        shader.setFloatUniform("uBand", progress * (reach + 2f * halfWidth) - halfWidth, halfWidth)
        canvas.drawRect(0f, 0f, width, height, paint)
    }

    companion object {
        const val DURATION_MS = 1666

        private val SOURCE =
            """
            uniform float2 uSize;
            uniform float uRadius;
            uniform float2 uRippleCenter;
            uniform float2 uBand;

            ${LightShaders.ROUNDED_BOX}

            half4 main(float2 xy) {
                float2 extent = uSize * 0.5;
                float d = roundedBox(xy - extent, extent, uRadius);
                float shape = 1.0 - smoothstep(-1.0, 1.0, d);
                if (shape < 0.001) {
                    return half4(0.0);
                }
                float dist = length(xy - uRippleCenter);
                float band = 1.0 - smoothstep(0.0, uBand.y, abs(dist - uBand.x));
                float wave = 0.32 * band * band;
                return half4(wave, wave, wave, wave) * shape;
            }
            """
                .trimIndent()
    }
}
