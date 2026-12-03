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

package com.android.systemui.statusbar.featurepods.popups.ui.compose

import android.os.BatteryManager
import android.widget.TextClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.android.internal.util.lunaris.LunarisBarSettings
import com.android.systemui.common.shared.model.Icon as IconModel
import com.android.systemui.common.ui.compose.Icon
import com.android.systemui.qs.composefragment.cosStatusGlow
import com.android.systemui.statusbar.featurepods.popups.ui.model.BluetoothBatteryComponent
import com.android.systemui.statusbar.featurepods.popups.ui.model.PopupChipModel
import com.android.systemui.statusbar.featurepods.popups.ui.model.PopupContentModel
import com.android.systemui.statusbar.featurepods.popups.ui.model.SystemEventKind
import com.android.systemui.statusbar.featurepods.screenrecord.shared.model.ScreenRecordPopupModel
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// Keep a single real chip per slot; its identity comes from the shared liquid clock.
@Composable
internal fun LunarisBarStableSlot(
    target: PopupChipModel.Shown,
    chips: List<PopupChipModel.Shown>,
    modifier: Modifier = Modifier,
    animateWidth: Boolean = false,
    companionSlot: Boolean = false,
    content: @Composable (PopupChipModel.Shown) -> Unit,
) {
    val settings = LocalLunarisBarState.current.settings
    val motion = LocalLunarisBarLiquidMotion.current
    val reduced = settings.isReducedMotion || !android.animation.ValueAnimator.areAnimatorsEnabled()
    val speed = settings.animationSpeed.coerceIn(0.1f, 4f)
    val id = if (companionSlot) motion?.displayed?.second else motion?.displayed?.first
    val shown = if (id == null || id == target.chipId) target
        else chips.firstOrNull { it.chipId == id } ?: target
    var measuredWidth by remember { mutableIntStateOf(0) }
    val width = remember { Animatable(0f) }
    LaunchedEffect(measuredWidth, reduced, speed, animateWidth) {
        if (measuredWidth <= 0) return@LaunchedEffect
        if (reduced || !animateWidth || width.value == 0f) width.snapTo(measuredWidth.toFloat())
        else width.animateTo(
            measuredWidth.toFloat(),
            spring(
                dampingRatio = 1f,
                stiffness = 740f * speed * speed,
                visibilityThreshold = 0.5f,
            ),
        )
    }
    Layout(
        modifier = modifier.onGloballyPositioned { coordinates ->
            if (motion != null) {
                val origin = coordinates.positionInWindow()
                val bounds = Rect(origin.x, origin.y, origin.x + coordinates.size.width,
                    origin.y + coordinates.size.height)
                if (companionSlot) motion.companionBounds = bounds
                else motion.mainBounds = bounds
            }
        },
        content = {
            CompositionLocalProvider(LocalLunarisBarLiquidCompanion provides companionSlot) {
                content(shown)
            }
        },
    ) { measurables, constraints ->
        val child = measurables.single().measure(constraints.copy(minWidth = 0, minHeight = 0))
        if (animateWidth && measuredWidth != child.width) measuredWidth = child.width
        val w = constraints.constrainWidth(
            if (animateWidth && !reduced && width.value > 0f) width.value.roundToInt()
            else child.width
        )
        val h = constraints.constrainHeight(child.height)
        // Leave the outer edges anchored and allow extension only into the
        // real companion gap. Even two maximally stretched chips cannot cross.
        val gapPx = DynamicIslandCompanionGap.toPx()
        val liftLimit = 2.dp.toPx()
        layout(w, h) {
            child.placeWithLayer(0, (h - child.height) / 2) {
                val paired = motion?.displayed?.second != null
                val delta = motion?.widthDelta(w.toFloat(), gapPx, !companionSlot, paired) ?: 0f
                val shift = motion?.centerShift(w.toFloat(), gapPx, !companionSlot, paired) ?: 0f
                transformOrigin = TransformOrigin.Center
                translationX = (w - child.width) * 0.5f + shift
                scaleX = (w + delta).coerceAtLeast(1f) / child.width.coerceAtLeast(1)
                scaleY = motion?.verticalScale(!companionSlot) ?: 1f
                translationY = motion?.verticalOffset(h.toFloat(), liftLimit) ?: 0f
                // The shared Spring Launch lift is bounded to the status bar.
                // The unified renderer owns the whole contour during exchange.
                // Modulated alpha avoids a rectangular offscreen clipping layer.
                alpha = 1f - (motion?.overlayAlpha ?: 0f)
                if (motion != null) compositingStrategy = CompositingStrategy.ModulateAlpha
                clip = false
            }
        }
    }
}

@Composable
internal fun LunarisBarChip(
    viewModel: PopupChipModel.Shown,
    pageCount: Int,
    cutoutSpec: DynamicIslandCutoutSpec,
    onTap: () -> Unit,
    modifier: Modifier = Modifier,
    onChipBoundsChanged: (Rect) -> Unit = {},
    popupAttached: Boolean = viewModel.isPopupShown,
    onPage: (Int) -> Unit = {},
    companion: Boolean = false,
    onCard: (String) -> Unit = {},
    measuring: Boolean = false,
    collapseForShade: Boolean = false,
    shadeReveal: State<Float>? = null,
    originalExpansion: State<Float>? = null,
    originalHidden: Boolean = false,
    onMainSizeChanged: (IntSize) -> Unit = {},
    glowRole: Int = if (companion) 2 else 1,
) {
    LunarisBarContentTheme(viewModel.popupContent, viewModel.chipId) {
        LunarisBarChipContent(
            viewModel,
            pageCount,
            cutoutSpec,
            onTap,
            modifier,
            onChipBoundsChanged,
            popupAttached,
            onPage,
            companion,
            onCard,
            measuring,
            collapseForShade,
            shadeReveal,
            originalExpansion,
            originalHidden,
            onMainSizeChanged,
            glowRole,
        )
    }
}

@Composable
private fun LunarisBarChipContent(
    viewModel: PopupChipModel.Shown,
    pageCount: Int,
    cutoutSpec: DynamicIslandCutoutSpec,
    onTap: () -> Unit,
    modifier: Modifier,
    onChipBoundsChanged: (Rect) -> Unit,
    popupAttached: Boolean,
    onPage: (Int) -> Unit,
    companion: Boolean,
    onCard: (String) -> Unit,
    measuring: Boolean,
    collapseForShade: Boolean,
    shadeReveal: State<Float>?,
    originalExpansion: State<Float>?,
    originalHidden: Boolean,
    onMainSizeChanged: (IntSize) -> Unit,
    glowRole: Int,
) {
    val state = LocalLunarisBarState.current
    val settings = state.settings
    val liquidMotion = LocalLunarisBarLiquidMotion.current
    val liquidCompanion = LocalLunarisBarLiquidCompanion.current
    val unlockRestore = LocalLunarisBarUnlockRestore.current
    val original = state.useOriginalMotion && !measuring
    val originalPopup = LocalLunarisBarOriginalPopupState.current
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scope = rememberCoroutineScope()
    var tapStretch by remember { mutableStateOf(false) }
    var tapJob by remember { mutableStateOf<Job?>(null) }
    var tapVersion by remember { mutableIntStateOf(0) }
    val premiumPressState = animateFloatAsState(
        targetValue = if (!measuring && !settings.isReducedMotion &&
            android.animation.ValueAnimator.areAnimatorsEnabled() && settings.bounce != 0 &&
            (isPressed || tapStretch)) 1f else 0f,
        animationSpec = spring(
            dampingRatio = if (isPressed || tapStretch) 0.94f else 0.86f,
            stiffness = (if (isPressed || tapStretch) 720f else 460f) *
                settings.animationSpeed.coerceIn(0.1f, 4f) *
                settings.animationSpeed.coerceIn(0.1f, 4f),
            visibilityThreshold = 0.003f,
        ),
        label = "lunaris_premium_press_retreat",
    )
    val premiumPress by premiumPressState
    SideEffect {
        if (!measuring && liquidMotion != null) {
            if (liquidCompanion) liquidMotion.companionPress = premiumPressState
            else liquidMotion.mainPress = premiumPressState
        }
    }
    val arrival = remember { LunarisBarOriginalSpring(if (original && !unlockRestore) 0f else 1f) }
    LaunchedEffect(original, settings.animationSpeed, settings.bounce, unlockRestore) {
        if (unlockRestore) arrival.snapTo(1f)
        else if (original) arrival.animateTo(1f, lunarisBarOriginalSpring(settings, 500f, 0.72f))
        else arrival.snapTo(1f)
    }
    val isShadeCollapsed by remember(shadeReveal) { derivedStateOf { shadeReveal?.value == 0f } }
    val mainContentVisible by
        remember(originalExpansion) {
            derivedStateOf { originalExpansion == null || originalExpansion.value > 0.35f }
        }
    val alignment = LunarisBarAlignment.fromSetting(settings.alignment)
    val layoutDirection = LocalLayoutDirection.current
    val colors = LocalLunarisBarColors.current
    if (liquidMotion != null && !measuring) {
        val effects = rememberBarEffects(settings, true, colors)
        val outline = if (effects.outlineStyle != 0) effects.outlineStart else colors.outline
        val stroke = if (effects.outlineStyle != 0) effects.outlineWidth
            else if (settings.outline(colors.dark)) settings.outlineWidth else 0f
        val palette = LiquidChipPalette(
            fill = colors.miniSurface,
            outline = outline.copy(alpha = outline.alpha * effects.outlineOpacity),
            outlineWidth = stroke,
            glow = if (effects.glowFollowsOutline) outline else effects.glowColor,
            glowStrength = if (effects.outerGlow &&
                (effects.outerGlowTarget == 3 || effects.outerGlowTarget == if (liquidCompanion) 2 else 1))
                effects.glowStrength else 0f,
            content = colors.miniContent,
            effects = effects,
        )
        SideEffect {
            if (liquidCompanion) liquidMotion.companionPalette = palette
            else liquidMotion.mainPalette = palette
        }
    }
    val context = LocalContext.current
    val view = LocalView.current
    val screenLocation = remember { IntArray(2) }
    val windowLocation = remember { IntArray(2) }
    val media = (viewModel.popupContent as? PopupContentModel.Media)?.model
    val utility = (viewModel.popupContent as? PopupContentModel.Utility)?.card
    val resting =
        utility?.id == "lunarisbar_home" ||
            (utility != null && !utility.enabled("mini_enabled", true) && !companion) ||
            (media != null && !settings.enabled("media_mini", true) && !companion)
    val battery = if (utility?.type == "battery") rememberLunarisBarBattery() else null
    val batteryScale =
        (battery?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100).coerceAtLeast(1)
    val batteryLevel =
        (battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) ?: 0) * 100 / batteryScale
    val temperature = (battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10f
    fun Modifier.liquidDetail(): Modifier {
        if (liquidMotion == null || measuring) return this
        return graphicsLayer {
            alpha = liquidMotion.detailVisibility.value.coerceIn(0f, 1f)
            scaleX = 0.94f + 0.06f * alpha
            scaleY = scaleX
            compositingStrategy = CompositingStrategy.ModulateAlpha
        }
    }
    @Composable
    fun batteryPart(key: String, fallback: Int) {
        val partModifier = if (key == "battery_right") Modifier.liquidDetail() else Modifier
        when (utility!!.integer(key, fallback, 0, 2)) {
            0 ->
                CircularProgressIndicator(
                    progress = { batteryLevel / 100f },
                    modifier = partModifier.size(20.dp),
                    color = colors.miniContent,
                    strokeWidth = 3.dp,
                )
            1 ->
                Text(
                    "$batteryLevel%",
                    modifier = partModifier,
                    color = colors.miniContent,
                    style = MaterialTheme.typography.labelMedium,
                )
            else ->
                Text(
                    if (utility.enabled("fahrenheit", false))
                        "${(temperature * 1.8f + 32f).toInt()}°F"
                    else "${temperature.toInt()}°C",
                    modifier = partModifier,
                    color = colors.miniContent,
                    style = MaterialTheme.typography.labelMedium,
                )
        }
    }
    val (widthScale, heightScale) = rememberDynamicIslandSizeScale()
    val scale = settings.miniScale
    val sideCamera =
        !companion && alignment != LunarisBarAlignment.CENTER && cutoutSpec.cutoutBounds != null
    val gapAtStart =
        (alignment == LunarisBarAlignment.LEFT) == (layoutDirection == LayoutDirection.Ltr)
    val cameraGap = if (companion) 0.dp else cutoutSpec.embeddedGapWidth
    val appear =
        remember(companion) { Animatable(if (companion && !settings.isReducedMotion && !unlockRestore) 0.3f else 1f) }
    LaunchedEffect(companion, settings.isReducedMotion, measuring, unlockRestore) {
        if (settings.isReducedMotion || measuring || unlockRestore) appear.snapTo(1f)
        else appear.animateTo(1f, spring(dampingRatio = 0.68f, stiffness = 480f))
    }
    val hideForPopup =
        viewModel.isPopupShown ||
            (original && (popupAttached || originalHidden)) ||
            (!state.alternativeAnimation &&
                settings.animationStyle == LunarisBarSettings.ANIMATION_STYLE_COLOR_OS &&
                !settings.isReducedMotion &&
                popupAttached)
    val originalContentActive = !original || (!hideForPopup && !resting)
    val chipInteractive = !collapseForShade && (!original || !hideForPopup)
    val compactGlow = original && resting && originalExpansion != null
    val collapse by
        animateFloatAsState(
            if (hideForPopup && !(original && (popupAttached || viewModel.isPopupShown))) 0f
            else 1f,
            tween(if (settings.isReducedMotion) 0 else (240 / settings.animationSpeed).toInt()),
            label = "lunarisbar_compact",
        )
    var rotation by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(
        media?.isPlaying,
        settings.isArtworkRotating,
        settings.isReducedMotion,
        popupAttached,
        measuring,
        isShadeCollapsed,
        mainContentVisible,
        originalContentActive,
    ) {
        if (
            measuring ||
                isShadeCollapsed ||
                !mainContentVisible ||
                !originalContentActive ||
                media?.isPlaying != true ||
                !settings.isArtworkRotating ||
                settings.isReducedMotion ||
                popupAttached
        )
            return@LaunchedEffect
        var last = 0L
        while (true) {
            withFrameNanos { now ->
                if (last != 0L) rotation = (rotation + (now - last) / 1e9f * 18f) % 360f
                last = now
            }
        }
    }
    val currentPerform by
        rememberUpdatedState<(String) -> Unit>({ action ->
            lunarisBarAction(action, context, viewModel, onTap, onPage, onCard)
        })
    fun perform(action: String) {
        if (settings.isHapticsEnabled)
            view.performHapticFeedback(android.view.HapticFeedbackConstants.CONTEXT_CLICK)
        val animatePress = !measuring && !settings.isReducedMotion &&
            settings.bounce != 0 && android.animation.ValueAnimator.areAnimatorsEnabled()
        if (!original && !animatePress) {
            currentPerform(action)
            return
        }
        tapJob?.cancel()
        tapVersion++
        val version = tapVersion
        tapStretch = true
        tapJob =
            scope.launch {
                try {
                    if (animatePress) {
                        val speed = settings.animationSpeed.coerceIn(0.1f, 4f)
                        delay((80f / speed).roundToInt().coerceIn(20, 140).toLong())
                    }
                    if (original) {
                        val p = premiumPress.coerceIn(-0.25f, 1f)
                        originalPopup.launchChipId = viewModel.chipId
                        originalPopup.launchScaleX = 1f - 0.09f * p
                        originalPopup.launchScaleY = 1f - 0.11f * p
                    }
                    currentPerform(action)
                } finally {
                    if (version == tapVersion) tapStretch = false
                }
            }
    }
    val ownMedia = media != null && settings.enabled("media_mini_custom", false)
    val event = viewModel.popupContent as? PopupContentModel.SystemEvent
    val bluetoothBatteryLevel =
        event
            ?.takeIf {
                it.kind == SystemEventKind.Bluetooth &&
                    settings.enabled("feature_bluetooth_show_battery", true)
            }
            ?.let { bluetoothEvent ->
                val batteries = bluetoothEvent.bluetoothBatteries.filter { it.level in 0..100 }
                val earbuds = batteries.filter { it.component != BluetoothBatteryComponent.Case }
                earbuds.takeIf { it.isNotEmpty() }?.let { it.sumOf { it.level } / it.size }
                    ?: batteries
                        .firstOrNull { it.component == BluetoothBatteryComponent.Case }
                        ?.level
                    ?: bluetoothEvent.progress
                        ?.takeIf { it in 0f..1f }
                        ?.let { (it * 100).roundToInt() }
            }
    val bluetoothBatteryText = bluetoothBatteryLevel?.let { "$it%" }
    val progress =
        if (event?.kind == SystemEventKind.Bluetooth) bluetoothBatteryLevel?.div(100f)
        else event?.progress
    val recording = (viewModel.popupContent as? PopupContentModel.ScreenRecord)?.model
    val statusIconTint =
        when {
            recording != null -> IslandAccents.Recording
            event?.kind == SystemEventKind.Charging -> IslandAccents.Battery
            else -> null
        }
    val pulseIcon =
        !settings.isReducedMotion &&
            (!original || !originalHidden) &&
            !measuring &&
            !isShadeCollapsed &&
            !viewModel.isPopupShown &&
            !popupAttached &&
            (recording is ScreenRecordPopupModel.Recording ||
                (event?.kind == SystemEventKind.Charging && event.pulse))
    val styledFeature = viewModel.popupContent.lunarisBarFeature(viewModel.chipId) != null
    val ownLeft = ownMedia || (styledFeature && settings.integer("left_palette", -1, -1, 20) >= 0)
    val ownRight = ownMedia || (styledFeature && settings.integer("right_palette", -1, -1, 20) >= 0)
    val shape =
        lunarisBarIconShape(
            settings.integer(if (ownMedia) "media_mini_left_shape" else "mini_shape", 2, 0, 31)
        )
    val rightShape =
        lunarisBarIconShape(
            settings.integer(if (ownMedia) "media_mini_right_shape" else "right_shape", 2, 0, 31)
        )
    val leftPalette =
        rememberLunarisBarPalette(
            settings.integer(
                if (media != null) "media_mini_left_palette" else "left_palette",
                0,
                0,
                20,
            ),
            lunarisBarPartColors(
                if (media != null) "media_mini_left" else "left",
                colors.miniSurface to colors.miniContent,
            ),
        )
    val rightPalette =
        rememberLunarisBarPalette(
            settings.integer(
                if (media != null) "media_mini_right_palette" else "right_palette",
                0,
                0,
                20,
            ),
            lunarisBarPartColors(
                if (media != null) "media_mini_right" else "right",
                colors.miniSurface to colors.miniContent,
            ),
        )
    val legacy =
        if (state.alternativeAnimation && !settings.isReducedMotion && !measuring)
            rememberDynamicIslandCollapseState(viewModel.isPopupShown, popupAttached)
        else null
    // The legacy compact morph clips the card body. Draw its halo outside
    // that clip instead of inside the Surface modifier.
    val glowHost = LocalBarGlowHost.current
    val chipGlow = if (LocalBarGlowTargetsEnabled.current) {
        BarChipGlow(glowHost, if (measuring) 0 else glowRole) {
            val returning = if (original) originalPopup.returningChip(viewModel.chipId) else 0f
            val opacity = when {
                legacy != null -> legacy.surfaceAlpha
                original && popupAttached -> returning
                settings.enabled("mini_fade", true) -> collapse
                hideForPopup -> 0f
                else -> 1f
            }
            opacity * (shadeReveal?.value ?: 1f) * (1f - (liquidMotion?.overlayAlpha ?: 0f))
        }
    } else null
    val morphGlow = if (legacy != null && !measuring)
        rememberBarEffects(settings, true, colors).takeIf { it.outerGlow && it.glowStrength > 0f }
    else null
    val morphRotation = morphGlow?.let {
        rememberBarOutlineRotation(it, if (resting) settings.collapsedBorder.toFloat() else it.outlineWidth)
    }
    val legacyBodyShape =
        if (companion) CircleShape else LunarisBarSquircle(settings.cornerRadius.dp)
    val legacyGlowModifier = if (legacy != null && chipGlow != null && morphGlow != null) {
        barWindowOuterGlow(chipGlow, morphGlow, barLegacyGlowShape(legacy, legacyBodyShape),
            morphRotation)
    } else Modifier
    val artwork = media?.artworkIcon ?: viewModel.icons.firstOrNull()?.icon
    // Respect icon visibility and special text/progress-only configurations.
    // Those slots retain their real content during a switch.
    val primaryIconVisible = if (liquidCompanion && originalExpansion != null) {
        utility != null || artwork != null
    } else !resting && (
        (utility != null && (companion || utility.type != "battery")) ||
        (companion && artwork != null) ||
        (utility?.type != "battery" && artwork != null &&
            (!styledFeature || settings.integer("left_content", 0, 0, 2) != 2) &&
            (media == null || settings.enabled("media_mini", true)))
    )
    SideEffect {
        if (liquidMotion != null && !primaryIconVisible) {
            if (liquidCompanion) liquidMotion.companionAnchor = null
            else liquidMotion.mainAnchor = null
        }
    }
    fun Modifier.liquidAnchor(compact: Boolean = false): Modifier {
        if (liquidMotion == null || measuring || !primaryIconVisible ||
            (originalExpansion != null && compact != liquidCompanion)) return this
        return onGloballyPositioned { coordinates ->
            val center = coordinates.localToWindow(Offset(coordinates.size.width / 2f,
                coordinates.size.height / 2f))
            val anchor = LiquidIconAnchor(viewModel.chipId, center,
                minOf(coordinates.size.width, coordinates.size.height).toFloat())
            if (liquidCompanion) liquidMotion.companionAnchor = anchor
            else liquidMotion.mainAnchor = anchor
        }
    }
    val dimensions =
        (if (resting) settings.integer("camera_height", 24, 8, 64).dp else 32.dp) *
            heightScale *
            scale
    val iconSize = (if (companion) 18.dp else 20.dp) * heightScale * scale
    @Composable
    fun ChipSurface(modifier: Modifier, content: @Composable BoxScope.() -> Unit) {
        CompositionLocalProvider(LocalBarChipGlow provides chipGlow) {
            if (original && originalExpansion != null) {
                LunarisBarOriginalChipSurface(
                    progress = originalExpansion,
                    diameter = DynamicIslandCompanionDiameter * heightScale * scale,
                    resting = resting,
                    modifier = modifier,
                    onMainSizeChanged = onMainSizeChanged,
                    compactContent = {
                        Box(
                            Modifier.fillMaxSize()
                                .graphicsLayer {
                                    val phase = liquidMotion?.merge ?: 0f
                                    alpha = 1f - 0.12f * phase
                                    scaleX = 1f - 0.025f * phase
                                    scaleY = 1f - 0.025f * phase
                                    if (liquidMotion != null) compositingStrategy = CompositingStrategy.ModulateAlpha
                                }
                                .combinedClickable(
                                    enabled = chipInteractive && originalExpansion.value < 0.5f,
                                    interactionSource = interactionSource,
                                    indication = LocalIndication.current,
                                    onClick = { perform("expand") },
                                ),
                            contentAlignment = androidx.compose.ui.Alignment.Center,
                        ) {
                            if (utility != null) {
                                androidx.compose.material3.Icon(
                                    lunarisBarUtilityGlyph(utility.type),
                                    null,
                                    Modifier.size(18.dp * heightScale * scale)
                                        .liquidAnchor(compact = true)
                                        .lunarisBarStatusPulse(pulseIcon && !mainContentVisible)
                                        .clip(shape),
                                    tint = colors.miniContent,
                                )
                            } else if (artwork != null) {
                                Icon(
                                    artwork,
                                    Modifier.size(18.dp * heightScale * scale)
                                        .liquidAnchor(compact = true)
                                        .lunarisBarStatusPulse(pulseIcon && !mainContentVisible)
                                        .clip(shape),
                                    tint =
                                        if (statusIconTint != null) statusIconTint
                                        else if (
                                            media != null ||
                                                viewModel.icons.firstOrNull()?.tint == false
                                        )
                                            Color.Unspecified
                                        else colors.miniContent,
                                )
                            }
                        }
                    },
                ) {
                    Box { content() }
                }
            } else {
                LunarisBarSurface(
                    mini = true,
                    resting = resting,
                    shape =
                        if (companion) CircleShape else LunarisBarSquircle(settings.cornerRadius.dp),
                    modifier = modifier,
                    drawOuterGlow = legacy == null,
                    outlineRotationOverride = morphRotation,
                    content = content,
                )
            }
        }
    }
    ChipSurface(
        modifier =
            modifier
                .then(
                    if (companion)
                        Modifier.size(DynamicIslandCompanionDiameter * heightScale * scale)
                    else Modifier
                )
                .onGloballyPositioned { coordinates ->
                    view.getLocationOnScreen(screenLocation)
                    view.getLocationInWindow(windowLocation)
                    onChipBoundsChanged(
                        coordinates
                            .boundsInWindow()
                            .translate(
                                androidx.compose.ui.geometry.Offset(
                                    (screenLocation[0] - windowLocation[0]).toFloat(),
                                    (screenLocation[1] - windowLocation[1]).toFloat(),
                                )
                            )
                    )
                }
                .graphicsLayer {
                    val returning =
                        if (original) originalPopup.returningChip(viewModel.chipId) else 0f
                    val reveal = if (original && popupAttached) returning else collapse
                    alpha =
                        if (legacy != null) 1f
                        else if (original && popupAttached) returning
                        else if (settings.enabled("mini_fade", true)) reveal
                        else if (hideForPopup) 0f else 1f
                    // Avoid an offscreen alpha buffer cutting off the halo
                    // while the compact chip fades back into the status bar.
                    if (settings.enabled(barEffectKey(true, colors.dark, "outer_glow"), false)) {
                        compositingStrategy = CompositingStrategy.ModulateAlpha
                    }
                    if (original) {
                        val rebound = 4f * returning * (1f - returning)
                        scaleX =
                            (0.84f + 0.16f * arrival.value) *
                                (1f + 0.024f * rebound)
                        scaleY =
                            (0.76f + 0.24f * arrival.value) *
                                (1f - 0.012f * rebound)
                    } else {
                        scaleX =
                            appear.value * (if (legacy != null) 1f else 0.78f + 0.22f * collapse)
                        scaleY = scaleX
                    }
                    // A press recedes into the surface, then returns with
                    // a damped recoil. It is separate from popup semantics.
                    // Active liquid slots already own the press depth.
                    // Standalone chips use the equivalent local scale only.
                    if (liquidMotion == null) {
                        val retreat = premiumPress.coerceIn(-0.25f, 1f)
                        scaleX *= 1f - 0.09f * retreat
                        scaleY *= 1f - 0.11f * retreat
                    }
                    transformOrigin =
                        TransformOrigin(
                            0.5f,
                            when (settings.scaleAlignment) {
                                1 -> 0f
                                2 -> 1f
                                else -> 0.5f
                            },
                        )
                }
                .then(
                    if (legacy != null)
                        Modifier.islandCompactMorph(
                            legacy, colors.outline, drawBackground = false,
                            outerGlow = if (chipGlow == null) morphGlow else null,
                            glowRotation = morphRotation, glowModifier = legacyGlowModifier,
                        )
                    else Modifier
                )
                .cosStatusGlow(
                    trigger = viewModel.statusGlowKey(),
                    cornerRadius =
                        if (originalExpansion != null) {
                            val compactRadius =
                                DynamicIslandCompanionDiameter * heightScale * scale / 2f
                            compactRadius +
                                (settings.cornerRadius.dp - compactRadius) *
                                    originalExpansion.value.coerceIn(0f, 1f)
                        } else if (companion) 100.dp else settings.cornerRadius.dp,
                    enabled =
                        settings.enabled("status_glow", true) &&
                            !settings.isReducedMotion &&
                            !measuring &&
                            (!resting || compactGlow),
                    visible =
                        !collapseForShade &&
                            !viewModel.isPopupShown &&
                            !popupAttached &&
                            (!original || !originalHidden) &&
                            (!compactGlow || originalExpansion!!.value < 0.995f),
                    alpha = {
                        (legacy?.surfaceAlpha ?: collapse) *
                            (shadeReveal?.value ?: 1f) *
                            if (compactGlow) 1f - originalExpansion!!.value.coerceIn(0f, 1f) else 1f
                    },
                )
                .then(
                    if (original && hideForPopup) Modifier.clearAndSetSemantics {}
                    else
                        Modifier.semantics {
                            contentDescription =
                                if (event?.kind == SystemEventKind.Bluetooth)
                                    listOfNotNull(event.title, event.text, bluetoothBatteryText)
                                        .distinct()
                                        .filter { it.isNotBlank() }
                                        .joinToString(": ")
                                else viewModel.contentDescription ?: viewModel.chipText.orEmpty()
                        }
                )
    ) {
        LunarisBarChipRow(
            centerCamera = !companion && !resting && alignment == LunarisBarAlignment.CENTER,
            spacing = 5.dp * scale,
            companion = companion,
            modifier =
                Modifier.graphicsLayer {
                        val phase = liquidMotion?.merge ?: 0f
                        alpha = (legacy?.contentAlpha ?: 1f) * (1f - 0.12f * phase)
                        if (liquidMotion != null) compositingStrategy = CompositingStrategy.ModulateAlpha
                        val liquidScale = 1f - 0.025f * phase
                        scaleX = (legacy?.contentScale ?: 1f) * liquidScale
                        scaleY = scaleX
                    }
                    .then(
                        if (companion) Modifier.fillMaxSize()
                        else Modifier.defaultMinSize(minHeight = dimensions)
                    )
                    .widthIn(max = 240.dp * widthScale + cameraGap)
                    .combinedClickable(
                        enabled =
                            chipInteractive &&
                                (originalExpansion == null || originalExpansion.value >= 0.5f),
                        interactionSource = interactionSource,
                        indication = LocalIndication.current,
                        onClick = {
                            perform(
                                if (companion) "expand" else settings.text("gesture_tap", "expand")
                            )
                        },
                        onDoubleClick =
                            settings
                                .text("gesture_double_tap", "none")
                                .takeUnless { it == "none" || companion }
                                ?.let { action -> { perform(action) } },
                        onLongClick =
                            if (companion) null
                            else ({ perform(settings.text("gesture_long_press", "open_app")) }),
                    )
                    .padding(
                        start =
                            if (companion) 0.dp
                            else
                                5.dp * scale +
                                    if (sideCamera && !resting && gapAtStart) cameraGap else 0.dp,
                        end =
                            if (companion) 0.dp
                            else
                                5.dp * scale +
                                    if (sideCamera && !resting && !gapAtStart) cameraGap else 0.dp,
                        top = if (companion) 0.dp else 3.dp * scale,
                        bottom = if (companion) 0.dp else 3.dp * scale,
                    ),
        ) {
            if (resting) {
                Spacer(
                    Modifier.width(
                        if (cutoutSpec.cutoutBounds != null) cameraGap
                        else settings.integer("camera_width", 25, 0, 120).dp
                    )
                )
            } else {
                if (utility != null && (companion || utility.type != "battery")) {
                    androidx.compose.material3.Icon(
                        lunarisBarUtilityGlyph(utility.type),
                        null,
                        modifier = Modifier.size(iconSize).liquidAnchor().clip(shape),
                        tint = colors.miniContent,
                    )
                } else if (companion && artwork != null) {
                    Icon(
                        artwork,
                        modifier =
                            Modifier.size(iconSize)
                                .liquidAnchor()
                                .lunarisBarStatusPulse(pulseIcon && mainContentVisible)
                                .clip(shape),
                        tint =
                            if (statusIconTint != null) statusIconTint
                            else if (media != null || viewModel.icons.firstOrNull()?.tint == false)
                                Color.Unspecified
                            else colors.miniContent,
                    )
                } else if (utility?.type == "battery") batteryPart("battery_left", 0)
                else if (
                    (!styledFeature || settings.integer("left_content", 0, 0, 2) != 2) &&
                        artwork != null &&
                        (media == null || settings.enabled("media_mini", true))
                ) {
                    Icon(
                        artwork,
                        modifier =
                            Modifier.size(iconSize)
                                .liquidAnchor()
                                .lunarisBarStatusPulse(pulseIcon && mainContentVisible)
                                .graphicsLayer { rotationZ = if (media != null) rotation else 0f }
                                .clip(shape)
                                .then(
                                    if (ownLeft) Modifier.background(leftPalette.first, shape)
                                    else Modifier
                                )
                                .then(
                                    if (
                                        media != null && settings.enabled("media_thin_border", true)
                                    )
                                        Modifier.border(
                                            0.5.dp,
                                            colors.miniContent.copy(alpha = 0.35f),
                                            shape,
                                        )
                                    else Modifier
                                ),
                        tint =
                            if (statusIconTint != null) statusIconTint
                            else if (media != null || viewModel.icons.firstOrNull()?.tint == false)
                                androidx.compose.ui.graphics.Color.Unspecified
                            else if (ownLeft) leftPalette.second else colors.miniContent,
                    )
                }
                if (!companion && alignment == LunarisBarAlignment.CENTER) {
                    Spacer(Modifier.layoutId(LunarisBarCameraGap).width(cameraGap))
                }
                if (!companion && media != null && settings.enabled("media_mini", true)) {
                    val appIcon = media.appIcon
                    if (
                        settings.integer("media_mini_right", 1, 0, 1) == 1 &&
                            settings.isEqualizerEnabled &&
                            media.isPlaying
                    ) {
                        if (!isShadeCollapsed && mainContentVisible && originalContentActive) {
                            Box(Modifier.liquidDetail()) {
                            AudioReactiveBars(
                                isPlaying = !settings.isReducedMotion && !measuring,
                                color = if (ownMedia) rightPalette.second else colors.miniContent,
                                artworkDrawable = (media.artworkIcon as? IconModel.Loaded)?.drawable,
                                barCount = settings.integer("equalizer_count", 4, 2, 6),
                                barStyle = settings.integer("equalizer_style", 0, 0, 5),
                                glow = settings.enabled("equalizer_glow", false),
                                motionEnabled = !settings.isReducedMotion && !measuring,
                                drawingHeight = settings.integer("equalizer_bar_height", 13, 6, 20).dp,
                                // The existing row is taller than the original 13 dp canvas.
                                // Leave clearance for the indicator halo without changing measurement.
                                drawingHeightLimit = (dimensions - 6.dp * scale - 4.dp)
                                    .coerceAtLeast(13.dp),
                                horizontalInset = 2.dp,
                                horizontalOffset = settings.integer("equalizer_bar_offset_x", 0, -2, 2).dp,
                                customColor = if (settings.integer("equalizer_bar_color_mode", 0, 0, 1) == 1)
                                    Color(settings.integer("equalizer_bar_color", -1, Int.MIN_VALUE, Int.MAX_VALUE))
                                else null,
                            )
                            }
                        } else if (original) Spacer(Modifier.size(width = 14.8.dp, height = 13.dp))
                    } else if (appIcon != null) {
                        Icon(
                            appIcon,
                            modifier =
                                Modifier.size(iconSize)
                                    .liquidDetail()
                                    .clip(rightShape)
                                    .then(
                                        if (ownMedia) Modifier.background(rightPalette.first)
                                        else Modifier
                                    ),
                            tint = androidx.compose.ui.graphics.Color.Unspecified,
                        )
                    }
                } else if (!companion && utility?.type == "battery") {
                    batteryPart("battery_right", 1)
                } else if (!companion && utility?.type == "clock") {
                    AndroidView(
                        modifier = Modifier.liquidDetail(),
                        factory = { TextClock(it) },
                        update = {
                            it.format12Hour =
                                if (utility.enabled("seconds", false)) "h:mm:ss" else "h:mm"
                            it.format24Hour =
                                if (utility.enabled("seconds", false)) "HH:mm:ss" else "HH:mm"
                            it.timeZone =
                                utility.text("timezone", "").takeIf { zone -> zone.isNotBlank() }
                            it.setTextColor(colors.miniContent.toArgb())
                            it.textSize = 12f
                        },
                    )
                } else if (
                    !companion && styledFeature && settings.integer("right_content", 0, 0, 3) == 1
                ) {
                    (event?.icon ?: viewModel.icons.firstOrNull()?.icon)?.let {
                        Icon(
                            it,
                            modifier =
                                Modifier.size(iconSize)
                                    .liquidDetail()
                                    .lunarisBarStatusPulse(pulseIcon && mainContentVisible)
                                    .clip(rightShape)
                                    .then(
                                        if (ownRight) Modifier.background(rightPalette.first)
                                        else Modifier
                                    ),
                            tint =
                                if (statusIconTint != null) statusIconTint
                                else if (it is IconModel.Loaded) Color.Unspecified
                                else if (ownRight) rightPalette.second else colors.miniContent,
                        )
                    }
                } else if (
                    !companion &&
                        event != null &&
                        settings.integer("right_content", 0, 0, 3) == 2 &&
                        progress != null
                ) {
                    CircularProgressIndicator(
                        progress = { progress.coerceIn(0f, 1f) },
                        modifier = Modifier.size(24.dp).liquidDetail(),
                        color = if (ownRight) rightPalette.second else colors.miniContent,
                        strokeWidth = 3.dp,
                    )
                } else if (
                    !companion &&
                        (!styledFeature || settings.integer("right_content", 0, 0, 3) != 3)
                ) {
                    val value =
                        when {
                            viewModel.popupContent is PopupContentModel.Flashlight ->
                                viewModel.chipText
                            event?.kind ==
                                com.android.systemui.statusbar.featurepods.popups.ui.model
                                    .SystemEventKind
                                    .Timer -> rememberTimerText(event)
                            event?.kind ==
                                com.android.systemui.statusbar.featurepods.popups.ui.model
                                    .SystemEventKind
                                    .Bluetooth -> bluetoothBatteryText
                            event?.kind in
                                listOf(
                                    com.android.systemui.statusbar.featurepods.popups.ui.model
                                        .SystemEventKind
                                        .Charging,
                                    com.android.systemui.statusbar.featurepods.popups.ui.model
                                        .SystemEventKind
                                        .Notification,
                                    com.android.systemui.statusbar.featurepods.popups.ui.model
                                        .SystemEventKind
                                        .Ongoing,
                                    com.android.systemui.statusbar.featurepods.popups.ui.model
                                        .SystemEventKind
                                        .Hotspot,
                                ) -> viewModel.chipText
                            viewModel.callStartTimeMs != null ||
                                viewModel.popupContent is PopupContentModel.Stopwatch ->
                                rememberChipText(viewModel)
                            else -> viewModel.chipText
                        }
                    if (!value.isNullOrBlank())
                        Text(
                            value,
                            color = if (ownRight) rightPalette.second else colors.miniContent,
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier =
                                Modifier.widthIn(max = 116.dp)
                                    .liquidDetail()
                                    .then(
                                        if (ownRight)
                                            Modifier.background(rightPalette.first, rightShape)
                                                .padding(horizontal = 6.dp, vertical = 3.dp)
                                        else Modifier
                                    )
                                    .padding(end = 5.dp),
                        )
                }
                if (!companion && pageCount > 1) {
                    Box(
                        Modifier.size(4.dp)
                            .liquidDetail()
                            .background(colors.miniContent.copy(alpha = 0.65f), CircleShape)
                    )
                }
            }
        }
    }
}

@Composable
private fun Modifier.lunarisBarStatusPulse(enabled: Boolean): Modifier {
    if (!enabled) return this
    val transition = rememberInfiniteTransition(label = "lunarisbar_status_icon")
    val pulseAlpha by
        transition.animateFloat(
            initialValue = 1f,
            targetValue = 0.45f,
            animationSpec =
                infiniteRepeatable(tween(800, easing = FastOutSlowInEasing), RepeatMode.Reverse),
            label = "lunarisbar_status_icon_alpha",
        )
    return graphicsLayer { alpha = pulseAlpha }
}

private fun PopupChipModel.Shown.statusGlowKey(): Any =
    when (val content = popupContent) {
        is PopupContentModel.Media ->
            Triple(chipId, content.model.songName?.toString(), content.model.artistName?.toString())
        is PopupContentModel.SystemEvent -> Triple(chipId, content.kind, content.title)
        else -> chipId
    }
