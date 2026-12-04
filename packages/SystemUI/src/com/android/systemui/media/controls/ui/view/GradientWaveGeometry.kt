/*
 * Copyright (C) 2026 Lunaris AOSP
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.media.controls.ui.view

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** Shared notification and compact Now Bar gradient-wave geometry, in pixels. */
internal object GradientWaveGeometry {
    const val LAYER_COUNT = 3

    fun lift(
        distance: Float,
        length: Float,
        layer: Int,
        scale: Float,
        height: Float,
        phase: Float,
        amplitude: Float,
    ): Float {
        val taper = min(40f * scale, length / 2f)
        if (taper <= 0f || height <= 0f || amplitude <= 0f) return 0f
        val edge = (min(distance, length - distance) / taper).coerceIn(0f, 1f)
        val envelope = edge * edge * (3f - 2f * edge)
        val wavelength = (128f + layer * 26f) * scale
        val position = distance / wavelength * 2f * PI.toFloat()
        val crest = (cos(position - phase + layer * 1.9f) + 1f) / 2f
        val variation = 0.88f + 0.12f * sin(position * 0.47f + layer + phase * 0.3f)
        return (0.55f + 0.45f * crest) * variation * envelope *
            height * (1f - layer * 0.22f) * amplitude
    }
}
