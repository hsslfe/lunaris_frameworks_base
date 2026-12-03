/* Copyright (C) 2026 Lunaris AOSP
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.statusbar.featurepods.popups.ui.compose

import android.animation.ValueAnimator
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import com.android.internal.util.lunaris.LunarisBarSettings
import com.android.systemui.statusbar.featurepods.popups.ui.model.PopupChipId
import com.android.systemui.statusbar.featurepods.popups.ui.model.PopupChipModel
import kotlin.math.roundToInt
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

internal val LunarisBarState.useOriginalMotion: Boolean
    get() =
        !alternativeAnimation &&
            settings.animationStyle == 0 &&
            !settings.isReducedMotion &&
            ValueAnimator.areAnimatorsEnabled()

internal fun lunarisBarOriginalSpring(
    settings: LunarisBarSettings,
    stiffness: Float = 430f,
    damping: Float = 0.76f,
    threshold: Float = 0.001f,
): SpringSpec<Float> =
    spring(
        dampingRatio =
            when (settings.bounce) {
                0 -> 1f
                2 -> (damping - 0.06f).coerceAtLeast(0.68f)
                else -> damping
            },
        stiffness = stiffness * settings.animationSpeed * settings.animationSpeed,
        visibilityThreshold = threshold,
    )

internal class LunarisBarOriginalSpring(initialValue: Float) {
    private val animation = Animatable(initialValue)
    private var retainedVelocity = 0f
    val value: Float
        get() = animation.value

    fun asState(): State<Float> = animation.asState()

    suspend fun snapTo(value: Float) {
        animation.snapTo(value)
        retainedVelocity = 0f
    }

    suspend fun animateTo(target: Float, spec: SpringSpec<Float>, impulse: Float = 0f) {
        animation.animateTo(target, spec, initialVelocity = retainedVelocity + impulse) {
            retainedVelocity = velocity
        }
        retainedVelocity = 0f
    }
}

internal class LunarisBarOriginalPopupState {
    var launchChipId: PopupChipId? = null
    var launchScaleX = 1f
    var launchScaleY = 1f
    var chipId by mutableStateOf<PopupChipId?>(null)
    var visible by mutableStateOf(false)
    var width by mutableStateOf<State<Float>?>(null)
    var height by mutableStateOf<State<Float>?>(null)
    var handoffFraction by mutableFloatStateOf(0.12f)
    var returnProgress by mutableFloatStateOf(0f)

    fun returningChip(id: PopupChipId): Float =
        if (chipId == id && !visible && width != null && height != null) {
            maxOf(
                returnProgress,
                lunarisBarOriginalReturnFraction(width!!.value, height!!.value, handoffFraction),
            )
        } else 0f
}

internal fun lunarisBarOriginalReturnFraction(
    width: Float,
    height: Float,
    threshold: Float,
): Float {
    val fraction = ((threshold - maxOf(width, height)) / threshold).coerceIn(0f, 1f)
    return fraction * fraction * (3f - 2f * fraction)
}

internal val LocalLunarisBarOriginalPopupState = compositionLocalOf {
    LunarisBarOriginalPopupState()
}

internal class LunarisBarOriginalShape(private val radius: Dp, private val roundness: Float) :
    Shape {
    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline {
        val r = minOf(with(density) { radius.toPx() }, size.minDimension / 2f).coerceAtLeast(0f)
        val handle = r * (0.49477f + (0.5522848f - 0.49477f) * roundness.coerceIn(0f, 1f))
        val w = size.width
        val h = size.height
        return Outline.Generic(
            Path().apply {
                moveTo(r, 0f)
                lineTo(w - r, 0f)
                cubicTo(w - r + handle, 0f, w, r - handle, w, r)
                lineTo(w, h - r)
                cubicTo(w, h - r + handle, w - r + handle, h, w - r, h)
                lineTo(r, h)
                cubicTo(r - handle, h, 0f, h - r + handle, 0f, h - r)
                lineTo(0f, r)
                cubicTo(0f, r - handle, r - handle, 0f, r, 0f)
                close()
            }
        )
    }
}

@Composable
internal fun LunarisBarOriginalChipSurface(
    progress: State<Float>,
    diameter: Dp,
    resting: Boolean,
    modifier: Modifier,
    onMainSizeChanged: (IntSize) -> Unit,
    compactContent: @Composable () -> Unit,
    content: @Composable () -> Unit,
) {
    val settings = LocalLunarisBarState.current.settings
    val fraction = progress.value
    val blend = fraction.coerceIn(0f, 1f)
    val radius = diameter / 2f + (settings.cornerRadius.dp - diameter / 2f) * blend
    val surfaceShape = remember(radius, blend) { LunarisBarOriginalShape(radius, 1f - blend) }
    var mainSize by remember { mutableStateOf(IntSize.Zero) }
    val mainWidth = remember { LunarisBarOriginalSpring(0f) }
    val mainHeight = remember { LunarisBarOriginalSpring(0f) }
    LaunchedEffect(mainSize, settings.animationSpeed, settings.bounce) {
        if (mainSize.width <= 0 || mainSize.height <= 0) return@LaunchedEffect
        coroutineScope {
            launch {
                if (mainWidth.value == 0f) mainWidth.snapTo(mainSize.width.toFloat())
                else
                    mainWidth.animateTo(
                        mainSize.width.toFloat(),
                        lunarisBarOriginalSpring(settings, 480f, 1f, threshold = 0.5f),
                    )
            }
            launch {
                if (mainHeight.value == 0f) mainHeight.snapTo(mainSize.height.toFloat())
                else
                    mainHeight.animateTo(
                        mainSize.height.toFloat(),
                        lunarisBarOriginalSpring(settings, 480f, 1f, threshold = 0.5f),
                    )
            }
        }
    }
    Layout(
        modifier = modifier,
        content = {
            LunarisBarSurface(
                mini = true,
                resting = resting,
                shape = surfaceShape,
                restingProgress = if (resting) blend else null,
            ) {}
            Box(if (blend < 0.5f) Modifier.clearAndSetSemantics {} else Modifier) { content() }
            Box(if (blend >= 0.5f) Modifier.clearAndSetSemantics {} else Modifier) {
                compactContent()
            }
        },
    ) { measurables, constraints ->
        val main = measurables[1].measure(constraints.copy(minWidth = 0, minHeight = 0))
        mainSize = IntSize(main.width, main.height)
        onMainSizeChanged(mainSize)
        val compactSize = diameter.roundToPx().coerceAtLeast(1)
        val compact = measurables[2].measure(Constraints.fixed(compactSize, compactSize))
        val fullWidth = if (mainWidth.value > 0f) mainWidth.value else main.width.toFloat()
        val fullHeight = if (mainHeight.value > 0f) mainHeight.value else main.height.toFloat()
        val width =
            constraints.constrainWidth(
                (compactSize + (fullWidth - compactSize) * fraction).roundToInt().coerceAtLeast(1)
            )
        val height =
            constraints.constrainHeight(
                (compactSize + (fullHeight - compactSize) * fraction).roundToInt().coerceAtLeast(1)
            )
        val surface = measurables[0].measure(Constraints.fixed(width, height))
        layout(width, height) {
            surface.place(0, 0)
            val mainLeft = (width - main.width) / 2f
            val mainTop = (height - main.height) / 2f
            main.placeWithLayer(mainLeft.roundToInt(), mainTop.roundToInt()) {
                translationX = mainLeft - mainLeft.roundToInt()
                translationY = mainTop - mainTop.roundToInt()
                alpha = ((blend - 0.35f) / 0.65f).coerceIn(0f, 1f)
                val contentScale =
                    minOf(
                            width.toFloat() / main.width.coerceAtLeast(1),
                            height.toFloat() / main.height.coerceAtLeast(1),
                        )
                        .coerceAtLeast(0.01f)
                scaleX = contentScale
                scaleY = contentScale
                val sx = scaleX
                val sy = scaleY
                this.shape =
                    object : Shape {
                        override fun createOutline(
                            size: Size,
                            layoutDirection: LayoutDirection,
                            density: Density,
                        ): Outline {
                            val outline =
                                surfaceShape.createOutline(
                                    Size(width.toFloat(), height.toFloat()),
                                    layoutDirection,
                                    density,
                                ) as Outline.Generic
                            return Outline.Generic(
                                Path().apply {
                                    addPath(outline.path)
                                    transform(
                                        Matrix().apply {
                                            translate(size.width / 2f, size.height / 2f)
                                            scale(1f / sx, 1f / sy)
                                            translate(-width / 2f, -height / 2f)
                                        }
                                    )
                                }
                            )
                        }
                    }
                clip = true
            }
            val compactLeft = (width - compact.width) / 2f
            val compactTop = (height - compact.height) / 2f
            compact.placeWithLayer(compactLeft.roundToInt(), compactTop.roundToInt()) {
                translationX = compactLeft - compactLeft.roundToInt()
                translationY = compactTop - compactTop.roundToInt()
                alpha = (1f - blend / 0.65f).coerceIn(0f, 1f)
                scaleX = 1f + 0.08f * blend
                scaleY = 1f - 0.04f * blend
            }
        }
    }
}

@Composable
internal fun LunarisBarOriginalChips(
    chips: List<PopupChipModel.Shown>,
    selectedChip: PopupChipModel.Shown,
    companionChip: PopupChipModel.Shown?,
    companionOnRight: Boolean,
    balanceCompanion: Boolean,
    diameter: Dp,
    collapseForShade: Boolean,
    onGesture: (Float, Float) -> Unit,
    content: @Composable (PopupChipModel.Shown, State<Float>, Boolean, (IntSize) -> Unit) -> Unit,
) {
    val currentGesture by rememberUpdatedState(onGesture)
    val liquidMotion = LocalLunarisBarLiquidMotion.current
    val mainExpansion = remember { mutableStateOf(1f) }
    val compactExpansion = remember { mutableStateOf(0f) }
    val gap = DynamicIslandCompanionGap
    val reserved = diameter + gap
    Row(
        modifier = Modifier.pointerInput(collapseForShade, liquidMotion) {
            if (collapseForShade) return@pointerInput
            val retreatDistance = 36.dp.toPx().coerceAtLeast(1f)
            var x = 0f
            var y = 0f
            detectDragGestures(
                onDragStart = { x = 0f; y = 0f },
                onDrag = { change, amount ->
                    x += amount.x
                    y += amount.y
                    liquidMotion?.dragPull = if (kotlin.math.abs(x) > kotlin.math.abs(y))
                        (kotlin.math.abs(x) / retreatDistance).coerceIn(0f, 1f) else 0f
                    change.consume()
                },
                onDragEnd = {
                    liquidMotion?.dragPull = 0f
                    currentGesture(x, y)
                },
                onDragCancel = {
                    liquidMotion?.dragPull = 0f
                    x = 0f; y = 0f
                },
            )
        },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (companionChip != null) {
            if (!companionOnRight) {
                LunarisBarStableSlot(companionChip, chips, companionSlot = true) { chip ->
                    content(chip, compactExpansion, true) {}
                }
                LunarisBarLiquidGap(gap, diameter, chips)
            } else if (balanceCompanion) {
                Spacer(Modifier.width(reserved))
            }
        }
        LunarisBarStableSlot(selectedChip, chips, Modifier.weight(1f, fill = false),
            animateWidth = true) { chip ->
            content(chip, mainExpansion, false) {}
        }
        if (companionChip != null) {
            if (companionOnRight) {
                LunarisBarLiquidGap(gap, diameter, chips)
                LunarisBarStableSlot(companionChip, chips, companionSlot = true) { chip ->
                    content(chip, compactExpansion, true) {}
                }
            } else if (balanceCompanion) {
                Spacer(Modifier.width(reserved))
            }
        }
    }
}
