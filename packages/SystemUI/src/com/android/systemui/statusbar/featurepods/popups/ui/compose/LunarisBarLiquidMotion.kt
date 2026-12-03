/* Copyright (C) 2026 Lunaris AOSP
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.statusbar.featurepods.popups.ui.compose

import android.animation.ValueAnimator
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.android.systemui.common.ui.compose.Icon
import com.android.systemui.statusbar.featurepods.popups.ui.model.PopupChipId
import com.android.systemui.statusbar.featurepods.popups.ui.model.PopupChipModel
import com.android.systemui.statusbar.featurepods.popups.ui.model.PopupContentModel
import com.android.systemui.statusbar.featurepods.popups.ui.model.SystemEventKind
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

internal data class LiquidChipPalette(
    val fill: Color,
    val outline: Color,
    val outlineWidth: Float,
    val glow: Color,
    val glowStrength: Float,
    val content: Color,
    val effects: BarEffects,
)

internal data class LiquidIconAnchor(
    val id: PopupChipId,
    val center: Offset,
    val diameter: Float,
)

private fun liquidSmooth(value: Float): Float {
    val t = value.coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

internal class LiquidExchange(
    val from: Pair<PopupChipId, PopupChipId?>,
    val to: Pair<PopupChipId, PopupChipId?>,
    val mainPalette: LiquidChipPalette?,
    val companionPalette: LiquidChipPalette?,
    val mainIcon: LiquidIconAnchor?,
    val companionIcon: LiquidIconAnchor?,
) {
    val hasIcons: Boolean
        get() = mainIcon?.id == from.first && companionIcon?.id == from.second &&
            mainPalette != null && companionPalette != null &&
            // Do not replace live progress or artwork-driven outlines with a
            // simplified static contour.
            mainPalette.effects.outlineStyle != 6 && companionPalette.effects.outlineStyle != 6
    val progress = Animatable(0f)
}

internal class LunarisBarLiquidMotion(
    main: PopupChipId,
    companion: PopupChipId?,
    val mainOnLeft: Boolean,
) {
    var displayed by mutableStateOf(main to companion)
    var exchange by mutableStateOf<LiquidExchange?>(null)
    val connection = Animatable(0f, visibilityThreshold = 0.002f)
    // Independent signed displacement, but shared by both real slots. These
    // run only for the active exchange, never on a repeating animation.
    val landing = Animatable(0f, visibilityThreshold = 0.002f)
    val lift = Animatable(0f, visibilityThreshold = 0.002f)
    val compression = Animatable(0f, visibilityThreshold = 0.002f)
    val anticipation = Animatable(0f, visibilityThreshold = 0.002f)
    val detailVisibility = Animatable(1f, visibilityThreshold = 0.002f)
    var dragPull by mutableFloatStateOf(0f)
    var dragDepth: State<Float>? = null
    var mainPress: State<Float>? = null
    var companionPress: State<Float>? = null
    val merge: Float get() = connection.value.coerceIn(0f, 1f)

    // Positive depth recedes into the screen; negative depth is the small
    // forward overshoot. Press and drag share one response, never multiply.
    fun depth(main: Boolean): Float {
        val press = (if (main) mainPress else companionPress)?.value ?: 0f
        val drag = dragDepth?.value ?: 0f
        val anticipationDepth = anticipation.value
        val inward = maxOf(press, drag, anticipationDepth)
        val input = if (inward > 0f) inward else minOf(press, drag, anticipationDepth)
        return (input + landing.value).coerceIn(-0.65f, 1f)
    }

    fun verticalScale(main: Boolean): Float =
        (1f - 0.13f * depth(main) - 0.025f * merge -
            0.15f * compression.value.coerceIn(-0.28f, 1f)).coerceIn(0.80f, 1.08f)

    // The entire pair lifts together. Limit displacement to the status-bar
    // scale, rather than the enlarged illustration's pixel displacement.
    fun verticalOffset(height: Float, limit: Float): Float =
        lift.value.coerceIn(-1f, 0.24f) * minOf(height * 0.12f, limit)

    // The Ripple reference expands the two lobes outward while the inner
    // edges approach. The outer extension is bounded by the real slot gap;
    // both the native layer and the overlay use exactly these dimensions.
    private fun outerExtension(width: Float, gap: Float, main: Boolean): Float {
        val forward = (-depth(main)).coerceAtLeast(0f)
        val squash = compression.value.coerceAtLeast(0f)
        return minOf(width * (0.026f * merge + 0.034f * forward + 0.035f * squash),
            gap * 0.18f)
    }

    fun widthDelta(width: Float, gap: Float, main: Boolean, paired: Boolean): Float {
        val limit = if (paired) gap * 0.45f else 0f
        val stretch = if (paired) minOf(limit, width * 0.12f) * merge else 0f
        val squash = width * 0.095f * compression.value.coerceIn(-0.28f, 1f)
        val inner = (stretch + squash - width * 0.105f * depth(main))
            .coerceIn(-width * 0.17f, limit)
        return inner + if (paired) outerExtension(width, gap, main) else 0f
    }

    fun centerShift(width: Float, gap: Float, main: Boolean, paired: Boolean): Float {
        if (!paired) return 0f
        val outer = outerExtension(width, gap, main)
        val inner = widthDelta(width, gap, main, true) - outer
        val sign = if (mainOnLeft == main) 1f else -1f
        return (maxOf(inner, 0f) - outer) * 0.5f * sign
    }

    var mainPalette by mutableStateOf<LiquidChipPalette?>(null)
    var companionPalette by mutableStateOf<LiquidChipPalette?>(null)
    var mainBounds by mutableStateOf<Rect?>(null)
    var companionBounds by mutableStateOf<Rect?>(null)
    var gapOrigin by mutableStateOf<Offset?>(null)
    var mainAnchor by mutableStateOf<LiquidIconAnchor?>(null)
    var companionAnchor by mutableStateOf<LiquidIconAnchor?>(null)

    // Use the original surfaces until the unified renderer has both measured slots
    // and the actual palette. A missing companion must never blank the main chip.
    val overlayAlpha: Float
        get() {
            if (exchange?.hasIcons != true || displayed.second == null ||
                mainBounds?.isEmpty != false || companionBounds?.isEmpty != false || gapOrigin == null ||
                mainPalette == null || companionPalette == null
            ) return 0f
            return liquidSmooth((merge - 0.008f) / 0.18f)
        }
}

internal val LocalLunarisBarLiquidMotion = compositionLocalOf<LunarisBarLiquidMotion?> { null }
internal val LocalLunarisBarLiquidCompanion = compositionLocalOf { false }
internal val LocalLunarisBarUnlockRestore = compositionLocalOf { false }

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
    val bounce = when (settings.bounce) {
        0 -> 0f
        2 -> 1f
        else -> 0.88f
    }
    val animate = enabled && !settings.isReducedMotion && ValueAnimator.areAnimatorsEnabled()
    val motion = remember(mainOnLeft) { LunarisBarLiquidMotion(main, companion, mainOnLeft) }
    val dragDepth = animateFloatAsState(
        targetValue = if (animate) motion.dragPull * bounce else 0f,
        animationSpec = spring(dampingRatio = if (motion.dragPull > 0f) 0.88f else 0.70f,
            stiffness = (if (motion.dragPull > 0f) 650f else 470f) * speed * speed,
            visibilityThreshold = 0.003f),
        label = "lunaris_liquid_drag_retreat",
    )
    SideEffect { motion.dragDepth = dragDepth }
    val target = main to companion
    LaunchedEffect(target, animate, speed, bounce, activeIds) {
        fun valid(pair: Pair<PopupChipId, PopupChipId?>): Boolean =
            pair.first in activeIds && (pair.second == null || pair.second in activeIds)
        val pending = motion.exchange
        if (!animate || !valid(motion.displayed) ||
            (pending != null && (!valid(pending.from) || !valid(pending.to))) ||
            (motion.displayed.second == null) != (target.second == null)
        ) {
            motion.displayed = target
            motion.exchange = null
            motion.connection.snapTo(0f)
            motion.landing.snapTo(0f)
            motion.lift.snapTo(0f)
            motion.compression.snapTo(0f)
            motion.anticipation.snapTo(0f)
            motion.detailVisibility.snapTo(1f)
            motion.dragPull = 0f
            return@LaunchedEffect
        }

        fun duration(ms: Float): Int = (ms / speed).roundToInt().coerceAtLeast(1)
        val rippleEase = CubicBezierEasing(0.42f, 0f, 0.58f, 1f)

        suspend fun anticipate() = coroutineScope {
            launch {
                motion.detailVisibility.animateTo(0f,
                    tween(duration(140f), easing = rippleEase))
            }
            launch {
                motion.compression.animateTo(0f,
                    tween(duration(145f), easing = rippleEase))
            }
            launch {
                motion.lift.animateTo(0f, tween(duration(155f), easing = rippleEase))
            }
            if (motion.merge < 0.08f) {
                val captured = maxOf(motion.anticipation.value,
                    motion.dragDepth?.value ?: 0f,
                    motion.mainPress?.value ?: 0f,
                    motion.companionPress?.value ?: 0f).coerceIn(0f, bounce)
                motion.anticipation.snapTo(captured)
                motion.anticipation.animateTo(bounce,
                    tween(duration(205f * (1f - captured).coerceAtLeast(0.12f)),
                        easing = rippleEase))
            }
        }

        suspend fun approach() = coroutineScope {
            // One overlapping recoil/connection pulse, not isolated bounces.
            launch {
                motion.anticipation.animateTo(0f,
                    tween(duration(315f), easing = rippleEase))
            }
            launch {
                motion.landing.animateTo(-0.65f * bounce,
                    tween(duration(315f), easing = rippleEase))
            }
            launch {
                motion.lift.animateTo(-bounce,
                    tween(duration(315f), easing = rippleEase))
            }
            val remaining = (1f - motion.connection.value).coerceIn(0f, 1f)
            if (remaining > 0.002f) {
                motion.connection.animateTo(1f,
                    tween(duration(315f * remaining), easing = rippleEase))
            } else motion.connection.snapTo(1f)
        }

        suspend fun separate() {
            motion.connection.animateTo(0f,
                tween(duration(350f * motion.merge.coerceAtLeast(0.15f)),
                    easing = rippleEase))
        }

        suspend fun releaseBody() = coroutineScope {
            // Retain the forward stretch across the fusion and let it recede
            // continuously as the neck pinches away. No second artificial hop.
            launch {
                motion.landing.animateTo(0f,
                    tween(duration(350f), easing = rippleEase))
            }
            launch {
                motion.lift.animateTo(0f,
                    tween(duration(350f), easing = rippleEase))
            }
            separate()
        }

        suspend fun landing() {
            if (bounce == 0f) {
                motion.compression.animateTo(0f, tween(duration(100f), easing = rippleEase))
                return
            }
            // The requested final squish starts only after the connection is
            // gone. Strong compression, opposing stretch, then quiet rest.
            motion.compression.animateTo(bounce,
                tween(duration(175f), easing = rippleEase))
            motion.compression.animateTo(-0.23f * bounce,
                tween(duration(205f), easing = rippleEase))
            motion.compression.animateTo(0f,
                spring(dampingRatio = 0.88f, stiffness = 420f * speed * speed,
                    visibilityThreshold = 0.008f))
        }

        suspend fun revealDetails() {
            motion.detailVisibility.animateTo(1f,
                tween(duration(180f), easing = rippleEase))
        }

        suspend fun transfer(exchange: LiquidExchange, end: Float) {
            val distance = abs(end - exchange.progress.value)
            exchange.progress.animateTo(end,
                tween(duration(340f * distance), easing = FastOutSlowInEasing))
        }

        suspend fun complete(exchange: LiquidExchange) {
            anticipate()
            coroutineScope {
                launch { approach() }
                // Start crossing only after the thin neck has expanded.
                // Overlap the final part of its growth with icon movement.
                if (motion.merge < 0.75f) delay(duration(235f).toLong())
                transfer(exchange, 1f)
            }
            motion.displayed = exchange.to
        }

        if (pending != null && motion.displayed != pending.to) {
            if (target == pending.from || (target != pending.to && pending.progress.value < 0.5f)) {
                // Retrace the visible exchange when the finger reverses. A new request
                // cancels both children at their current positions.
                coroutineScope {
                    transfer(pending, 0f)
                    releaseBody()
                }
                motion.exchange = null
            } else {
                complete(pending)
                if (target != pending.to) withFrameNanos { }
            }
        }
        if (motion.displayed != target) {
            if (target.second != null && motion.displayed.second != null) {
                val next = LiquidExchange(motion.displayed, target,
                    motion.mainPalette, motion.companionPalette,
                    motion.mainAnchor, motion.companionAnchor)
                motion.exchange = next
                complete(next)
            } else {
                anticipate()
                approach()
                motion.displayed = target
            }
        }
        if (motion.connection.value != 0f) {
            releaseBody()
            motion.exchange = null
            coroutineScope {
                launch { revealDetails() }
                landing()
            }
        } else {
            motion.exchange = null
            coroutineScope {
                launch { motion.landing.animateTo(0f, tween(duration(145f), easing = FastOutSlowInEasing)) }
                launch { motion.lift.animateTo(0f, tween(duration(145f), easing = FastOutSlowInEasing)) }
                launch { motion.compression.animateTo(0f, tween(duration(145f), easing = FastOutSlowInEasing)) }
                launch { motion.anticipation.animateTo(0f, tween(duration(145f), easing = FastOutSlowInEasing)) }
                revealDetails()
            }
        }
    }
    return if (animate) motion else null
}

/** The same bounded deformation as the live slot, expressed in window coordinates. */
private fun liquidRect(bounds: Rect, motion: LunarisBarLiquidMotion, main: Boolean, gap: Float, liftLimit: Float): Rect {
    val delta = motion.widthDelta(bounds.width, gap, main, paired = true)
    val shift = motion.centerShift(bounds.width, gap, main, paired = true)
    val halfWidth = (bounds.width + delta) * 0.5f
    val halfHeight = bounds.height * motion.verticalScale(main) * 0.5f
    val centerY = bounds.center.y + motion.verticalOffset(bounds.height, liftLimit)
    return Rect(
        bounds.center.x + shift - halfWidth,
        centerY - halfHeight,
        bounds.center.x + shift + halfWidth,
        centerY + halfHeight,
    )
}

private fun blendPalette(a: LiquidChipPalette, b: LiquidChipPalette, t: Float): LiquidChipPalette =
    LiquidChipPalette(
        lerp(a.fill, b.fill, t), lerp(a.outline, b.outline, t),
        a.outlineWidth + (b.outlineWidth - a.outlineWidth) * t,
        lerp(a.glow, b.glow, t), a.glowStrength + (b.glowStrength - a.glowStrength) * t,
        lerp(a.content, b.content, t),
        a.effects.copy(
            backgroundStart = lerp(a.effects.backgroundStart, b.effects.backgroundStart, t),
            backgroundEnd = lerp(a.effects.backgroundEnd, b.effects.backgroundEnd, t),
            backgroundMiddle = if (a.effects.backgroundMiddle != null && b.effects.backgroundMiddle != null)
                lerp(a.effects.backgroundMiddle, b.effects.backgroundMiddle, t)
                else a.effects.backgroundMiddle ?: b.effects.backgroundMiddle,
            gradientStrength = a.effects.gradientStrength +
                (b.effects.gradientStrength - a.effects.gradientStrength) * t,
            innerGlowColor = lerp(a.effects.innerGlowColor, b.effects.innerGlowColor, t),
            innerGlowStrength = a.effects.innerGlowStrength +
                (b.effects.innerGlowStrength - a.effects.innerGlowStrength) * t,
        ),
    )

/**
 * Direct analytic capsule contour. The facing ellipse arcs end at the
 * bridge tangencies, with no Path.combine/boolean clipping per frame.
 */
private fun unifiedLiquidPath(path: Path, left: Rect, right: Rect, phase: Float) {
    path.reset()
    val lx = minOf(left.height, left.width) / 2f
    val rx = minOf(right.height, right.width) / 2f
    val ly = left.height / 2f
    val ry = right.height / 2f
    if (phase <= 0.008f || lx <= 0f || rx <= 0f || right.left < left.right) {
        path.addRoundRect(RoundRect(left, CornerRadius(lx)))
        path.addRoundRect(RoundRect(right, CornerRadius(rx)))
        return
    }
    // Start at a hairline, widen naturally, and retrace the exact
    // same curve in reverse. No minimum thick connector at release.
    val t = liquidSmooth((phase - 0.008f) / 0.992f)
    // The reference has a distinct hourglass waist, not a nearly
    // full-height rectangular bridge. The same curve runs backward.
    val theta = 0.15f + 57f * t
    val radians = theta * PI.toFloat() / 180f
    val cs = cos(radians)
    val sn = sin(radians)
    val lc = left.right - lx
    val rc = right.left + rx
    val l = lc + lx * cs
    val r = rc - rx * cs
    val mid = (l + r) / 2f
    val cy = (left.center.y + right.center.y) / 2f
    val waist = minOf(ly, ry) * sn * (0.06f + 0.39f * t)
    val lt = left.center.y - ly * sn
    val rt = right.center.y - ry * sn
    val lb = left.center.y + ly * sn
    val rb = right.center.y + ry * sn
    val arm = (r - l) * 0.23f
    val leftArm = minOf(arm, lx * 0.40f) * t
    val rightArm = minOf(arm, rx * 0.40f) * t
    val leftTangentX = sn * leftArm
    val leftTangentY = cs * leftArm * ly / lx
    val rightTangentX = sn * rightArm
    val rightTangentY = cs * rightArm * ry / rx
    fun oval(cx: Float, rect: Rect, radius: Float) =
        Rect(cx - radius, rect.top, cx + radius, rect.bottom)
    path.moveTo(left.left + lx, left.top)
    path.lineTo(lc, left.top)
    path.arcTo(oval(lc, left, lx), -90f, 90f - theta, false)
    path.cubicTo(l + leftTangentX, lt + leftTangentY, mid - arm, cy - waist, mid, cy - waist)
    path.cubicTo(mid + arm, cy - waist, r - rightTangentX, rt + rightTangentY, r, rt)
    path.arcTo(oval(rc, right, rx), 180f + theta, 90f - theta, false)
    path.lineTo(right.right - rx, right.top)
    path.arcTo(oval(right.right - rx, right, rx), -90f, 180f, false)
    path.lineTo(rc, right.bottom)
    path.arcTo(oval(rc, right, rx), 90f, 90f - theta, false)
    path.cubicTo(r - rightTangentX, rb - rightTangentY, mid + arm, cy + waist, mid, cy + waist)
    path.cubicTo(mid - arm, cy + waist, l + leftTangentX, lb - leftTangentY, l, lb)
    path.arcTo(oval(lc, left, lx), theta, 90f - theta, false)
    path.lineTo(left.left + lx, left.bottom)
    path.arcTo(oval(left.left + lx, left, lx), 90f, 180f, false)
    path.close()
}

/** Keep the configured metallic and gradient surface during the morph. */
private fun liquidFill(first: LiquidChipPalette, second: LiquidChipPalette,
    left: Rect, right: Rect): Brush {
    val top = minOf(left.top, right.top)
    val bottom = maxOf(left.bottom, right.bottom)
    val width = (right.right - left.left).coerceAtLeast(1f)
    val height = (bottom - top).coerceAtLeast(1f)
    val center = Offset((left.left + right.right) / 2f, (top + bottom) / 2f)
    val fx = first.effects
    val sx = second.effects
    val angle = fx.backgroundAngle * PI.toFloat() / 180f
    val ux = cos(angle)
    val uy = sin(angle)
    val span = (abs(ux) * width + abs(uy) * height) / 2f
    val delta = Offset(ux * span, uy * span)
    fun tone(c: Color, palette: LiquidChipPalette): Color =
        lerp(palette.fill.copy(alpha = 1f), c, palette.effects.gradientStrength)
            .copy(alpha = palette.fill.alpha)
    val opacity = (first.fill.alpha + second.fill.alpha) / 2f
    fun metal(color: Long) = Color(color).copy(alpha = opacity)
    return when (fx.backgroundStyle) {
        6 -> Brush.linearGradient(
            0f to metal(0xFF26262A), 0.25f to metal(0xFF141417),
            0.50f to metal(0xFF09090B), 0.80f to metal(0xFF19191D),
            1f to metal(0xFF303035), start = center - delta, end = center + delta)
        4 -> {
            val colors = listOf(
                tone(fx.backgroundStart, first),
                lerp(tone(fx.backgroundMiddle ?: first.fill, first),
                    tone(sx.backgroundMiddle ?: second.fill, second), 0.5f),
                tone(sx.backgroundEnd, second))
            if (fx.backgroundGradientType == 1) Brush.radialGradient(colors,
                center = center, radius = maxOf(width, height) * 0.65f)
            else if (fx.backgroundGradientType == 2) Brush.sweepGradient(colors + colors.first(), center)
            else Brush.linearGradient(colors, center - delta, center + delta)
        }
        3 -> Brush.verticalGradient(listOf(metal(0xFF171719), metal(0xFF08080A),
            metal(0xFF111113)), top, bottom)
        else -> Brush.horizontalGradient(listOf(first.fill, second.fill),
            left.center.x, right.center.x)
    }
}

private fun iconCenter(motion: LunarisBarLiquidMotion, main: Boolean, bounds: Rect, inset: Float): Offset {
    val anchor = if (main) motion.mainAnchor else motion.companionAnchor
    val id = if (main) motion.displayed.first else motion.displayed.second
    return if (anchor != null && anchor.id == id) {
        Offset(anchor.center.x.coerceIn(bounds.left, bounds.right), bounds.center.y)
    } else if (!main) bounds.center
    else Offset((bounds.left + inset).coerceAtMost(bounds.center.x), bounds.center.y)
}

@Composable
private fun LiquidTravelIcon(chip: PopupChipModel.Shown, iconSize: Dp, tint: Color) {
    // Reuse the resolved slot palette. Do not run the full activity theme
    // (including artwork extraction) again for transient traveling icons.
    val utility = (chip.popupContent as? PopupContentModel.Utility)?.card
    val media = (chip.popupContent as? PopupContentModel.Media)?.model
    val event = chip.popupContent as? PopupContentModel.SystemEvent
    val glyph = media?.artworkIcon ?: chip.icons.firstOrNull()?.icon
    Box(Modifier.size(iconSize).clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
        if (utility != null) {
            androidx.compose.material3.Icon(lunarisBarUtilityGlyph(utility.type), null,
                Modifier.size(iconSize), tint = tint)
        } else if (glyph != null) {
            Icon(glyph, Modifier.size(iconSize), tint = when {
                chip.popupContent is PopupContentModel.ScreenRecord -> IslandAccents.Recording
                event?.kind == SystemEventKind.Charging -> IslandAccents.Battery
                media != null || chip.icons.firstOrNull()?.tint == false -> Color.Unspecified
                else -> tint
            })
        }
    }
}

@Composable
internal fun LunarisBarLiquidGap(gap: Dp, diameter: Dp, chips: List<PopupChipModel.Shown>) {
    val motion = LocalLunarisBarLiquidMotion.current
    val exchange = motion?.exchange
    val iconSize = diameter * 0.64f
    // Keep four possible endpoint icons only for a real exchange. Unchanged
    // identities reuse one moving icon, rather than crossfading duplicates.
    val fromMain = chips.firstOrNull { it.chipId == exchange?.from?.first }
    val fromSide = chips.firstOrNull { it.chipId == exchange?.from?.second }
    val toMain = chips.firstOrNull { it.chipId == exchange?.to?.first }
    val toSide = chips.firstOrNull { it.chipId == exchange?.to?.second }
    val mainStays = exchange != null && exchange.from.first == exchange.to.first
    val incomingStartsAtMain = mainStays
    val outgoingEndsAtMain = mainStays
    val outgoingTarget = if (mainStays) toMain else toSide
    val incomingTarget = if (mainStays) toSide else toMain
    val sameOutgoing = fromMain?.chipId == outgoingTarget?.chipId
    val sameIncoming = fromSide?.chipId == incomingTarget?.chipId
    val defaultTint = LocalLunarisBarColors.current.miniContent
    val mainTint = exchange?.mainPalette?.content ?: defaultTint
    val sideTint = exchange?.companionPalette?.content ?: defaultTint
    fun tintFor(chip: PopupChipModel.Shown?): Color =
        when (chip?.chipId) {
            fromMain?.chipId -> mainTint
            fromSide?.chipId -> sideTint
            else -> defaultTint
        }

    Layout(
        modifier = Modifier.size(width = gap, height = diameter)
            .zIndex(2f)
            .onGloballyPositioned { if (motion != null) motion.gapOrigin = it.positionInWindow() }
            .drawWithCache {
                val gapPx = gap.toPx()
                val liftLimit = 3.dp.toPx()
                val contour = Path()
                val glowWide = 5.dp.toPx()
                val glowNarrow = 2.5.dp.toPx()
                onDrawBehind {
                    val alpha = motion?.overlayAlpha ?: 0f
                    val mainBounds = motion?.mainBounds
                    val sideBounds = motion?.companionBounds
                    val origin = motion?.gapOrigin
                    val active = motion?.exchange
                    val mainPalette = motion?.mainPalette
                    val sidePalette = motion?.companionPalette
                    if (alpha <= 0f || motion == null || mainBounds == null ||
                        sideBounds == null || origin == null || active == null ||
                        mainPalette == null || sidePalette == null) return@onDrawBehind
                    val mainRect = liquidRect(mainBounds, motion, true, gapPx, liftLimit).translate(-origin)
                    val sideRect = liquidRect(sideBounds, motion, false, gapPx, liftLimit).translate(-origin)
                    val left = if (motion.mainOnLeft) mainRect else sideRect
                    val right = if (motion.mainOnLeft) sideRect else mainRect
                    if (left.isEmpty || right.isEmpty || right.center.x <= left.center.x)
                        return@onDrawBehind
                    val oldMain = active.mainPalette ?: mainPalette
                    val oldSide = active.companionPalette ?: sidePalette
                    val targetMain = if (active.to.first == active.from.second) oldSide
                        else if (active.to.first == active.from.first) oldMain else mainPalette
                    val targetSide = if (active.to.second == active.from.first) oldMain
                        else if (active.to.second == active.from.second) oldSide else sidePalette
                    val t = active.progress.value
                    val a = blendPalette(oldMain, targetMain, t)
                    val b = blendPalette(oldSide, targetSide, t)
                    val first = if (motion.mainOnLeft) a else b
                    val second = if (motion.mainOnLeft) b else a
                    unifiedLiquidPath(contour, left, right, motion.merge)
                    val fill = liquidFill(first, second, left, right)
                    val outlineColors = if (first.effects.outlineStyle == 4) listOf(
                        first.outline, Color(0xFFE0E0E0), Color(0xFF535359),
                        Color(0xFFB5B5BC), second.outline)
                        else listOf(first.outline, second.outline)
                    val outline = Brush.horizontalGradient(outlineColors, left.center.x, right.center.x)
                    val glow = maxOf(first.glowStrength, second.glowStrength) *
                        liquidSmooth(motion.merge / 0.35f)
                    if (glow > 0f) {
                        val halo = Brush.horizontalGradient(listOf(first.glow, second.glow),
                            left.center.x, right.center.x)
                        drawPath(contour, halo, alpha = alpha * glow * 0.12f, style = Stroke(glowWide))
                        drawPath(contour, halo, alpha = alpha * glow * 0.20f, style = Stroke(glowNarrow))
                    }
                    drawPath(contour, fill, alpha = alpha)
                    if (first.effects.backgroundStyle == 3) {
                        val strength = first.effects.gradientStrength
                        val radius = maxOf(left.width, right.width, left.height).coerceAtLeast(1f)
                        val artwork = Brush.radialGradient(
                            listOf(first.effects.backgroundStart.copy(alpha = strength * 0.48f),
                                first.effects.backgroundStart.copy(alpha = 0f)),
                            center = left.center, radius = radius)
                        val artworkEnd = Brush.radialGradient(
                            listOf(second.effects.backgroundEnd.copy(alpha = strength * 0.42f),
                                second.effects.backgroundEnd.copy(alpha = 0f)),
                            center = right.center, radius = radius)
                        drawPath(contour, artwork, alpha = alpha)
                        drawPath(contour, artworkEnd, alpha = alpha)
                    }
                    if (first.effects.innerGlow || second.effects.innerGlow) {
                        val inner = Brush.horizontalGradient(listOf(first.effects.innerGlowColor,
                            second.effects.innerGlowColor), left.center.x, right.center.x)
                        val strength = maxOf(first.effects.innerGlowStrength,
                            second.effects.innerGlowStrength)
                        clipPath(contour) {
                            drawPath(contour, inner, alpha = alpha * strength * 0.14f,
                                style = Stroke(glowWide))
                            drawPath(contour, inner, alpha = alpha * strength * 0.20f,
                                style = Stroke(glowNarrow))
                        }
                    }
                    val stroke = maxOf(first.outlineWidth, second.outlineWidth).dp.toPx()
                    if (stroke > 0f) {
                        // A centered stroke must not double the hairline
                        // thickness or leave a floating line after pinching.
                        clipPath(contour) {
                            drawPath(contour, outline, alpha = alpha, style = Stroke(stroke * 2f))
                        }
                    }
                }
            },
        content = {
            if (exchange?.hasIcons == true) {
                Box { fromMain?.let { LiquidTravelIcon(it, iconSize, mainTint) } }
                Box { if (!sameOutgoing) outgoingTarget?.let { LiquidTravelIcon(it, iconSize, tintFor(it)) } }
                Box { fromSide?.let { LiquidTravelIcon(it, iconSize, sideTint) } }
                Box { if (!sameIncoming) incomingTarget?.let { LiquidTravelIcon(it, iconSize, tintFor(it)) } }
            }
        },
    ) { measurables, constraints ->
        val children = measurables.map { it.measure(Constraints()) }
        val inset = 16.dp.toPx()
        val maxArc = 5.dp.toPx()
        val gapPx = gap.toPx()
        val liftLimit = 3.dp.toPx()
        layout(constraints.maxWidth, constraints.maxHeight) {
            val mainBounds = motion?.mainBounds
            val sideBounds = motion?.companionBounds
            val origin = motion?.gapOrigin
            if (motion == null || exchange == null || children.size != 4 ||
                mainBounds == null || sideBounds == null || origin == null) return@layout
            val m = liquidRect(mainBounds, motion, true, gapPx, liftLimit)
            val s = liquidRect(sideBounds, motion, false, gapPx, liftLimit)
            val mainPoint = iconCenter(motion, true, m, inset) - origin
            val sidePoint = iconCenter(motion, false, s, inset) - origin
            val t = exchange.progress.value.coerceIn(0f, 1f)
            val arch = sin(PI * t).toFloat()
            val arc = minOf(maxArc, minOf(m.height, s.height) * 0.24f) * arch
            val direction = if (motion.mainOnLeft) 1f else -1f
            fun point(start: Offset, end: Offset, lane: Float): Offset =
                Offset(start.x + (end.x - start.x) * t,
                    start.y + (end.y - start.y) * t + lane * arc)
            val outgoing = point(mainPoint, if (outgoingEndsAtMain) mainPoint else sidePoint,
                if (mainStays) 0f else direction)
            val incoming = point(sidePoint, if (incomingStartsAtMain) sidePoint else mainPoint,
                if (mainStays) 0f else -direction)
            val scale = 1f - 0.15f * arch
            val mainSize = exchange.mainIcon?.diameter ?: iconSize.toPx()
            val sideSize = exchange.companionIcon?.diameter ?: iconSize.toPx()
            val outSize = if (mainStays) mainSize else mainSize + (sideSize - mainSize) * t
            val inSize = if (mainStays) sideSize else sideSize + (mainSize - sideSize) * t
            val outScale = scale * outSize / iconSize.toPx().coerceAtLeast(1f)
            val inScale = scale * inSize / iconSize.toPx().coerceAtLeast(1f)
            val fade = liquidSmooth((t - 0.22f) / 0.56f)
            val alpha = motion.overlayAlpha
            fun place(index: Int, center: Offset, opacity: Float, iconScale: Float) {
                val child = children[index]
                val x = center.x - child.width / 2f
                val y = center.y - child.height / 2f
                child.placeWithLayer(x.roundToInt(), y.roundToInt()) {
                    translationX = x - x.roundToInt()
                    translationY = y - y.roundToInt()
                    this.alpha = (alpha * opacity).coerceIn(0f, 1f)
                    scaleX = iconScale
                    scaleY = iconScale
                    compositingStrategy = CompositingStrategy.ModulateAlpha
                    clip = false
                }
            }
            place(0, outgoing, if (sameOutgoing) 1f else 1f - fade, outScale)
            place(1, outgoing, if (sameOutgoing) 0f else fade, outScale)
            place(2, incoming, if (sameIncoming) 1f else 1f - fade, inScale)
            place(3, incoming, if (sameIncoming) 0f else fade, inScale)

        }
    }
}

