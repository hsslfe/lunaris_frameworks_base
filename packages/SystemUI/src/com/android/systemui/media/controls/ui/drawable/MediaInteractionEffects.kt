/*
 * Copyright (C) 2024-2026 Lunaris AOSP
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.systemui.media.controls.ui.drawable

import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.roundToInt

/** Shared, stateless media interaction rendering; hosts own their animation lifecycles. */
internal object MediaInteractionEffects {
    const val TAP_DURATION_MS = 750
    const val TRACK_DURATION_MS = 1150
    const val ARTWORK_FLIP_DURATION_MS = 340

    fun artworkFlipAngle(progress: Float): Float {
        val t = progress.coerceIn(0f, 1f)
        val eased = if (t < .5f) 4 * t * t * t else 1 - (2 - 2 * t).pow(3) / 2
        return eased * 180f
    }

    fun artworkFlipRotationY(angle: Float): Float =
        -(if (angle < 90f) angle else angle - 180f)

    fun drawTap(
        canvas: Canvas,
        paint: Paint,
        cx: Float,
        cy: Float,
        side: Float,
        density: Float,
        progress: Float,
        opacity: Float = 1f,
    ) {
        if (progress !in 0f..<1f || side <= 0f) return
        val e = 1 - (1 - progress).pow(3)
        val ring = (.95f + 1.15f * e) * side / 2
        val band = (9 + 11 * e) * density
        val outer = ring + band
        paint.shader = radial(cx, cy, ring, band, Color.WHITE, .4f * opacity * (1 - progress).pow(2))
        paint.alpha = 255
        canvas.drawCircle(cx, cy, outer, paint)
        paint.shader = null
    }

    fun drawTrack(
        canvas: Canvas,
        paint: Paint,
        width: Float,
        height: Float,
        cx: Float,
        cy: Float,
        density: Float,
        progress: Float,
        tone: Int,
    ) {
        if (progress !in 0f..<1f || width <= 0f || height <= 0f) return
        val e = 1f - (1f - progress).pow(3)
        val ring =
            28f * density + hypot(maxOf(cx, width - cx), maxOf(cy, height - cy)) * e
        val band = (28 + 56 * e) * density
        val color = blend(tone, Color.WHITE, .35f)
        paint.shader = radial(cx, cy, ring, band, color, .55f * (1 - progress).pow(2))
        paint.alpha = 255
        paint.blendMode = BlendMode.PLUS
        canvas.drawRect(0f, 0f, width, height, paint)
        paint.shader = null
        paint.blendMode = null
    }

    private fun radial(
        cx: Float,
        cy: Float,
        ring: Float,
        band: Float,
        color: Int,
        strength: Float,
    ): RadialGradient {
        val outer = ring + band
        return RadialGradient(
            cx, cy, outer,
            intArrayOf(alpha(color, 0f), alpha(color, 0f), alpha(color, strength), alpha(color, 0f)),
            floatArrayOf(0f, ((ring - band) / outer).coerceIn(0f, 1f), ring / outer, 1f),
            Shader.TileMode.CLAMP,
        )
    }

    fun alpha(color: Int, fraction: Float): Int =
        (color and 0x00ffffff) or
            ((Color.alpha(color) * fraction.coerceIn(0f, 1f)).roundToInt() shl 24)

    fun blend(a: Int, b: Int, t: Float): Int =
        Color.argb(
            (Color.alpha(a) + (Color.alpha(b) - Color.alpha(a)) * t).roundToInt(),
            (Color.red(a) + (Color.red(b) - Color.red(a)) * t).roundToInt(),
            (Color.green(a) + (Color.green(b) - Color.green(a)) * t).roundToInt(),
            (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).roundToInt(),
        )
}
