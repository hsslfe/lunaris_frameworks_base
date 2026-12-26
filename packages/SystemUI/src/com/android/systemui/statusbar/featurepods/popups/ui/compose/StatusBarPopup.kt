/*
 * Copyright (C) 2024 The Android Open Source Project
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

import android.content.Context
import android.view.ViewTreeObserver
import android.view.WindowManager
import com.android.systemui.axdynamicbar.ui.compose.SwipePageTransition
import com.android.systemui.axdynamicbar.ui.compose.LocalSwipePageOpacity
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.android.systemui.Dependency
import com.android.systemui.keyguard.WakefulnessLifecycle
import com.android.systemui.res.R
import com.android.systemui.statusbar.featurepods.flashlight.ui.compose.FlashlightPopup
import com.android.systemui.statusbar.featurepods.info.ui.compose.InfoPopup
import com.android.systemui.statusbar.featurepods.media.ui.compose.LyricsCard
import com.android.systemui.statusbar.featurepods.media.ui.compose.MediaControlPopup
import com.android.systemui.statusbar.featurepods.media.ui.compose.RedesignedMediaPopup
import com.android.systemui.statusbar.featurepods.popups.ui.model.PopupChipId
import com.android.systemui.statusbar.featurepods.popups.ui.model.PopupChipModel
import com.android.systemui.statusbar.featurepods.popups.ui.model.PopupContentModel
import com.android.systemui.statusbar.featurepods.popups.ui.model.SystemEventKind
import com.android.systemui.statusbar.featurepods.popups.ui.model.isConnectPopup
import com.android.systemui.statusbar.featurepods.popups.ui.model.isNotificationPopup
import kotlinx.coroutines.launch

// Soft Glide: a smooth release into a damped spring. Both layers sample this
// same phase, including the small overshoot. Only opacity saturates at one.
internal fun glideFade(progress: Float): Float {
    val x = ((progress - 0.022f) / 0.94f).coerceIn(0f, 1f)
    return x * x * (3f - 2f * x)
}

private val ExpandedPageExitEasing = Easing { it * it * (3f - 2f * it) }
private val ExpandedPageEnterEasing = Easing { fraction ->
    if (fraction == 0f || fraction == 1f) fraction else {
        val t = fraction * (0.045 + 8.4 / 14.2)
        val u = 14.2 * (t - 0.045 * (1.0 - kotlin.math.exp(-t / 0.045)))
        val q = kotlin.math.sqrt(1.0 - 0.88 * 0.88)
        (1.0 - kotlin.math.exp(-0.88 * u) *
            (kotlin.math.cos(q * u) + 0.88 / q * kotlin.math.sin(q * u))).toFloat()
    }
}

private fun glideScale(phase: Float) = 1f - (1f - 413f / 526f) * (1f - phase)

/** Displays an island card that grows from, and returns to, the tapped capsule. */
@Composable
fun StatusBarPopup(
    viewModel: PopupChipModel.Shown,
    isVisible: Boolean,
    chipBoundsInScreen: Rect? = null,
    canPage: Boolean = false,
    pageDirection: Int = 1,
    onPage: (Int) -> Unit = {},
    onHidden: () -> Unit = {},
    chipIsCompanion: Boolean = false,
    stackedChips: List<PopupChipModel.Shown> = emptyList(),
    isMediaAvailable: Boolean = false,
    isInterrupted: Boolean = false,
    mainSlotBounds: () -> Rect? = { chipBoundsInScreen },
) {
    val settings = LocalLunarisBarState.current.settings
    if ((viewModel.popupContent as? PopupContentModel.SystemEvent)?.kind == SystemEventKind.Unlock) {
        // The host retains the popup for its exit spring. Sleep can suspend that spring
        // and resume a stale window on top of the next lockscreen. Dispose its composition
        // instead, including when the popup was already closing at sleep entry.
        val request = viewModel.autoPopupRequest
        val lifecycle = remember { Dependency.get(WakefulnessLifecycle::class.java) }
        var expired by remember(request) { mutableStateOf(false) }
        DisposableEffect(lifecycle, request) {
            val observer = object : WakefulnessLifecycle.Observer {
                override fun onStartedGoingToSleep() {
                    expired = true
                }
            }
            lifecycle.addObserver(observer)
            if (lifecycle.wakefulness == WakefulnessLifecycle.WAKEFULNESS_GOING_TO_SLEEP ||
                lifecycle.wakefulness == WakefulnessLifecycle.WAKEFULNESS_ASLEEP
            ) {
                expired = true
            }
            onDispose { lifecycle.removeObserver(observer) }
        }
        if (expired) {
            LaunchedEffect(request, isVisible) {
                if (isVisible) viewModel.hidePopup() else onHidden()
            }
            return
        }
    }
    val density = LocalDensity.current.density
    val pageSizes = remember(density) { mutableMapOf<PopupChipId, IntSize>() }
    val instant = settings.isReducedMotion || !isVisible || viewModel.popupContent.isNotificationPopup
    val fadeOutMillis = if (instant) 0 else (255 / settings.animationSpeed).toInt().coerceIn(1, 600)
    val fadeInMillis = if (instant) 0 else (637 / settings.animationSpeed).toInt().coerceIn(1, 1300)
    val duration = fadeOutMillis + fadeInMillis
    SwipePageTransition(
        target = viewModel,
        pageKey = viewModel.chipId,
        travel = { 0.dp },
        direction = { _, _ -> if (pageDirection >= 0) 1 else -1 },
        durationMillis = duration,
        fadeOutMillis = fadeOutMillis,
        fadeInMillis = fadeInMillis,
        exitEasing = ExpandedPageExitEasing,
        enterEasing = ExpandedPageEnterEasing,
        retargetFromCurrent = true,
        preserveExitDuration = false,
        measuredDuration = { model, entering ->
            pageSizes[model.chipId]?.let { size ->
                // Match the short and tall reference cards without classifying activities.
                val aspect = size.height.toFloat() / size.width.coerceAtLeast(1)
                val height = ((aspect * 526f - 102f) / 288f).coerceIn(0f, 1f)
                val speed = (1.13f - 0.13f * height) * settings.animationSpeed
                val millis = if (entering) 45f + 8400f / 14.2f else 255f
                (millis / speed).toInt().coerceIn(1, 1300)
            }
        },
    ) { page, _ ->
        ActivityBarTheme(page) {
            LunarisBarPopupWindow(
                viewModel, page, pageSizes, pageDirection, fadeOutMillis, isVisible, chipBoundsInScreen, canPage, onPage, onHidden, chipIsCompanion, stackedChips,
                isMediaAvailable, isInterrupted, mainSlotBounds,
            )
        }
    }
}

@Composable
private fun LunarisBarPopupWindow(
    viewModel: PopupChipModel.Shown,
    page: PopupChipModel.Shown,
    pageSizes: MutableMap<PopupChipId, IntSize>,
    pageDirection: Int,
    fadeOutMillis: Int,
    isVisible: Boolean,
    chipBoundsInScreen: Rect?,
    canPage: Boolean,
    onPage: (Int) -> Unit,
    onHidden: () -> Unit,
    chipIsCompanion: Boolean,
    stackedChips: List<PopupChipModel.Shown>,
    isMediaAvailable: Boolean,
    isInterrupted: Boolean,
    mainSlotBounds: () -> Rect?,
) {
    val density = LocalDensity.current
    val settings = LocalLunarisBarState.current.settings
    val notification = viewModel.popupContent.isNotificationPopup
    val pageOpacity = LocalSwipePageOpacity.current
    val unlock =
        (viewModel.popupContent as? PopupContentModel.SystemEvent)?.kind == SystemEventKind.Unlock
    val connect = page.popupContent.isConnectPopup
    val passive = notification || connect
    val stackedMode =
        settings.isStackedCompact && !passive && !unlock && stackedChips.isNotEmpty()
    var notificationReplyExpanded by remember(viewModel.chipId, stackedMode) { mutableStateOf(false) }
    val currentPassive by rememberUpdatedState(passive)
    val currentChipId by rememberUpdatedState(viewModel.chipId)
    val topInsetPx =
        with(density) {
            dimensionResource(R.dimen.status_bar_height).roundToPx() + 8.dp.roundToPx()
        }
    val currentHidePopup by rememberUpdatedState(viewModel.hidePopup)
    // Swipe squish is gesture-driven, not tied to page changes or metadata refreshes.
    // Keeping the release animator in the popup host makes rapid reversals interruptible.
    val swipeSettle = remember { Animatable(0f) }
    val swipeSettings by rememberUpdatedState(settings)
    var swipeCompression by remember { mutableFloatStateOf(0f) }
    var swipeDragging by remember { mutableStateOf(false) }
    var swipeSettleJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val detached =
        rememberLunarisBarPopupDetached(
            // Switching window hosts on the first media swipe replays the opening animation.
            detachOnOpen = !passive && (canPage || isMediaAvailable),
            isMediaShown = viewModel.chipId == PopupChipId.MediaControl,
        )
    LunarisBarPopupHost(
        detached = detached,
        popupPositionProvider =
            remember {
                object : PopupPositionProvider {
                    override fun calculatePosition(
                        anchorBounds: IntRect,
                        windowSize: IntSize,
                        layoutDirection: LayoutDirection,
                        popupContentSize: IntSize,
                    ) = IntOffset.Zero
                }
            },
        windowFlags =
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                if (passive) {
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                        if (notificationReplyExpanded) 0
                        else WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                } else {
                    WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                        if (notificationReplyExpanded) 0
                        else WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
                },
        dismissible = !passive,
        onDismissRequest = { currentHidePopup() },
    ) {
        val popupView = LocalView.current
        DisposableEffect(popupView, passive) {
            val windowView = popupView.rootView
            val params = windowView.layoutParams as? WindowManager.LayoutParams
            val trustedOverlayFlag = WindowManager.LayoutParams.PRIVATE_FLAG_TRUSTED_OVERLAY
            val originalTrustedOverlay = (params?.privateFlags ?: 0) and trustedOverlayFlag
            val manager =
                windowView.context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            if (!detached && params != null && windowView.isAttachedToWindow) {
                params.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                params.setFitInsetsTypes(0)
                params.windowAnimations = 0
                if (passive) {
                    params.privateFlags = params.privateFlags or trustedOverlayFlag
                }
                manager.updateViewLayout(windowView, params)
            }
            val observer = popupView.viewTreeObserver
            val listener =
                ViewTreeObserver.OnWindowFocusChangeListener { hasFocus ->
                    if (!hasFocus && !currentPassive) currentHidePopup()
                }
            observer.addOnWindowFocusChangeListener(listener)
            onDispose {
                if (observer.isAlive) observer.removeOnWindowFocusChangeListener(listener)
                if (!detached && passive && params != null && windowView.isAttachedToWindow) {
                    params.privateFlags =
                        (params.privateFlags and trustedOverlayFlag.inv()) or originalTrustedOverlay
                    manager.updateViewLayout(windowView, params)
                }
            }
        }
        if (connect) {
            val connectChip = remember { arrayOf(page) }
            if (page.autoPopupRequest != null) connectChip[0] = page
            key(connectChip[0].autoPopupRequest) {
                LunarisBarConnectPopup(
                    content = connectChip[0].popupContent as PopupContentModel.SystemEvent,
                    isVisible = isVisible,
                    isInterrupted = isInterrupted,
                    mainSlotBounds = mainSlotBounds,
                    topInsetPx = topInsetPx,
                    onDismissRequest = { currentHidePopup() },
                    onHidden = onHidden,
                )
            }
            return@LunarisBarPopupHost
        }
        if (stackedMode) {
            LunarisBarStackedPopupMotion(
                chips = stackedChips,
                anchorChipId = viewModel.chipId,
                isVisible = isVisible,
                chipBoundsInScreen = chipBoundsInScreen,
                topInsetPx = topInsetPx,
                onDismissRequest = { currentHidePopup() },
                onHidden = onHidden,
                onReplyInputExpanded = { chipId, expanded ->
                    notificationReplyExpanded = expanded
                    stackedChips
                        .firstOrNull { it.chipId == chipId }
                        ?.onNotificationPopupReplyChanged
                        ?.invoke(expanded)
                },
            )
            return@LunarisBarPopupHost
        }
        val currentDismissNotification by rememberUpdatedState(viewModel.dismissNotification)
        val dismissNotification: () -> Unit = {
            currentHidePopup()
            currentDismissNotification?.invoke()
        }
        // Carry the whole surface through the small lateral handoff. Both legs
        // meet at zero displacement, so direction changes cannot split the rim.
        Box(Modifier.graphicsLayer {
            val progress = pageOpacity().coerceIn(0f, 1f)
            val sign = if (pageDirection >= 0) 1f else -1f
            val leg = if (page.chipId == viewModel.chipId) 0.8f else -1f
            translationX = sign * leg * 4.dp.toPx() * 4f * progress * (1f - progress)
        }, propagateMinConstraints = true) {
            LunarisBarPopupMotion(
                isVisible = isVisible,
                chipBoundsInScreen = chipBoundsInScreen,
                topInsetPx = topInsetPx,
                onDismissRequest = { currentHidePopup() },
                onHidden = onHidden,
                allowOutsideInteraction = notification,
                notificationChipId = viewModel.chipId.takeIf { notification },
                chipId = page.chipId,
                popupContent = page.popupContent,
                compactOrigin = chipIsCompanion,
                onNotificationSwipeDismiss = dismissNotification,
                onNotificationTouchChanged = viewModel.onNotificationPopupTouchChanged,
                pageScale = {
                    if (isVisible && !notification && !settings.isReducedMotion) {
                        val amount = if (swipeDragging) swipeCompression else swipeSettle.value
                        // Drive both layers from the same interruptible page clock.
                        val phase = pageOpacity()
                        glideScale(phase) - 0.055f * amount.coerceIn(-0.16f, 1f) * phase
                    } else 1f
                },
                fastEnter = unlock,
                useRedesignedMediaBackground =
                    !settings.isStackedCompact &&
                        !LocalLunarisBarState.current.useMorphMotion &&
                        LocalLunarisBarState.current.alternativeMedia &&
                        (page.popupContent as? PopupContentModel.Media)?.useRedesignedMedia ==
                            true,
                secondaryContent = {
                    if (!settings.isStackedCompact) {
                        val media = page.popupContent as? PopupContentModel.Media
                        if (
                            media != null &&
                                (!media.model.lyrics.isNullOrBlank() ||
                                    !media.model.syncedLyrics.isNullOrBlank())
                        ) {
                            Box(Modifier.graphicsLayer {
                                val progress = pageOpacity()
                                alpha = glideFade(progress)
                                scaleX = glideScale(progress)
                                scaleY = scaleX
                            }) {
                                LyricsCard(model = media.model, useRedesignedMedia = false)
                            }
                        }
                    }
                },
            ) {
                val pagerScope = rememberCoroutineScope()
                var pageAccumulator by remember { mutableFloatStateOf(0f) }
                val dismissLabel = stringResource(R.string.lunaris_bar_swipe_dismiss)
                val pageThresholdPx = with(density) { 56.dp.toPx() }
                val currentOnPage by rememberUpdatedState(onPage)

                fun settleSwipeSquish(committed: Boolean) {
                    if (!swipeDragging) return
                    val compression = swipeCompression
                    swipeSettleJob?.cancel()
                    swipeSettleJob =
                        pagerScope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                            swipeSettle.snapTo(compression)
                            swipeDragging = false
                            val bounce = swipeSettings.bounce
                            val elastic = committed && bounce != 0
                            val speed = swipeSettings.animationSpeed
                            val damping = when {
                                !elastic -> Spring.DampingRatioNoBouncy
                        bounce == 2 -> 0.66f
                        else -> 0.78f
                            }
                            // A lower natural frequency makes the rebound relaxed rather
                            // than a sharp kick. One continuous spring handles both the
                            // release and settling, with no timed second scale animation.
                            swipeSettle.animateTo(
                                targetValue = 0f,
                                animationSpec = spring(
                                    dampingRatio = damping,
                                    stiffness = (if (elastic) 120f else 180f) * speed * speed,
                                    visibilityThreshold = 0.008f,
                                ),
                            )
                        }
                }

                Box(modifier = Modifier.wrapContentSize()) {
                    Box(
                        modifier =
                            Modifier.then(
                                    if (!notification && canPage) {
                                        Modifier.pointerInput(
                                            notification,
                                            canPage,
                                            settings.isReducedMotion,
                                        ) {
                                            var initialCompression = 0f
                                            detectHorizontalDragGestures(
                                                onDragStart = {
                                                    pageAccumulator = 0f
                                                    if (!notification && !settings.isReducedMotion) {
                                                        // Sample the currently displayed scale before
                                                        // interrupting a pending or running release.
                                                        initialCompression =
                                                            if (swipeDragging) swipeCompression
                                                            else swipeSettle.value
                                                        swipeSettleJob?.cancel()
                                                        swipeCompression = initialCompression
                                                        swipeDragging = true
                                                    }
                                                },
                                                onDragEnd = {
                                                    val direction =
                                                        when {
                                                            pageAccumulator <= -pageThresholdPx -> 1
                                                            pageAccumulator >= pageThresholdPx -> -1
                                                            else -> 0
                                                        }
                                                    pageAccumulator = 0f
                                                    settleSwipeSquish(committed = direction != 0)
                                                    if (direction != 0) currentOnPage(direction)
                                                },
                                                onDragCancel = {
                                                    pageAccumulator = 0f
                                                    settleSwipeSquish(committed = false)
                                                },
                                                onHorizontalDrag = { change, dragAmount ->
                                                    pageAccumulator += dragAmount
                                                    if (swipeDragging) {
                                                        val distance = kotlin.math.abs(pageAccumulator)
                                                        val fraction = distance / (distance + pageThresholdPx)
                                                        swipeCompression = initialCompression +
                                                            (1f - initialCompression) * fraction
                                                    }
                                                    change.consume()
                                                },
                                            )
                                        }
                                    } else {
                                        Modifier
                                    }
                                )
                                .then(
                                    if (notification)
                                        Modifier.semantics {
                                            stateDescription = dismissLabel
                                            dismiss {
                                                dismissNotification()
                                                true
                                            }
                                        }
                                    else Modifier
                                )
                    ) {
                        // Measure the incoming player offscreen. A single phase controls
                        // the visible card and its outline, even if the gesture reverses.
                        val preparingMusic =
                            isVisible && fadeOutMillis > 0 && viewModel.chipId != page.chipId &&
                                viewModel.popupContent is PopupContentModel.Media
                        SubcomposeLayout { constraints ->
                            fun measurePage(model: PopupChipModel.Shown) =
                                subcompose(model.chipId) {
                                    Box(propagateMinConstraints = true) {
                                        key(model.chipId) {
                                            CompositionLocalProvider(
                                                LocalLunarisBarMorphChipId provides model.chipId
                                            ) {
                                                // An outgoing page must dismiss the current popup owner.
                                                IslandPopupContent(model, { currentHidePopup() }) { expanded ->
                                                    if (model.chipId == currentChipId)
                                                        notificationReplyExpanded = expanded
                                                    model.onNotificationPopupReplyChanged(expanded)
                                                }
                                            }
                                        }
                                    }
                                }.single().measure(constraints).also {
                                    if (it.width > 0 && it.height > 0) {
                                        pageSizes[model.chipId] = IntSize(it.width, it.height)
                                    }
                                }

                            val visible = measurePage(page)
                            if (preparingMusic) measurePage(viewModel)
                            val phase = pageOpacity()
                            val fullHeight = visible.height
                            // Remove the outer scale from the requested viewport height.
                            // The inner layer only fits the remaining aspect-ratio change.
                            val capsule = minOf(fullHeight.toFloat(), visible.width * (86f / 526f))
                            val visualHeight = capsule + (fullHeight - capsule) * phase
                            val h = if (phase == 1f) fullHeight else
                                (visualHeight / glideScale(phase) + 0.5f).toInt()
                                    .coerceIn(constraints.minHeight, constraints.maxHeight)
                            val fit = minOf(1f, h.toFloat() / fullHeight.coerceAtLeast(1))
                            layout(visible.width, h) {
                                visible.placeWithLayer(0, (h - fullHeight) / 2) {
                                    scaleX = fit
                                    scaleY = fit
                                    alpha = glideFade(phase)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Renders the per-feature card for [viewModel]; the swipe pager slides between these. */
@Composable
private fun IslandPopupContent(
    viewModel: PopupChipModel.Shown,
    onDismiss: () -> Unit = viewModel.hidePopup,
    onReplyInputExpanded: (Boolean) -> Unit = {},
) {
    if (LocalLunarisBarState.current.settings.isStackedCompact) {
        LunarisBarCompactPopupContent(
            viewModel = viewModel,
            onDismiss = onDismiss,
            onReplyInputExpanded = onReplyInputExpanded,
        )
        return
    }
    when (val popupContent = viewModel.popupContent) {
        is PopupContentModel.Utility ->
            LunarisBarUtilityCard(popupContent.card, onDismiss)
        is PopupContentModel.Media -> {
            val model = popupContent.model
            val seekBarStyle = popupContent.seekBarStyle
            if (LocalLunarisBarState.current.useMorphMotion) {
                LunarisBarCompactMediaPopup(
                    model = model,
                    seekBarStyle = seekBarStyle,
                    onDismiss = onDismiss,
                    morph = true,
                )
            } else if (!LocalLunarisBarState.current.alternativeMedia) {
                LunarisBarMediaPopup(model = model, seekBarStyle = seekBarStyle)
            } else if (popupContent.useRedesignedMedia) {
                RedesignedMediaPopup(model = model, seekBarStyle = seekBarStyle)
            } else {
                MediaControlPopup(model = model, seekBarStyle = seekBarStyle)
            }
        }
        is PopupContentModel.ScreenRecord -> LunarisBarScreenRecordPopup(model = popupContent.model)
        is PopupContentModel.LiveScore -> LunarisBarLiveScorePopup(model = popupContent.model)
        is PopupContentModel.Flashlight -> {
            if (LocalLunarisBarState.current.alternativeFlashlight) {
                FlashlightPopup(
                    model = popupContent.model,
                    hapticsViewModelFactory = popupContent.hapticsViewModelFactory,
                    modifier =
                        if (LocalLunarisBarState.current.settings.isFullWidth)
                            Modifier.fillMaxWidth()
                        else Modifier,
                )
            } else {
                LunarisBarFlashlightPopup(model = popupContent.model)
            }
        }
        is PopupContentModel.Info -> InfoPopup(popupContent, onDismiss = onDismiss)
        is PopupContentModel.Stopwatch -> LunarisBarStopwatchPopup(model = popupContent.model)
        is PopupContentModel.Alarm -> LunarisBarAlarmPopup(model = popupContent.model)
        is PopupContentModel.SystemEvent ->
            SystemEventPopup(
                model = popupContent,
                onDismiss = onDismiss,
                onReplyInputExpanded = onReplyInputExpanded,
                onDismissNotification = {
                    onDismiss()
                    viewModel.dismissNotification?.invoke()
                },
            )
        PopupContentModel.None -> LunarisBarPrivacyPopup(viewModel)
    }
}
