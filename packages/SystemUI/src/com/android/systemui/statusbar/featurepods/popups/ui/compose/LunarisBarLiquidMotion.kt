/* Copyright (C) 2026 Lunaris AOSP
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.statusbar.featurepods.popups.ui.compose

import android.animation.ValueAnimator
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.android.systemui.statusbar.featurepods.popups.ui.model.PopupChipId
import kotlin.math.roundToInt

internal data class LiquidChipPalette(
    val fill: Color,
    val outline: Color,
    val outlineWidth: Float,
    val glow: Color,
    val glowStrength: Float,
)

internal class LunarisBarLiquidMotion(
    main: PopupChipId,
    companion: PopupChipId?,
    val mainOnLeft: Boolean,
) {
    // Both identities are committed together at the narrowest part of the handoff.
    var displayed by mutableStateOf(main to companion)
    // Positive values form the bridge. The small negative spring overshoot is
    // reserved for the elastic recoil; the membrane itself never inverts.
    val connection = Animatable(0f, visibilityThreshold = 0.002f)
    val merge: Float
        get() = connection.value.coerceIn(0f, 1f)
    val recoil: Float
        get() = (-connection.value).coerceIn(0f, 0.12f)

    // Keep the vertical deformation common to both chips and the membrane.
    // Limit the negative phase even with the strongest user bounce setting.
    val verticalScale: Float
        get() = 1f - 0.075f * merge + 0.28f * recoil
    var mainPalette by mutableStateOf<LiquidChipPalette?>(null)
    var companionPalette by mutableStateOf<LiquidChipPalette?>(null)
}

internal val LocalLunarisBarLiquidMotion = compositionLocalOf<LunarisBarLiquidMotion?> { null }
internal val LocalLunarisBarLiquidCompanion = compositionLocalOf { false }

@Composable
internal fun rememberLunarisBarLiquidMotion(
    main: PopupChipId,
    companion: PopupChipId?,
    activeIds: List<PopupChipId>,
    mainOnLeft: Boolean,
    enabled: Boolean,
): LunarisBarLiquidMotion? {
    val settings = LocalLunarisBarState.current.settings
    val speed = settings.animationSpeed.coerceIn(0.1f, 4f)
    val damping = when (settings.bounce) {
        0 -> 1f
        2 -> 0.62f
        else -> 0.70f
    }
    val animate = enabled && !settings.isReducedMotion && ValueAnimator.areAnimatorsEnabled()
    val motion = remember(mainOnLeft) { LunarisBarLiquidMotion(main, companion, mainOnLeft) }
    val target = main to companion
    val currentIds by rememberUpdatedState(activeIds)
    LaunchedEffect(target, animate, speed, damping, activeIds) {
        val old = motion.displayed
        if (!animate || old.first !in currentIds ||
            (old.second != null && old.second !in currentIds) ||
            (old.second == null) != (target.second == null)
        ) {
            motion.displayed = target
            motion.connection.snapTo(0f)
            return@LaunchedEffect
        }
        if (old != target) {
            // Retarget from the current geometry instead of restarting from zero.
            val remaining = (1f - motion.connection.value).coerceIn(0f, 1.12f)
            if (remaining > 0.002f) {
                motion.connection.animateTo(
                    1f,
                    tween(
                        (145f * remaining / speed).roundToInt().coerceAtLeast(1),
                        easing = FastOutSlowInEasing,
                    ),
                )
            } else {
                motion.connection.snapTo(1f)
            }
            motion.displayed = target
        }
        if (motion.connection.value != 0f) {
            // A real damped spring carries the entire transition through
            // release, recoil and rest. No delayed keyframes or separate jobs
            // can fight with a new swipe.
            motion.connection.animateTo(
                0f,
                spring(
                    dampingRatio = damping,
                    stiffness = 740f * speed * speed,
                    visibilityThreshold = 0.002f,
                ),
            )
        }
    }
    // Popup/shade and reduced-motion paths must not wait for a pending swap.
    return if (animate) motion else null
}

/**
 * A small vector membrane joins the facing capsule edges. The two actual chips
 * stay in their respective slots, so neither can slide into the clock or signal.
 * The bridge has no blur, bitmap, animation loop or separate coroutine.
 */
@Composable
internal fun LunarisBarLiquidGap(gap: Dp, diameter: Dp) {
    val motion = LocalLunarisBarLiquidMotion.current
    Spacer(
        Modifier.size(width = gap, height = diameter)
            .zIndex(2f)
            .drawWithCache {
                val first = if (motion?.mainOnLeft == true) motion.mainPalette
                    else motion?.companionPalette
                val second = if (motion?.mainOnLeft == true) motion.companionPalette
                    else motion?.mainPalette
                val radius = size.height / 2f
                val reach = radius * 0.37f
                val left = -reach
                val right = size.width + reach
                val center = size.width / 2f
                val fill = if (first != null && second != null)
                    Brush.horizontalGradient(listOf(first.fill, second.fill), left, right)
                    else null
                val edge = if (first != null && second != null)
                    Brush.horizontalGradient(listOf(first.outline, second.outline), left, right)
                    else null
                val halo = if (first != null && second != null)
                    Brush.horizontalGradient(listOf(first.glow, second.glow), left, right)
                    else null
                val stroke = maxOf(first?.outlineWidth ?: 0f, second?.outlineWidth ?: 0f).dp.toPx()
                val glow = maxOf(first?.glowStrength ?: 0f, second?.glowStrength ?: 0f)
                val body = Path()
                val contour = Path()
                onDrawBehind {
                    val phase = motion?.merge ?: 0f
                    if (phase <= 0.001f || radius <= 0f || size.width <= 0f || fill == null)
                        return@onDrawBehind
                    // The waist grows continuously from a fine neck, while the
                    // curved shoulders blend into the rounded facing edges.
                    val join = ((phase - 0.12f) / 0.88f).coerceIn(0f, 1f)
                    if (join <= 0f) return@onDrawBehind
                    val eased = join * join * (3f - 2f * join)
                    val squishedRadius = radius * (motion?.verticalScale ?: 1f)
                    val shoulder = squishedRadius * (0.30f + 0.47f * eased)
                    val waist = squishedRadius * (0.055f + 0.52f * eased)
                    val opacity = (join * 3f).coerceIn(0f, 1f)
                    val top = radius - shoulder
                    val bottom = radius + shoulder
                    val neckTop = radius - waist
                    val neckBottom = radius + waist
                    val control = (right - left) * 0.26f
                    body.reset()
                    body.moveTo(left, top)
                    body.cubicTo(left + control, top, center - control * 0.5f, neckTop, center, neckTop)
                    body.cubicTo(center + control * 0.5f, neckTop, right - control, top, right, top)
                    body.lineTo(right, bottom)
                    body.cubicTo(right - control, bottom, center + control * 0.5f, neckBottom, center, neckBottom)
                    body.cubicTo(center - control * 0.5f, neckBottom, left + control, bottom, left, bottom)
                    body.close()
                    contour.reset()
                    contour.moveTo(left, top)
                    contour.cubicTo(left + control, top, center - control * 0.5f, neckTop, center, neckTop)
                    contour.cubicTo(center + control * 0.5f, neckTop, right - control, top, right, top)
                    contour.moveTo(left, bottom)
                    contour.cubicTo(left + control, bottom, center - control * 0.5f, neckBottom, center, neckBottom)
                    contour.cubicTo(center + control * 0.5f, neckBottom, right - control, bottom, right, bottom)
                    // Only two inexpensive contour passes, and only while joining.
                    if (halo != null && glow > 0f) {
                        drawPath(contour, halo, alpha = opacity * glow * 0.12f, style = Stroke(5.dp.toPx()))
                        drawPath(contour, halo, alpha = opacity * glow * 0.20f, style = Stroke(2.5.dp.toPx()))
                    }
                    drawPath(body, fill, alpha = opacity)
                    if (edge != null && stroke > 0f) {
                        drawPath(contour, edge, alpha = opacity, style = Stroke(stroke))
                    }
                }
            },
    )
}
