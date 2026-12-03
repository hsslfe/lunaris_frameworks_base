/* Copyright (C) 2026 Lunaris AOSP
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.statusbar.featurepods.popups.ui.compose

import android.animation.ValueAnimator
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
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
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

internal data class LiquidChipPalette(
    val fill: Color,
    val outline: Color,
    val outlineWidth: Float,
    val glow: Color,
    val glowStrength: Float,
    val content: Color,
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
        get() = mainIcon?.id == from.first && companionIcon?.id == from.second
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
    val merge: Float get() = connection.value.coerceIn(0f, 1f)
    val recoil: Float get() = (-connection.value).coerceIn(0f, 0.12f)
    val verticalScale: Float get() = 1f - 0.085f * merge + 0.32f * recoil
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
            return liquidSmooth((merge - 0.05f) / 0.38f)
        }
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
        2 -> 0.59f
        else -> 0.68f
    }
    val animate = enabled && !settings.isReducedMotion && ValueAnimator.areAnimatorsEnabled()
    val motion = remember(mainOnLeft) { LunarisBarLiquidMotion(main, companion, mainOnLeft) }
    val target = main to companion
    LaunchedEffect(target, animate, speed, damping, activeIds) {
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
            return@LaunchedEffect
        }

        suspend fun approach() {
            val remaining = (1f - motion.connection.value).coerceIn(0f, 1.12f)
            if (remaining > 0.002f) {
                motion.connection.animateTo(
                    1f,
                    tween((130f * remaining / speed).roundToInt().coerceAtLeast(1),
                        easing = FastOutSlowInEasing),
                )
            } else motion.connection.snapTo(1f)
        }

        suspend fun settle() {
            motion.connection.animateTo(
                0f,
                spring(dampingRatio = damping, stiffness = 500f * speed * speed,
                    visibilityThreshold = 0.002f),
            )
        }

        suspend fun transfer(exchange: LiquidExchange, end: Float) {
            val distance = abs(end - exchange.progress.value)
            exchange.progress.animateTo(end,
                tween((260f * distance / speed).roundToInt().coerceAtLeast(1),
                    easing = FastOutSlowInEasing))
        }

        suspend fun complete(exchange: LiquidExchange) {
            coroutineScope {
                launch { approach() }
                transfer(exchange, 1f)
            }
            motion.displayed = exchange.to
        }

        if (pending != null && motion.displayed != pending.to) {
            if (target == pending.from || (target != pending.to && pending.progress.value < 0.5f)) {
                // Retrace the visible exchange when the finger reverses. A new request
                // cancels both children at their current positions.
                coroutineScope {
                    launch { settle() }
                    transfer(pending, 0f)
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
                approach()
                motion.displayed = target
            }
        }
        if (motion.connection.value != 0f) settle()
        motion.exchange = null
    }
    return if (animate) motion else null
}

/** The same bounded deformation as the live slot, expressed in window coordinates. */
private fun liquidRect(bounds: Rect, motion: LunarisBarLiquidMotion, main: Boolean, gap: Float): Rect {
    val towardRight = motion.mainOnLeft == main
    val extension = minOf(gap * 0.45f, bounds.width * 0.10f) * motion.merge
    val shrink = bounds.width * 0.25f * motion.recoil
    val delta = extension - shrink
    val h = bounds.height * motion.verticalScale
    return Rect(
        if (towardRight) bounds.left else bounds.left - delta,
        bounds.center.y - h / 2f,
        if (towardRight) bounds.right + delta else bounds.right,
        bounds.center.y + h / 2f,
    )
}

private fun blendPalette(a: LiquidChipPalette, b: LiquidChipPalette, t: Float): LiquidChipPalette =
    LiquidChipPalette(
        lerp(a.fill, b.fill, t), lerp(a.outline, b.outline, t),
        a.outlineWidth + (b.outlineWidth - a.outlineWidth) * t,
        lerp(a.glow, b.glow, t), a.glowStrength + (b.glowStrength - a.glowStrength) * t,
        lerp(a.content, b.content, t),
    )

/**
 * One union of the two rounded lobes and a tangent-like curved neck. Stroke
 * only the resulting exterior path, never the original facing edges.
 */
private fun unifiedLiquidPath(left: Rect, right: Rect, phase: Float): Path {
    val leftR = minOf(left.height, left.width) / 2f
    val rightR = minOf(right.height, right.width) / 2f
    val a = Path().apply { addRoundRect(RoundRect(left, CornerRadius(leftR))) }
    val b = Path().apply { addRoundRect(RoundRect(right, CornerRadius(rightR))) }
    val joined = Path.combine(PathOperation.Union, a, b)
    if (phase <= 0.06f) return joined
    val t = liquidSmooth((phase - 0.06f) / 0.94f)
    val l = left.right - leftR * (0.22f + 0.49f * t)
    val r = right.left + rightR * (0.22f + 0.49f * t)
    if (r <= l) return joined
    val middle = (l + r) / 2f
    val centerY = (left.center.y + right.center.y) / 2f
    val shoulderL = leftR * (0.27f + 0.59f * t)
    val shoulderR = rightR * (0.27f + 0.59f * t)
    val waist = minOf(leftR, rightR) * (0.035f + 0.83f * t)
    val ctrl = (r - l) * 0.27f
    val lt = left.center.y - shoulderL
    val rt = right.center.y - shoulderR
    val lb = left.center.y + shoulderL
    val rb = right.center.y + shoulderR
    val nt = centerY - waist
    val nb = centerY + waist
    val neck = Path().apply {
        moveTo(l, lt)
        cubicTo(l + ctrl, lt, middle - ctrl * 0.5f, nt, middle, nt)
        cubicTo(middle + ctrl * 0.5f, nt, r - ctrl, rt, r, rt)
        lineTo(r, rb)
        cubicTo(r - ctrl, rb, middle + ctrl * 0.5f, nb, middle, nb)
        cubicTo(middle - ctrl * 0.5f, nb, l + ctrl, lb, l, lb)
        close()
    }
    return Path.combine(PathOperation.Union, joined, neck)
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
                    val mainRect = liquidRect(mainBounds, motion, true, gapPx).translate(-origin)
                    val sideRect = liquidRect(sideBounds, motion, false, gapPx).translate(-origin)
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
                    val contour = unifiedLiquidPath(left, right, motion.merge)
                    val fill = Brush.horizontalGradient(listOf(first.fill, second.fill),
                        left.center.x, right.center.x)
                    val outline = Brush.horizontalGradient(listOf(first.outline, second.outline),
                        left.center.x, right.center.x)
                    val glow = maxOf(first.glowStrength, second.glowStrength)
                    if (glow > 0f) {
                        val halo = Brush.horizontalGradient(listOf(first.glow, second.glow),
                            left.center.x, right.center.x)
                        drawPath(contour, halo, alpha = alpha * glow * 0.12f, style = Stroke(glowWide))
                        drawPath(contour, halo, alpha = alpha * glow * 0.20f, style = Stroke(glowNarrow))
                    }
                    drawPath(contour, fill, alpha = alpha)
                    val stroke = maxOf(first.outlineWidth, second.outlineWidth).dp.toPx()
                    if (stroke > 0f) drawPath(contour, outline, alpha = alpha, style = Stroke(stroke))
                }
            },
        content = {
            if (exchange?.hasIcons == true) {
                Box { fromMain?.let { LiquidTravelIcon(it, iconSize, mainTint) } }
                Box { if (!sameOutgoing) outgoingTarget?.let { LiquidTravelIcon(it, iconSize, tintFor(it)) } }
                Box { fromSide?.let { LiquidTravelIcon(it, iconSize, sideTint) } }
                Box { if (!sameIncoming) incomingTarget?.let { LiquidTravelIcon(it, iconSize, tintFor(it)) } }
                Box { LiquidTravelLabel(fromMain, mainTint) }
                Box { LiquidTravelLabel(toMain, tintFor(toMain)) }
            }
        },
    ) { measurables, constraints ->
        val children = measurables.map { it.measure(Constraints()) }
        val inset = 16.dp.toPx()
        val maxArc = 3.dp.toPx()
        val gapPx = gap.toPx()
        layout(constraints.maxWidth, constraints.maxHeight) {
            val mainBounds = motion?.mainBounds
            val sideBounds = motion?.companionBounds
            val origin = motion?.gapOrigin
            if (motion == null || exchange == null || children.size != 6 ||
                mainBounds == null || sideBounds == null || origin == null) return@layout
            val m = liquidRect(mainBounds, motion, true, gapPx)
            val s = liquidRect(sideBounds, motion, false, gapPx)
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
            val scale = 1f - 0.12f * arch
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
            // Labels yield before the icons cross and return after the landing.
            // Keep them within the main lobe instead of sliding into the clock.
            val leftEdge = mainPoint.x + inset * 0.5f
            val rightEdge = m.right - origin.x - inset * 0.3f
            val mirroredX = 2f * (m.center.x - origin.x) - mainPoint.x
            fun placeLabel(index: Int, opacity: Float) {
                val half = children[index].width / 2f
                if (rightEdge - leftEdge >= 2f * half) {
                    val x = mirroredX.coerceIn(leftEdge + half, rightEdge - half)
                    place(index, Offset(x, mainPoint.y), opacity, 1f)
                }
            }
            placeLabel(4, 1f - liquidSmooth(t / 0.35f))
            placeLabel(5, liquidSmooth((t - 0.65f) / 0.35f))
        }
    }
}

@Composable
private fun LiquidTravelLabel(chip: PopupChipModel.Shown?, tint: Color) {
    if (chip == null || chip.chipText.isNullOrBlank() ||
        chip.popupContent is PopupContentModel.Media) return
    Text(chip.chipText.orEmpty(), color = tint,
        style = MaterialTheme.typography.labelLarge, maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.widthIn(max = 100.dp).clearAndSetSemantics {})
}
