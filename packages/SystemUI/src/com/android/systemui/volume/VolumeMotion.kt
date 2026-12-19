/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.volume

import android.animation.ValueAnimator
import android.content.Context
import android.os.UserHandle
import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

internal fun Context.volumeMotionEnabled(): Boolean =
    ValueAnimator.areAnimatorsEnabled() && Settings.Secure.getIntForUser(
        contentResolver, "lunaris_volume_panel_animations", 1, UserHandle.USER_CURRENT
    ) != 0

@Composable
internal fun rememberVolumeMotion(session: Boolean = true): Boolean {
    val context = LocalContext.current
    return remember(context, session) { session && context.volumeMotionEnabled() }
}

// About 8% overshoot. A new key press retargets the running spring.
internal val VolumeLevelSpring = spring<Float>(
    dampingRatio = 0.62f, stiffness = 215f, visibilityThreshold = 0.001f
)

@Composable
internal fun Modifier.volumeEntrance(
    visible: Boolean = true,
    expanded: Boolean = false,
    left: Boolean = false,
    bottomSheet: Boolean = false,
    item: Int = -1,
): Modifier {
    if (!rememberVolumeMotion(visible)) return this
    val clock = remember(expanded) { Animatable(0f) }
    LaunchedEffect(clock) {
        clock.animateTo(1f, tween(1260, easing = LinearEasing))
    }
    return graphicsLayer {
        val child = item >= 0
        val t = if (child) {
            ((clock.value * 1260f - 100f - 120f * item.coerceAtMost(4)) / 660f).coerceIn(0f, 1f)
        } else clock.value
        val decay = if (child) 5f else if (expanded) 4.3f else 4.8f
        val frequency = if (child) 10f else 11.5f
        val remaining = if (t >= 1f) 0f else exp(-decay * t) *
            (cos(frequency * t) + decay / frequency * sin(frequency * t))
        val fade = (t / if (child) 0.45f else 0.35f).coerceIn(0f, 1f)
        alpha = fade * fade * (3f - 2f * fade)
        if (child) {
            scaleX = 1f - 0.18f * remaining
            scaleY = scaleX
            translationY = 10.dp.toPx() * remaining
        } else if (bottomSheet) {
            translationY = 84.dp.toPx() * remaining
        } else {
            transformOrigin = TransformOrigin(if (left) 0.08f else 0.92f, 0.43f)
            translationX = (if (left) -1f else 1f) * 40.dp.toPx() * remaining
            scaleX = 1f - (if (expanded) 0.48f else 0.32f) * remaining
            scaleY = 1f - (if (expanded) 0.10f else 0.21f) * remaining
        }
    }
}
