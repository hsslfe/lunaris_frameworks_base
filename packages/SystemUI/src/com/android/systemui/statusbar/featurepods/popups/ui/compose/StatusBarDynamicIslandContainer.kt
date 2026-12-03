/*
 * Copyright (C) 2026 The Android Open Source Project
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

import android.animation.ValueAnimator
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.android.internal.util.lunaris.LunarisBarSettings
import com.android.systemui.statusbar.featurepods.popups.data.repository.LunarisBarTransitionState
import com.android.systemui.statusbar.featurepods.popups.ui.model.PopupChipId
import com.android.systemui.statusbar.featurepods.popups.ui.model.PopupChipModel
import com.android.systemui.statusbar.featurepods.popups.ui.model.PopupContentModel
import com.android.systemui.statusbar.featurepods.popups.ui.model.SystemEventKind
import com.android.systemui.statusbar.featurepods.popups.ui.model.isNotificationPopup
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/**
 * Number of concurrently active tasks at which the island starts showing an icon-only companion
 * "peek" chip beside the main one (ported from SmartIsland's secondary bubble). Matches
 * SmartIsland, which reveals its secondary bubble as soon as a second task exists (e.g. Media +
 * Flashlight); the companion then stands in for the two swipe-hint dots.
 */
private const val COMPANION_MIN_TASKS = 2

/** Phone-only centered dynamic island that pages through active popup chips. */
@Composable
fun StatusBarDynamicIslandContainer(
    chips: List<PopupChipModel.Shown>,
    onMediaControlPopupVisibilityChanged: (Boolean) -> Unit,
    onIslandBoundsChanged: (android.graphics.Rect) -> Unit = {},
    modifier: Modifier = Modifier,
    onIslandActiveChanged: (Boolean) -> Unit = {},
    onIslandMotionChanged: (Boolean, Float) -> Unit = { _, _ -> },
    mediaTransitionChip: PopupChipModel.Shown? = null,
    collapseForShade: Boolean = false,
    externalGlow: Boolean = true,
) {
    LunarisBarTheme {
        val originalPopup = remember { LunarisBarOriginalPopupState() }
        val hostView = LocalView.current
        val glowHost = remember(hostView, externalGlow) {
            if (externalGlow) BarWindowGlowHost(hostView) else null
        }
        DisposableEffect(glowHost) { onDispose { glowHost?.dispose() } }
        CompositionLocalProvider(
            LocalLunarisBarOriginalPopupState provides originalPopup,
            LocalBarGlowHost provides glowHost,
            LocalBarGlowTargetsEnabled provides true,
        ) {
            LunarisBarContainer(
                chips,
                onMediaControlPopupVisibilityChanged,
                onIslandBoundsChanged,
                modifier,
                onIslandActiveChanged,
                onIslandMotionChanged,
                mediaTransitionChip,
                collapseForShade,
            )
        }
    }
}

@Composable
private fun LunarisBarContainer(
    chips: List<PopupChipModel.Shown>,
    onMediaControlPopupVisibilityChanged: (Boolean) -> Unit,
    onIslandBoundsChanged: (android.graphics.Rect) -> Unit,
    modifier: Modifier,
    onIslandActiveChanged: (Boolean) -> Unit,
    onIslandMotionChanged: (Boolean, Float) -> Unit,
    mediaTransitionChip: PopupChipModel.Shown?,
    collapseForShade: Boolean,
) {
    val state = LocalLunarisBarState.current
    val settings = state.settings
    val context = LocalContext.current
    val view = LocalView.current
    val layoutDirection = LocalLayoutDirection.current
    val alignment = LunarisBarAlignment.fromSetting(settings.alignment)
    var hostLeft by remember { mutableFloatStateOf(0f) }
    val shadeReveal =
        animateFloatAsState(
            targetValue = if (collapseForShade) 0f else 1f,
            animationSpec =
                tween(
                    durationMillis =
                        if (settings.isReducedMotion || !ValueAnimator.areAnimatorsEnabled()) 0
                        else
                            ((if (collapseForShade) 240 else 320) /
                                    settings.animationSpeed.coerceAtLeast(0.1f))
                                .toInt(),
                    easing = FastOutSlowInEasing,
                ),
            label = "lunarisbar_shade_reveal",
        )
    val currentOnIslandBoundsChanged by rememberUpdatedState(onIslandBoundsChanged)
    val currentOnIslandActiveChanged by rememberUpdatedState(onIslandActiveChanged)
    val currentMediaVisibilityChanged by rememberUpdatedState(onMediaControlPopupVisibilityChanged)
    DisposableEffect(Unit) {
        onDispose {
            currentOnIslandBoundsChanged(android.graphics.Rect())
            currentOnIslandActiveChanged(false)
            currentMediaVisibilityChanged(false)
        }
    }
    val displayCutout = rememberDynamicIslandCutoutSpec()
    val (widthScale, heightScale) = rememberDynamicIslandSizeScale()
    val camera =
        displayCutout.cutoutBounds?.takeIf {
            lunarisBarCutoutMatches(alignment, it.center.x, displayCutout.windowWidthPx.toFloat())
        }
    val configuredGap = settings.integer("camera_width", 25, 0, 120).dp * widthScale
    val cutoutSpec =
        displayCutout.copy(
            cutoutBounds = camera,
            embeddedGapWidth =
                if (camera != null) maxOf(configuredGap, displayCutout.embeddedGapWidth)
                else if (alignment == LunarisBarAlignment.CENTER) configuredGap else 0.dp,
        )
    var selectedChipId by remember { mutableStateOf<PopupChipId?>(null) }
    var popupAnchorChip by remember { mutableStateOf<PopupChipModel.Shown?>(null) }
    var popupVisible by remember { mutableStateOf(false) }
    var popupGeneration by remember { mutableIntStateOf(0) }
    var pagedPopup by remember { mutableStateOf(false) }
    var requestedPopupPageId by remember { mutableStateOf<PopupChipId?>(null) }
    var popupPageRequestVersion by remember { mutableIntStateOf(0) }
    var knownChipIds by remember { mutableStateOf<List<PopupChipId>>(emptyList()) }
    var mainChipBounds by remember { mutableStateOf<Rect?>(null) }
    var measuredMainChipId by remember { mutableStateOf<PopupChipId?>(null) }
    var companionChipBounds by remember { mutableStateOf<Rect?>(null) }
    var measuredCompanionChipId by remember { mutableStateOf<PopupChipId?>(null) }
    var popupOriginBounds by remember { mutableStateOf<Rect?>(null) }
    var lastDirection by remember { mutableIntStateOf(1) }
    var squishTrigger by remember { mutableIntStateOf(0) }
    var mediaArrival by remember { mutableStateOf(false) }
    val squish = rememberLunarisBarMediaTransitionSquish(squishTrigger, settings)
    val targetRequestVersion by LunarisBarTransitionState.targetRequestVersion.collectAsState()

    fun withIslandLaunch(chip: PopupChipModel.Shown): PopupChipModel.Shown {
        val content = chip.popupContent as? PopupContentModel.Media ?: return chip
        val launch = content.model.openAppFromIsland ?: return chip
        return chip.copy(
            popupContent =
                content.copy(
                    model =
                        content.model.copy(
                            openApp = {
                                val bounds =
                                    if (chip.isPopupShown) popupOriginBounds
                                    else if (chip.chipId == measuredMainChipId || chips.size == 1)
                                        mainChipBounds
                                    else companionChipBounds
                                val controller =
                                    lunarisBarLaunchController(
                                        view,
                                        bounds,
                                        settings.isReducedMotion,
                                        onTransitionStart = { squishTrigger++ },
                                    )
                                chip.hidePopup()
                                launch(controller)
                            }
                        )
                )
        )
    }

    LaunchedEffect(state.userId) {
        popupGeneration++
        popupPageRequestVersion++
        popupAnchorChip = null
        popupVisible = false
        pagedPopup = false
        requestedPopupPageId = null
        popupOriginBounds = null
        measuredMainChipId = null
        mainChipBounds = null
        measuredCompanionChipId = null
        companionChipBounds = null
        selectedChipId = null
        knownChipIds = emptyList()
        mediaArrival = false
        squishTrigger = 0
    }

    fun PopupChipModel.Shown.isUnlockEvent(): Boolean =
        (popupContent as? PopupContentModel.SystemEvent)?.kind == SystemEventKind.Unlock

    val unlockShown = chips.firstOrNull { it.isUnlockEvent() && it.isPopupShown }
    val unlockAnchor = popupAnchorChip?.isUnlockEvent() == true
    val unlockHandoff = unlockShown != null || unlockAnchor
    val regularChips = chips.filterNot { it.isUnlockEvent() }
    val currentChipIds = regularChips.map { it.chipId }
    val restoreReveal = animateFloatAsState(
        targetValue = if (unlockHandoff) 0f else 1f,
        animationSpec = tween(
            durationMillis = if (unlockHandoff || settings.isReducedMotion ||
                !ValueAnimator.areAnimatorsEnabled()) 0
                else (240f / settings.animationSpeed.coerceIn(0.1f, 4f)).roundToInt(),
            easing = FastOutSlowInEasing,
        ),
        label = "lunaris_unlock_restore",
    )
    val restoringUnlock = !unlockHandoff && restoreReveal.value < 0.999f
    val unlockAnchorSize = with(LocalDensity.current) { (32.dp * settings.miniScale).toPx() }

    LaunchedEffect(currentChipIds, mediaTransitionChip?.chipId, targetRequestVersion, unlockHandoff) {
        if (unlockHandoff) {
            // Keep the user's prior selection while authentication owns the
            // surface. New regular activities must not steal this handoff.
            if (selectedChipId !in currentChipIds) selectedChipId = regularChips.firstOrNull()?.chipId
            knownChipIds = currentChipIds
            mediaArrival = false
            return@LaunchedEffect
        }
        val newestChipId =
            if (knownChipIds.isEmpty()) {
                PopupChipId.MediaControl.takeIf {
                    mediaTransitionChip != null && it in currentChipIds
                }
            } else {
                currentChipIds.lastOrNull { it !in knownChipIds }
            }
        selectedChipId =
            when {
                popupVisible && selectedChipId in currentChipIds -> selectedChipId
                newestChipId != null -> newestChipId
                selectedChipId in currentChipIds -> selectedChipId
                else -> regularChips.firstOrNull()?.chipId
            }
        val media =
            (chips.firstOrNull { it.chipId == PopupChipId.MediaControl }?.popupContent
                    as? PopupContentModel.Media)
                ?.model
        val display = view.display
        val hasMediaRequest =
            mediaTransitionChip != null &&
                media != null &&
                display != null &&
                LunarisBarTransitionState.consumeTargetRequest(
                    media.packageName,
                    media.sourceUserId ?: -1,
                    display.displayId,
                    display.rotation,
                )
        if (currentChipIds != knownChipIds || hasMediaRequest) {
            mediaArrival = hasMediaRequest && !popupVisible
        }
        if (hasMediaRequest && !popupVisible) {
            selectedChipId = PopupChipId.MediaControl
            squishTrigger++
        }
        knownChipIds = currentChipIds
    }

    val selectedIndex = regularChips.indexOfFirst { it.chipId == selectedChipId }.coerceAtLeast(0)
    val selectedChip = regularChips.getOrNull(selectedIndex)
    // During unlock exit the old card retains ownership until onHidden.
    // Do not replace its model with an unrelated regular popup mid-collapse.
    val shownChip = unlockShown ?: if (unlockAnchor) null else regularChips.firstOrNull { it.isPopupShown }
    val visiblePillBounds =
        mainChipBounds
            ?.takeUnless { it.isEmpty }
            ?.takeIf { chips.any { it.chipId == measuredMainChipId } }
    val isPopupAnchorRedacted =
        chips.any {
            it.chipId == popupAnchorChip?.chipId && it.popupContent == PopupContentModel.None
        }

    LaunchedEffect(shownChip?.chipId, shownChip?.popupContent?.isNotificationPopup,
        visiblePillBounds, isPopupAnchorRedacted, requestedPopupPageId, popupPageRequestVersion) {
        if (isPopupAnchorRedacted && unlockShown == null) {
            popupGeneration++
            popupPageRequestVersion++
            popupAnchorChip = null
            popupVisible = false
            popupOriginBounds = null
            pagedPopup = false
            requestedPopupPageId = null
        } else if (shownChip != null) {
            val pending = requestedPopupPageId
            val unlock = (shownChip.popupContent as? PopupContentModel.SystemEvent)?.kind ==
                SystemEventKind.Unlock
            if (pending != null && pending != shownChip.chipId && !unlock) return@LaunchedEffect
            if (unlock && pending != null) {
                requestedPopupPageId = null
                pagedPopup = false
            }
            val isUnlock = unlock
            val newOwner = popupAnchorChip?.chipId != shownChip.chipId ||
                popupAnchorChip?.isUnlockEvent() != isUnlock || !popupVisible
            if (newOwner) popupGeneration++
            if (isUnlock && newOwner) {
                // Freeze a centered, compact origin for the entire unlock
                // popup. Never derive it from the width of a former activity.
                val bounds = visiblePillBounds
                val location = IntArray(2)
                view.rootView.getLocationOnScreen(location)
                val centerX = location[0] + displayCutout.windowWidthPx / 2f
                popupOriginBounds =
                    if (bounds != null && displayCutout.windowWidthPx > 0) {
                        Rect(centerX - unlockAnchorSize / 2f, bounds.center.y - unlockAnchorSize / 2f,
                            centerX + unlockAnchorSize / 2f, bounds.center.y + unlockAnchorSize / 2f)
                    } else null
                requestedPopupPageId = null
                popupPageRequestVersion++
                pagedPopup = false
                mediaArrival = false
                mainChipBounds = null
                companionChipBounds = null
                measuredMainChipId = null
                measuredCompanionChipId = null
            } else if (!isUnlock && (
                popupAnchorChip == null ||
                    (shownChip.popupContent.isNotificationPopup && popupOriginBounds == null)
            )) {
                popupOriginBounds =
                    if (
                        shownChip.chipId != selectedChipId &&
                            shownChip.chipId == measuredCompanionChipId &&
                            companionChipBounds?.isEmpty == false
                    ) {
                        companionChipBounds
                    } else if (shownChip.popupContent.isNotificationPopup) {
                        visiblePillBounds
                    } else {
                        mainChipBounds
                    }
                selectedChipId = shownChip.chipId
            }
            popupAnchorChip = shownChip
            popupVisible = true
            if (requestedPopupPageId == shownChip.chipId) requestedPopupPageId = null
        } else if (popupAnchorChip != null && requestedPopupPageId == null && popupVisible) {
            popupGeneration++
            popupVisible = false
        }
    }

    // A rejected/removed page must not leave the popup in a pending state forever.
    val latestShownChip by rememberUpdatedState(shownChip)
    val latestUnlockHandoff by rememberUpdatedState(unlockHandoff)
    val latestRegularIds by rememberUpdatedState(currentChipIds)
    LaunchedEffect(requestedPopupPageId, popupPageRequestVersion, unlockHandoff) {
        if (unlockHandoff) return@LaunchedEffect
        val expectedId = requestedPopupPageId ?: return@LaunchedEffect
        val expectedVersion = popupPageRequestVersion
        kotlinx.coroutines.delay(450L)
        if (!latestUnlockHandoff && requestedPopupPageId == expectedId &&
            popupPageRequestVersion == expectedVersion) {
            // Reconcile to the actual owner if the latest request was rejected.
            // A stale timeout must never clear a newer request for the same ID.
            latestShownChip?.let { selectedChipId = it.chipId }
            requestedPopupPageId = null
        }
    }

    val mediaPopupShown = !unlockHandoff &&
        chips.any { it.chipId == PopupChipId.MediaControl && it.isPopupShown }
    LaunchedEffect(mediaPopupShown) {
        onMediaControlPopupVisibilityChanged(mediaPopupShown)
    }

    val switchScaleAnim = remember { Animatable(1f) }
    var switchInitialized by remember { mutableStateOf(false) }
    LaunchedEffect(
        selectedChipId,
        settings.isReducedMotion,
        mediaArrival,
        state.useOriginalMotion,
        pagedPopup,
        unlockHandoff,
        restoringUnlock,
    ) {
        if (!switchInitialized) {
            switchInitialized = true
            return@LaunchedEffect
        }
        if (unlockHandoff || restoringUnlock || pagedPopup || settings.isReducedMotion || state.useOriginalMotion) {
            switchScaleAnim.snapTo(1f)
            return@LaunchedEffect
        }
        if (selectedChipId == PopupChipId.MediaControl && mediaArrival) {
            switchScaleAnim.snapTo(1f)
            return@LaunchedEffect
        }
        switchScaleAnim.animateTo(0.92f, tween(40, easing = FastOutSlowInEasing))
        switchScaleAnim.animateTo(
            1f,
            spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = 650f),
        )
    }

    fun selectRelative(direction: Int) {
        if (latestUnlockHandoff || direction == 0 || regularChips.size <= 1) return
        val step = if (direction > 0) 1 else -1
        // Use the synchronous target; the shown model may lag behind fast swipes.
        val currentIndex =
            regularChips.indexOfFirst { it.chipId == (requestedPopupPageId ?: selectedChipId) }
                .takeIf { it >= 0 }
                ?: regularChips.indexOfFirst { it.chipId == shownChip?.chipId }
                    .takeIf { it >= 0 }
                ?: selectedIndex
        val newChip = regularChips[(currentIndex + step).mod(regularChips.size)]
        mediaArrival = false
        lastDirection = step
        selectedChipId = newChip.chipId
        if (popupVisible) {
            // The compact chip has already yielded to this popup. Keep it out of
            // the notch while the old and new page models exchange ownership.
            pagedPopup = true
            requestedPopupPageId = newChip.chipId
            popupPageRequestVersion++
            newChip.showPopup()
        }
    }

    fun selectCard(id: String) {
        if (latestUnlockHandoff) return
        regularChips
            .firstOrNull { it.chipId == PopupChipId.Utility(id) }
            ?.let {
                mediaArrival = false
                selectedChipId = it.chipId
                popupOriginBounds = mainChipBounds
                it.showPopup()
            }
    }

    val showCompanion = settings.isCompanionEnabled && regularChips.size >= COMPANION_MIN_TASKS
    val companionOnRight =
        when (alignment) {
            LunarisBarAlignment.LEFT -> true
            LunarisBarAlignment.RIGHT -> false
            LunarisBarAlignment.CENTER -> layoutDirection == LayoutDirection.Ltr
        }
    val companionAtEnd = companionOnRight == (layoutDirection == LayoutDirection.Ltr)
    val balanceCompanion = alignment == LunarisBarAlignment.CENTER
    val companionChip =
        if (showCompanion) {
            regularChips.getOrNull((selectedIndex + lastDirection).mod(regularChips.size))
        } else {
            null
        }
    val showCompanionChip = shownChip == null && popupAnchorChip == null
    val companionDiameter = DynamicIslandCompanionDiameter * heightScale * settings.miniScale
    val companionBalance = companionDiameter + DynamicIslandCompanionGap
    val effectivePageCount = if (showCompanion) 1 else regularChips.size
    val screenLocation = remember { IntArray(2) }
    val windowLocation = remember { IntArray(2) }
    fun publishIslandBounds() {
        view.getLocationOnScreen(screenLocation)
        view.getLocationInWindow(windowLocation)
        val dx = screenLocation[0] - windowLocation[0]
        val dy = screenLocation[1] - windowLocation[1]
        val coverage = android.graphics.Rect()
        fun include(bounds: Rect?) {
            if (bounds == null || bounds.isEmpty) return
            coverage.union(
                (bounds.left - dx).toInt(),
                (bounds.top - dy).toInt(),
                (bounds.right - dx).toInt(),
                (bounds.bottom - dy).toInt(),
            )
        }
        if (!unlockHandoff && shadeReveal.value > 0f) {
            if ((!pagedPopup || (!popupVisible && state.useOriginalMotion)) && selectedChip != null && !selectedChip.isPopupShown) include(mainChipBounds)
            if (companionChip != null && showCompanionChip) include(companionChipBounds)
        }
        currentOnIslandBoundsChanged(coverage)
    }
    SideEffect {
        onIslandMotionChanged(settings.isReducedMotion, settings.animationSpeed)
        currentOnIslandActiveChanged(
            unlockHandoff || selectedChip != null || popupAnchorChip != null || mediaTransitionChip != null
        )
        publishIslandBounds()
    }

    Box(
        modifier =
            modifier.fillMaxWidth().onGloballyPositioned { coordinates ->
                hostLeft = coordinates.positionInWindow().x
            },
        contentAlignment = Alignment.Center,
    ) {
        mediaTransitionChip?.takeUnless { unlockHandoff }?.let { media ->
            val destinationCount =
                chips.size + if (chips.any { it.chipId == media.chipId }) 0 else 1
            val destinationCompanion =
                settings.isCompanionEnabled && destinationCount >= COMPANION_MIN_TASKS
            LunarisBarPositionedContent(cutoutSpec, alignment, settings, hostLeft) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (destinationCompanion && (balanceCompanion || !companionAtEnd)) {
                        Spacer(Modifier.width(companionBalance))
                    }
                    LunarisBarMediaTarget(
                        media,
                        cutoutSpec,
                        if (destinationCompanion) 1 else destinationCount,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (destinationCompanion && (balanceCompanion || companionAtEnd)) {
                        Spacer(Modifier.width(companionBalance))
                    }
                }
            }
        }
        popupAnchorChip
            ?.takeUnless { isPopupAnchorRedacted || (unlockShown != null && !it.isUnlockEvent()) }
            ?.let { anchoredChip ->
                val anchoredUnlock = anchoredChip.isUnlockEvent()
                val ownerGeneration = popupGeneration
                val pageTarget =
                    if (popupVisible) {
                        requestedPopupPageId?.let { id -> chips.firstOrNull { it.chipId == id } }
                    } else null
                key(anchoredUnlock) {
                StatusBarPopup(
                    viewModel = withIslandLaunch(pageTarget ?: shownChip ?: anchoredChip),
                    isVisible = popupVisible,
                    chipIsCompanion =
                        !anchoredUnlock && anchoredChip.chipId == measuredCompanionChipId &&
                            anchoredChip.chipId != measuredMainChipId,
                    chipBoundsInScreen =
                        if (anchoredUnlock) popupOriginBounds
                        else if (state.useOriginalMotion && !popupVisible) {
                            (if (anchoredChip.chipId == measuredCompanionChipId) companionChipBounds
                            else mainChipBounds) ?: popupOriginBounds
                        } else popupOriginBounds,
                    canPage = !anchoredUnlock && !unlockHandoff && regularChips.size > 1,
                    pageDirection = lastDirection,
                    onPage = { direction -> selectRelative(direction) },
                    onHidden = {
                        if (popupGeneration == ownerGeneration && !popupVisible &&
                            latestShownChip == null && popupAnchorChip?.chipId == anchoredChip.chipId) {
                            popupGeneration++
                            popupAnchorChip = null
                            popupOriginBounds = null
                            pagedPopup = false
                            if (anchoredUnlock) {
                                requestedPopupPageId = null
                                mainChipBounds = null
                                companionChipBounds = null
                                measuredMainChipId = null
                                measuredCompanionChipId = null
                            }
                        }
                    },
                )
                }
            }

        // Remove every regular surface (including window glow) while the
        // unlock popup is active or closing. Recreate both slots together.
        if (unlockHandoff) return@Box
        if (selectedChip == null || (pagedPopup && (popupVisible || !state.useOriginalMotion))) return@Box

        LunarisBarPositionedContent(
            cutoutSpec,
            alignment,
            settings,
            hostLeft,
            reveal = shadeReveal.value,
            collapseBounds = displayCutout.cutoutBounds,
            contentAlpha = restoreReveal.value,
        ) {
            CompositionLocalProvider(LocalLunarisBarUnlockRestore provides restoringUnlock) {
            if (state.useOriginalMotion) {
                val threshold = with(LocalDensity.current) { 36.dp.toPx() }
                LunarisBarOriginalChips(
                    chips = regularChips,
                    selectedChip = selectedChip,
                    companionChip = companionChip,
                    companionOnRight = companionOnRight,
                    balanceCompanion = balanceCompanion,
                    diameter = companionDiameter,
                    collapseForShade = collapseForShade,
                    onGesture = { x, y ->
                        val gesture =
                            when {
                                abs(y) >= threshold && abs(y) > abs(x) ->
                                    if (y < 0f) "gesture_swipe_up" to "expand"
                                    else "gesture_swipe_down" to "notifications"
                                x <= -threshold -> "gesture_swipe_left" to "next_card"
                                x >= threshold -> "gesture_swipe_right" to "previous_card"
                                else -> null
                            }
                        if (gesture != null) {
                            val launchableChip = withIslandLaunch(selectedChip)
                            lunarisBarAction(
                                settings.text(gesture.first, gesture.second),
                                context,
                                launchableChip,
                                launchableChip.showPopup,
                                ::selectRelative,
                                ::selectCard,
                            )
                        }
                    },
                ) { chip, expansion, peek, onMainSizeChanged ->
                    LunarisBarChip(
                        viewModel = withIslandLaunch(chip),
                        pageCount = effectivePageCount,
                        cutoutSpec = cutoutSpec,
                        onTap = { if (chip.isPopupShown) chip.hidePopup() else chip.showPopup() },
                        onPage = ::selectRelative,
                        onCard = ::selectCard,
                        popupAttached = popupAnchorChip?.chipId == chip.chipId,
                        collapseForShade = collapseForShade,
                        shadeReveal = shadeReveal,
                        originalExpansion = expansion,
                        glowRole = if (chip.chipId == selectedChip.chipId) 1 else if (peek) 2 else 0,
                        originalHidden =
                            peek && !showCompanionChip && popupAnchorChip?.chipId != chip.chipId,
                        onMainSizeChanged = onMainSizeChanged,
                        onChipBoundsChanged = { bounds ->
                            if (!latestUnlockHandoff && chip.chipId in latestRegularIds && chip.chipId == selectedChip.chipId) {
                                measuredMainChipId = chip.chipId
                                mainChipBounds = bounds
                            } else if (!latestUnlockHandoff && chip.chipId in latestRegularIds && chip.chipId == companionChip?.chipId) {
                                measuredCompanionChipId = chip.chipId
                                companionChipBounds = bounds
                            }
                            publishIslandBounds()
                        },
                    )
                }
                return@CompositionLocalProvider
            }
            Row(
                modifier =
                    Modifier.graphicsLayer {
                        scaleX = switchScaleAnim.value * (1f + 0.12f * squish.value)
                        scaleY = switchScaleAnim.value * (1f - 0.10f * squish.value)
                    },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (showCompanion && companionChip != null) {
                    if (companionAtEnd) {
                        if (balanceCompanion) Spacer(modifier = Modifier.width(companionBalance))
                    } else if (!showCompanionChip) {
                        Spacer(modifier = Modifier.size(companionDiameter))
                        Spacer(modifier = Modifier.width(DynamicIslandCompanionGap))
                    } else {
                        LunarisBarChip(
                            viewModel = withIslandLaunch(companionChip),
                            collapseForShade = collapseForShade,
                            shadeReveal = shadeReveal,
                            popupAttached = popupAnchorChip?.chipId == companionChip.chipId,
                            pageCount = 1,
                            cutoutSpec = cutoutSpec,
                            companion = true,
                            onPage = ::selectRelative,
                            onCard = ::selectCard,
                            onTap = { companionChip.showPopup() },
                            onChipBoundsChanged = {
                                if (!latestUnlockHandoff && companionChip.chipId in latestRegularIds) {
                                    measuredCompanionChipId = companionChip.chipId
                                    companionChipBounds = it
                                    publishIslandBounds()
                                }
                            },
                        )
                        Spacer(modifier = Modifier.width(DynamicIslandCompanionGap))
                    }
                }

                AnimatedContent(
                    targetState = selectedChip.chipId,
                    modifier = Modifier.weight(1f, fill = false),
                    contentAlignment =
                        when (alignment) {
                            LunarisBarAlignment.LEFT -> AbsoluteAlignment.CenterLeft
                            LunarisBarAlignment.RIGHT -> AbsoluteAlignment.CenterRight
                            LunarisBarAlignment.CENTER -> Alignment.Center
                        },
                    transitionSpec = {
                        val isMediaTransition =
                            targetState != initialState &&
                                targetState == PopupChipId.MediaControl &&
                                mediaArrival
                        if (isMediaTransition) {
                            val duration =
                                if (settings.isReducedMotion) 0
                                else (500 / settings.animationSpeed.coerceAtLeast(0.1f)).toInt()
                            (scaleIn(
                                    initialScale = 0.88f,
                                    animationSpec = tween(duration, easing = FastOutSlowInEasing),
                                ) + fadeIn(animationSpec = tween((duration * 0.75f).toInt())))
                                .togetherWith(
                                    scaleOut(
                                        targetScale = 0.90f,
                                        animationSpec =
                                            tween(duration, easing = FastOutSlowInEasing),
                                    ) + fadeOut(animationSpec = tween((duration * 0.5f).toInt()))
                                )
                        } else if (targetState == initialState) {
                            fadeIn(
                                animationSpec =
                                    tween(
                                        if (settings.isReducedMotion) 0
                                        else (150 / settings.animationSpeed).toInt()
                                    )
                            ) togetherWith
                                fadeOut(
                                    animationSpec =
                                        tween(
                                            if (settings.isReducedMotion) 0
                                            else (150 / settings.animationSpeed).toInt()
                                        )
                                )
                        } else {
                            val slideDirection =
                                if (
                                    regularChips.indexOfFirst { it.chipId == targetState } >
                                        regularChips.indexOfFirst { it.chipId == initialState }
                                ) {
                                    1
                                } else {
                                    -1
                                }
                            (slideInHorizontally(
                                animationSpec =
                                    tween(
                                        if (settings.isReducedMotion) 0
                                        else (220 / settings.animationSpeed).toInt()
                                    ),
                                initialOffsetX = { fullWidth -> slideDirection * fullWidth / 2 },
                            ) +
                                fadeIn(
                                    animationSpec =
                                        tween(
                                            if (settings.isReducedMotion) 0
                                            else (180 / settings.animationSpeed).toInt()
                                        )
                                )) togetherWith
                                (slideOutHorizontally(
                                    animationSpec =
                                        tween(
                                            if (settings.isReducedMotion) 0
                                            else (200 / settings.animationSpeed).toInt()
                                        ),
                                    targetOffsetX = { fullWidth -> -slideDirection * fullWidth / 3 },
                                ) +
                                    fadeOut(
                                        animationSpec =
                                            tween(
                                                if (settings.isReducedMotion) 0
                                                else (140 / settings.animationSpeed).toInt()
                                            )
                                    ))
                        }
                    },
                    label = "dynamic_island_chip",
                ) { chipId ->
                    val chip = regularChips.firstOrNull { it.chipId == chipId } ?: return@AnimatedContent
                    val launchableChip = withIslandLaunch(chip)
                    val currentChip by rememberUpdatedState(launchableChip)
                    var dragAccumulator by remember(chipId, regularChips.size) { mutableFloatStateOf(0f) }
                    var verticalDragAccumulator by
                        remember(chipId, regularChips.size) { mutableFloatStateOf(0f) }
                    val dragOffset = remember(chipId, regularChips.size) { Animatable(0f) }
                    val thresholdPx = with(LocalDensity.current) { 36.dp.toPx() }
                    val maxFollowPx = with(LocalDensity.current) { 40.dp.toPx() }
                    val dragScope = rememberCoroutineScope()

                    LunarisBarChip(
                        viewModel = launchableChip,
                        glowRole = if (chipId == selectedChip.chipId) 1 else 0,
                        collapseForShade = collapseForShade,
                        shadeReveal = shadeReveal,
                        popupAttached = popupAnchorChip?.chipId == chip.chipId,
                        pageCount = effectivePageCount,
                        cutoutSpec = cutoutSpec,
                        onChipBoundsChanged = { bounds ->
                            if (!latestUnlockHandoff && chipId in latestRegularIds && chipId == selectedChip.chipId) {
                                measuredMainChipId = chipId
                                mainChipBounds = bounds
                                publishIslandBounds()
                            }
                        },
                        onPage = ::selectRelative,
                        onCard = ::selectCard,
                        modifier =
                            Modifier.graphicsLayer { translationX = dragOffset.value }
                                .pointerInput(regularChips.size, chip.chipId, settings, collapseForShade) {
                                    if (collapseForShade) return@pointerInput
                                    detectDragGestures(
                                        onDragEnd = {
                                            val switched =
                                                when {
                                                    abs(verticalDragAccumulator) >= thresholdPx &&
                                                        abs(verticalDragAccumulator) >
                                                            abs(dragAccumulator) -> {
                                                        lunarisBarAction(
                                                            settings.text(
                                                                if (verticalDragAccumulator < 0)
                                                                    "gesture_swipe_up"
                                                                else "gesture_swipe_down",
                                                                if (verticalDragAccumulator < 0)
                                                                    "expand"
                                                                else "notifications",
                                                            ),
                                                            context,
                                                            currentChip,
                                                            currentChip.showPopup,
                                                            ::selectRelative,
                                                            ::selectCard,
                                                        )
                                                        true
                                                    }
                                                    dragAccumulator <= -thresholdPx -> {
                                                        lunarisBarAction(
                                                            settings.text(
                                                                "gesture_swipe_left",
                                                                "next_card",
                                                            ),
                                                            context,
                                                            currentChip,
                                                            currentChip.showPopup,
                                                            ::selectRelative,
                                                            ::selectCard,
                                                        )
                                                        true
                                                    }
                                                    dragAccumulator >= thresholdPx -> {
                                                        lunarisBarAction(
                                                            settings.text(
                                                                "gesture_swipe_right",
                                                                "previous_card",
                                                            ),
                                                            context,
                                                            currentChip,
                                                            currentChip.showPopup,
                                                            ::selectRelative,
                                                            ::selectCard,
                                                        )
                                                        true
                                                    }
                                                    else -> false
                                                }
                                            dragAccumulator = 0f
                                            verticalDragAccumulator = 0f
                                            dragScope.launch {
                                                if (switched) {
                                                    dragOffset.snapTo(0f)
                                                } else {
                                                    dragOffset.animateTo(
                                                        targetValue = 0f,
                                                        animationSpec =
                                                            spring(
                                                                dampingRatio =
                                                                    Spring.DampingRatioMediumBouncy,
                                                                stiffness = Spring.StiffnessMedium,
                                                            ),
                                                    )
                                                }
                                            }
                                        },
                                        onDragCancel = {
                                            dragAccumulator = 0f
                                            verticalDragAccumulator = 0f
                                            dragScope.launch {
                                                dragOffset.animateTo(
                                                    targetValue = 0f,
                                                    animationSpec =
                                                        spring(
                                                            dampingRatio =
                                                                Spring.DampingRatioMediumBouncy,
                                                            stiffness = Spring.StiffnessMedium,
                                                        ),
                                                )
                                            }
                                        },
                                        onDrag = { change, dragAmount ->
                                            dragAccumulator += dragAmount.x
                                            verticalDragAccumulator += dragAmount.y
                                            val target =
                                                (dragAccumulator * 0.5f).coerceIn(
                                                    -maxFollowPx,
                                                    maxFollowPx,
                                                )
                                            dragScope.launch { dragOffset.snapTo(target) }
                                            if (
                                                abs(dragAccumulator) > 8f ||
                                                    abs(verticalDragAccumulator) > 8f
                                            ) {
                                                change.consume()
                                            }
                                        },
                                    )
                                },
                        onTap = { if (chip.isPopupShown) chip.hidePopup() else chip.showPopup() },
                    )
                }

                if (showCompanion && companionChip != null) {
                    if (companionAtEnd) {
                        Spacer(modifier = Modifier.width(DynamicIslandCompanionGap))
                        if (showCompanionChip) {
                            LunarisBarChip(
                                viewModel = withIslandLaunch(companionChip),
                                collapseForShade = collapseForShade,
                                shadeReveal = shadeReveal,
                                popupAttached = popupAnchorChip?.chipId == companionChip.chipId,
                                pageCount = 1,
                                cutoutSpec = cutoutSpec,
                                companion = true,
                                onPage = ::selectRelative,
                                onCard = ::selectCard,
                                onTap = { companionChip.showPopup() },
                                onChipBoundsChanged = {
                                    if (!latestUnlockHandoff && companionChip.chipId in latestRegularIds) {
                                        measuredCompanionChipId = companionChip.chipId
                                        companionChipBounds = it
                                        publishIslandBounds()
                                    }
                                },
                            )
                        } else {
                            Spacer(modifier = Modifier.size(companionDiameter))
                        }
                    } else if (balanceCompanion) {
                        Spacer(modifier = Modifier.width(companionBalance))
                    }
                }
            }
            }
        }
    }
}

@Composable
private fun LunarisBarPositionedContent(
    cutoutSpec: DynamicIslandCutoutSpec,
    alignment: LunarisBarAlignment,
    settings: LunarisBarSettings,
    hostLeft: Float,
    reveal: Float = 1f,
    collapseBounds: Rect? = null,
    contentAlpha: Float = 1f,
    content: @Composable () -> Unit,
) {
    var origin by remember { mutableStateOf(Offset.Zero) }
    Layout(
        content = content,
        modifier = Modifier.onGloballyPositioned { origin = it.positionInWindow() },
    ) { measurables, constraints ->
        val windowWidth =
            cutoutSpec.windowWidthPx.takeIf { it > 0 }?.toFloat() ?: constraints.maxWidth.toFloat()
        val camera = cutoutSpec.cutoutBounds
        val margin = (if (camera != null) 4.dp else 12.dp).toPx()
        val padding = (5.dp * settings.miniScale).toPx()
        val gap = cutoutSpec.embeddedGapWidth.toPx()
        val offset = settings.offsetX.dp.toPx()
        val edge =
            lunarisBarChipLeft(
                alignment,
                windowWidth,
                0f,
                camera?.center?.x,
                gap,
                padding,
                offset,
                margin,
            )
        val availableWidth =
            when (alignment) {
                    LunarisBarAlignment.LEFT -> windowWidth - margin - edge
                    LunarisBarAlignment.RIGHT -> edge - margin
                    LunarisBarAlignment.CENTER -> windowWidth - 2f * margin
                }
                .roundToInt()
                .coerceIn(1, constraints.maxWidth.coerceAtLeast(1))
        val placeable =
            measurables.single().measure(constraints.copy(minWidth = 0, maxWidth = availableWidth))
        val left =
            lunarisBarChipLeft(
                alignment,
                windowWidth,
                placeable.width.toFloat(),
                camera?.center?.x,
                gap,
                padding,
                offset,
                margin,
            )
        layout(constraints.maxWidth, placeable.height) {
            val expandedLeft = (left - hostLeft).roundToInt().toFloat()
            val expandedTop = settings.offsetY.dp.roundToPx().toFloat()
            val expanded =
                Rect(
                    expandedLeft,
                    expandedTop,
                    expandedLeft + placeable.width,
                    expandedTop + placeable.height,
                )
            val restDiameter = minOf(placeable.height.toFloat(), gap.coerceAtLeast(1f))
            val collapsed =
                collapseBounds?.takeUnless { it.isEmpty }?.translate(Offset(-origin.x, -origin.y))
                    ?: Rect(
                        expanded.center.x - restDiameter / 2f,
                        expanded.center.y - restDiameter / 2f,
                        expanded.center.x + restDiameter / 2f,
                        expanded.center.y + restDiameter / 2f,
                    )
            val frame = lerp(collapsed, expanded, reveal)
            val x = frame.left.roundToInt()
            val y = frame.top.roundToInt()
            placeable.placeWithLayer(x, y) {
                transformOrigin = TransformOrigin(0f, 0f)
                translationX = frame.left - x
                translationY = frame.top - y
                scaleX = frame.width / placeable.width.coerceAtLeast(1)
                scaleY = frame.height / placeable.height.coerceAtLeast(1)
                alpha = reveal * contentAlpha
            }
        }
    }
}

@Composable
private fun rememberLunarisBarMediaTransitionSquish(
    trigger: Int,
    settings: LunarisBarSettings,
): State<Float> {
    val squish = remember { Animatable(0f, visibilityThreshold = 0.005f) }
    var lastTrigger by remember { mutableIntStateOf(0) }
    val speed = settings.animationSpeed.coerceAtLeast(0.1f)
    LaunchedEffect(trigger, settings.isReducedMotion, speed, settings.bounce) {
        val shouldAnimate = trigger != 0 && trigger != lastTrigger
        lastTrigger = trigger
        if (!shouldAnimate || settings.isReducedMotion || !ValueAnimator.areAnimatorsEnabled()) {
            squish.snapTo(0f)
            return@LaunchedEffect
        }
        val rebound =
            when (settings.bounce) {
                0 -> 0f
                2 -> -0.5f
                else -> -1f / 3f
            }
        squish.animateTo(
            targetValue = 0f,
            animationSpec =
                keyframes {
                    durationMillis = (650 / speed).toInt()
                    0f at 0 using FastOutSlowInEasing
                    1f at (190 / speed).toInt() using FastOutSlowInEasing
                    rebound at (400 / speed).toInt() using FastOutSlowInEasing
                    0f at (650 / speed).toInt()
                },
        )
    }
    return squish.asState()
}
