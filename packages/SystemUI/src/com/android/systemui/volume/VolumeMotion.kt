/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.volume

import android.animation.ValueAnimator
import android.content.Context
import android.os.UserHandle
import android.provider.Settings
import android.view.View
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.LayoutDirection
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

internal const val VOLUME_ENTRANCE_MS = 1260
internal val LocalCompactReveal = staticCompositionLocalOf { false }

private fun remaining(t: Float, expanded: Boolean): Float {
    if (t >= 1f) return 0f
    val decay = if (expanded) 4.3f else 4.8f
    val phase = 11.5f * t
    return exp(-decay * t) * (cos(phase) + decay / 11.5f * sin(phase))
}

private fun opacity(t: Float): Float {
    val fade = (t / 0.35f).coerceIn(0f, 1f)
    return fade * fade * (3f - 2f * fade)
}

// Keep the rebound inside the wrap-content window, even with many app sliders.
private fun panelScale(distance: Float, amount: Float, extent: Float, margin: Float): Float =
    1f - distance * if (distance >= 0f) amount else minOf(amount, margin / extent.coerceAtLeast(1f))

internal fun applyVolumeFrame(view: View, left: Boolean, distance: Float, opacity: Float) {
    val density = view.resources.displayMetrics.density
    view.alpha = opacity
    view.pivotX = if (left) 0f else view.width.toFloat()
    view.pivotY = view.height * 0.5f
    view.scaleX = panelScale(distance, 0.32f, view.width.toFloat(), 24f * density)
    view.scaleY = panelScale(distance, 0.21f, view.height.toFloat(), 48f * density)
    view.translationX = (if (left) -1f else 1f) * 10f * density * distance
}

internal fun applyStockEntrance(view: View, left: Boolean, t: Float) {
    applyVolumeFrame(view, left, remaining(t, false), opacity(t))
}

@Composable
internal fun Modifier.volumePanelEntrance(
    visible: Boolean = true,
    expanded: Boolean = false,
    left: Boolean = false,
    bottomSheet: Boolean = false,
    centered: Boolean = false,
    smoothExpansion: Boolean = false,
): Modifier {
    if (!rememberVolumeMotion()) return this
    val onLeft = left == (LocalLayoutDirection.current == LayoutDirection.Ltr)
    // The compact pill already owns the reveal mask and opacity.
    val compact = LocalCompactReveal.current
    val clock = remember(expanded) { Animatable(if (compact && !expanded) 1f else 0f) }
    LaunchedEffect(clock, visible) {
        // Freeze interrupted entrances while the host fades out.
        if (visible && clock.value < 1f) {
            val duration = ((1f - clock.value) * VOLUME_ENTRANCE_MS).toInt().coerceAtLeast(1)
            clock.animateTo(1f, tween(duration, easing = LinearEasing))
        }
    }
    return graphicsLayer {
        val t = clock.value
        val smooth = smoothExpansion && expanded
        val distance = remaining(t, expanded)
        alpha = opacity(t)
        if (bottomSheet) {
            translationY = 84.dp.toPx() * distance
        } else {
            val anchor = if (centered) 0.5f else if (onLeft) 0f else 1f
            transformOrigin = TransformOrigin(anchor, 0.5f)
            // AxionVolumeDialog reserves 12dp around the panel. Expansion stays
            // anchored to the screen edge and never slides through that edge.
            translationX = if (expanded) 0f else (if (onLeft) -1f else 1f) * 10.dp.toPx() * distance
            if (smooth) {
                // Shrink the blend range with the spring so each rebound keeps its peak.
                val range = 0.4f * exp(-4.3f * t)
                // Finish the residual motion at rest after the last rebound.
                val tail = ((1f - t) / 0.16f).coerceIn(0f, 1f)
                val settle = tail * tail * (3f - 2f * tail)
                scaleX = expansionScale(distance, range, settle, 0.48f, size.width, 24.dp.toPx())
                scaleY = expansionScale(distance, range, settle, 0.10f, size.height, 48.dp.toPx())
            } else {
                scaleX = panelScale(distance, if (expanded) 0.48f else 0.32f, size.width, 24.dp.toPx())
                scaleY = panelScale(distance, if (expanded) 0.10f else 0.21f, size.height, 48.dp.toPx())
            }
        }
    }
}

// Match the slope of the bounded rebound at zero without changing the overshoot.
private fun expansionScale(
    distance: Float, range: Float, settle: Float, amount: Float, extent: Float, margin: Float,
): Float {
    val bounded = minOf(amount, margin / extent.coerceAtLeast(1f))
    val blend = (1f - distance / range).coerceIn(0f, 1f)
    val gain = amount - (amount - bounded) * blend * blend
    return 1f - distance * gain * settle
}
