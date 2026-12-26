/*
 * Copyright (C) 2026 Lunaris AOSP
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

package com.android.systemui.axdynamicbar.ui

import com.android.systemui.axdynamicbar.domain.AxDynamicBarSettings
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.android.systemui.axdynamicbar.domain.AxDynamicBarInteractor
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.dagger.qualifiers.Main
import com.android.systemui.islandevents.model.IslandEvent
import java.util.concurrent.CopyOnWriteArraySet
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn

fun IslandEvent.hasAssociatedLockscreenNotification(): Boolean = when (this) {
    is IslandEvent.Media,
    is IslandEvent.Notification,
    is IslandEvent.Call,
    is IslandEvent.AudioRecording,
    is IslandEvent.Timer,
    is IslandEvent.Stopwatch,
    is IslandEvent.Alarm,
    is IslandEvent.PromotedOngoing,
    is IslandEvent.Sports,
    is IslandEvent.NowPlaying,
    is IslandEvent.AospChip -> true

    is IslandEvent.Torch,
    is IslandEvent.Bluetooth,
    is IslandEvent.Hotspot,
    is IslandEvent.Vpn,
    is IslandEvent.Clipboard,
    is IslandEvent.RingerMode,
    is IslandEvent.DoNotDisturb,
    is IslandEvent.Charging,
    is IslandEvent.BiometricUnlock,
    is IslandEvent.AppSwitch,
    is IslandEvent.KeyguardIndication -> false
}

@SysUISingleton
class AxDynamicBarColorOsController
@Inject
constructor(
    @Application applicationScope: CoroutineScope,
    @Main private val mainHandler: Handler,
    private val interactor: AxDynamicBarInteractor,
    private val keyguardExpansion: AxDynamicBarKeyguardExpansion,
) {
    fun interface Listener {
        fun onColorOsStateChanged(
            active: Boolean,
            revealed: Boolean,
            hideNotificationsOnly: Boolean,
        )
    }

    fun interface RevealContentSource {
        fun hasRevealableContent(): Boolean
    }

    private val pillAnchorRect = RectF()
    private val anchorLock = Any()

    val isModeActive: StateFlow<Boolean> =
        combine(
            interactor.settings.isKeyguardEnabled,
            interactor.settings.isKeyguardColorOsStyleEnabled,
            interactor.settings.nowBarAppearance,
        ) { keyguardEnabled, colorOsEnabled, nowBar ->
            AxDynamicBarSettings.resolveKeyguardColorOsMode(keyguardEnabled, colorOsEnabled, nowBar)
        }
            .distinctUntilChanged()
            .stateIn(applicationScope, SharingStarted.Eagerly, false)

    val isHideNotificationsWithoutColorOsActive: StateFlow<Boolean> =
        combine(
            interactor.settings.isKeyguardEnabled,
            interactor.settings.isKeyguardColorOsStyleEnabled,
            interactor.settings.keyguardDisabledEventTypes,
        ) { keyguardEnabled, colorOsEnabled, disabledTypes ->
            keyguardEnabled && !colorOsEnabled && "notification" !in disabledTypes
        }
            .distinctUntilChanged()
            .stateIn(applicationScope, SharingStarted.Eagerly, false)

    private val _isRevealed = MutableStateFlow(false)
    // Request state is private; the pill follows the same effective state as the native stack.
    private var pendingRevealDeadline = 0L
    private var emptyCheckScheduled = false
    private val retryReveal = Runnable { tryCommitReveal() }
    private val verifyEmptyReveal = Runnable {
        emptyCheckScheduled = false
        if (_isRevealed.value && !hasNativeRevealContent()) collapse()
    }

    private val hasRevealableEvents: StateFlow<Boolean> =
        combine(
            interactor.uiState,
            interactor.settings.isKeyguardMusicPillEnabled,
            interactor.settings.nowBarAppearance,
        ) { state, musicPillEnabled, nowBar ->
            !state.manuallyHidden &&
                state.events.any { event ->
                    event.hasAssociatedLockscreenNotification() &&
                        (event !is IslandEvent.Media || if (nowBar.enabled) nowBar.music else musicPillEnabled)
                }
        }
            .distinctUntilChanged()
            .stateIn(applicationScope, SharingStarted.Eagerly, false)

    private val hasRevealablePill: StateFlow<Boolean> =
        combine(
            interactor.uiState.map { it.shouldShow }.distinctUntilChanged(),
            hasRevealableEvents,
        ) { shouldShow, hasEvents ->
            shouldShow && hasEvents
        }
            .distinctUntilChanged()
            .stateIn(applicationScope, SharingStarted.Eagerly, false)

    private val shadeClosedForNotifications: Flow<Boolean> =
        combine(
            interactor.qsExpansion.map { it > 0f }.distinctUntilChanged(),
            interactor.isPanelExpanded,
        ) { qsOpen, panelExpanded ->
            !qsOpen && !panelExpanded
        }
            .distinctUntilChanged()

    private val isHidingNotificationsOnly: StateFlow<Boolean> =
        combine(
            isHideNotificationsWithoutColorOsActive,
            interactor.isOnKeyguard,
            shadeClosedForNotifications,
        ) { modeActive, onKg, closed ->
            modeActive && onKg && closed
        }
            .distinctUntilChanged()
            .stateIn(applicationScope, SharingStarted.Eagerly, false)

    private val stackGatingState: StateFlow<Triple<Boolean, Boolean, Boolean>> = run {
        val lockscreenOrAod =
            combine(isModeActive, interactor.isOnKeyguard, interactor.isKeyguardFadingAway,
                interactor.isDozing) { modeActive, onKeyguard, fading, dozing ->
                modeActive && (onKeyguard || fading || dozing)
            }
        val shadeClosed =
            combine(
                interactor.qsExpansion.map { it > 0f }.distinctUntilChanged(),
                interactor.isPanelExpanded,
                interactor.isBouncerShowing,
                legacyNotificationShadeDragging,
            ) { qsOpen, panelExpanded, bouncer, notificationShadeDragging ->
                // The legacy panel callback also reports direct QS expansion.
                // Keep the native stack tucked (and its dynamic clock stable)
                // until the actual notification shade is requested.
                if (notificationShadeDragging != null) {
                    !notificationShadeDragging || bouncer
                } else {
                    !qsOpen && (!panelExpanded || bouncer)
                }
            }
        val presentation =
            combine(_isRevealed, keyguardExpansion.isExpanded, interactor.isBouncerShowing) {
                revealed, activityExpanded, bouncer ->
                Triple(revealed, activityExpanded, bouncer)
            }
        val hasRevealAnchor = combine(interactor.uiState, interactor.settings.nowBarAppearance,
            hasRevealableEvents, legacyNotificationShadeDragging) { state, nowBar, hasEvents, legacyDrag ->
            // The event list is already filtered for lockscreen/Now Bar
            // eligibility. The chip visibility itself is transient during QS.
            hasEvents || (nowBar.enabled && nowBar.colorOsSwipeUp &&
                (state.shouldShow || legacyDrag != null) &&
                !state.manuallyHidden && state.topEvent != null)
        }.distinctUntilChanged()
        combine(lockscreenOrAod, shadeClosed, hasRevealAnchor, presentation, isHidingNotificationsOnly) {
            onKg, closed, hasEvents, (revealed, activityExpanded, bouncer), hideNotifsOnly ->
            // The notification pipeline and the pill can attach on different frames.
            // Keep rows hidden while the ColorOS anchor is still being resolved.
            val active = onKg && closed && (hasEvents || revealed || activityExpanded || bouncer)
            val hideRows = !active && (hideNotifsOnly || (onKg && closed))
            Triple(active, active && revealed && !activityExpanded && !bouncer, hideRows)
        }
            .distinctUntilChanged()
            .stateIn(applicationScope, SharingStarted.Eagerly, Triple(false, false, false))
    }

    val isRevealed: StateFlow<Boolean> =
        stackGatingState.map { it.second }.distinctUntilChanged()
            .stateIn(applicationScope, SharingStarted.Eagerly, false)

    /**
     * Keep the dynamic clock in sync with the native notification stack, not with the
     * activity card's expansion. A regular tap opens a separate card without revealing
     * notifications; releasing clock suppression at that point would select the small
     * clock behind the card and flash it during collapse.
     */
    val isHidingClockMedia: StateFlow<Boolean> =
        // Entering PIN keeps the stack tucked. A second bouncer emission here used
        // to select the notification clock while the original face was fading out.
        stackGatingState.map { (active, revealed) -> active && !revealed }
            .distinctUntilChanged()
            .stateIn(applicationScope, SharingStarted.Eagerly, false)

    /**
     * True while lockscreen notifications are hidden for the Dynamic Bar pill (either tucked
     * behind the ColorOS pill or suppressed when ColorOS animation is off).
     */
    val isHidingClockNotifications: StateFlow<Boolean> =
        combine(
            isHidingClockMedia,
            isHidingNotificationsOnly,
        ) { hidingColorOs, hidingNotifsOnly ->
            hidingColorOs || hidingNotifsOnly
        }
            .distinctUntilChanged()
            .stateIn(applicationScope, SharingStarted.Eagerly, false)
    private data class DimState(
        val eligible: Boolean = false,
        val revealed: Boolean = false,
        val amount: Float = 0f,
    )

    // Independent of standard keyguard scrims and notification/media blur.
    private val dimState: StateFlow<DimState> = run {
        val awakeKeyguard = combine(
            interactor.isOnKeyguard,
            interactor.isDozing,
            interactor.dozeAmount.map { it > 0f }.distinctUntilChanged(),
            interactor.isBouncerShowing,
            interactor.isDreaming,
        ) { onKeyguard, dozing, inDozeTransition, bouncer, dreaming ->
            onKeyguard && !dozing && !inDozeTransition && !bouncer && !dreaming
        }
        // Use the same wallpaper-only layer, but independent settings and triggers.
        // A regular Now Bar tap must not depend on the ColorOS gesture being enabled.
        val nowBarDim = combine(
            keyguardExpansion.isExpanded,
            interactor.settings.nowBarAppearance.map {
                (it.enabled && it.expandedWallpaperDim) to it.expandedWallpaperDimAmount
            }.distinctUntilChanged(),
            interactor.qsExpansion.map { it > 0f }.distinctUntilChanged(),
            interactor.isPanelExpanded,
            keyguardExpansion.isNowBarMediaPanel,
        ) { expanded, (enabled, amount), qsOpen, panelExpanded, mediaPanel ->
            Triple(expanded, enabled && !mediaPanel && !qsOpen && !panelExpanded, amount)
        }.distinctUntilChanged()
        combine(
            stackGatingState,
            awakeKeyguard,
            interactor.settings.keyguardColorOsDim,
            nowBarDim,
            interactor.isKeyguardFadingAway,
        ) { (active, revealed), awake, (enabled, amount), (expanded, nowBarEnabled, nowBarAmount), fadingAway ->
            if (!awake || fadingAway) {
                DimState()
            } else if (expanded) {
                // Never layer two dim effects or use the ColorOS amount for activity panels.
                DimState(nowBarEnabled, nowBarEnabled, if (nowBarEnabled) nowBarAmount / 100f else 0f)
            } else if (active && enabled) {
                DimState(true, revealed, amount / 100f)
            } else {
                // Remain eligible while the pill is collapsed so the normal exit can fade.
                DimState(nowBarEnabled, false, if (nowBarEnabled) nowBarAmount / 100f else 0f)
            }
        }.distinctUntilChanged()
            .stateIn(applicationScope, SharingStarted.Eagerly, DimState())
    }

    init {
        INSTANCE = this
        notifyListeners()

        combine(
            isModeActive,
            interactor.isOnKeyguard,
            interactor.isDozing,
            interactor.dozeAmount.map { it > 0f }.distinctUntilChanged(),
            interactor.isBouncerShowing,
        ) { modeActive, onKeyguard, dozing, dozeAmt, bouncer ->
            modeActive && onKeyguard && !dozing && !dozeAmt && !bouncer
        }
        .combine(interactor.isKeyguardFadingAway) { awake, fading -> awake && !fading }
        .distinctUntilChanged()
            .onEach { canStayRevealed ->
                if (!canStayRevealed) collapse()
            }
            .launchIn(applicationScope)

        combine(
            interactor.qsExpansion.map { it > 0f }.distinctUntilChanged(),
            interactor.isPanelExpanded,
            keyguardExpansion.isExpanded,
        ) { qsOpen, panelExpanded, kgExpanded ->
            // Losing the media pill is not a collapse request if other rows remain.
            !qsOpen && !panelExpanded && !kgExpanded
        }
            .distinctUntilChanged()
            .onEach { canStayRevealed ->
                if (!canStayRevealed) collapse()
            }
            .launchIn(applicationScope)

        stackGatingState
            .onEach { (active, _) ->
                if (!active) updateMediaBlurFraction(1f)
                notifyListeners()
            }
            .launchIn(applicationScope)

        dimState
            .onEach { state ->
                postToMain {
                    for (listener in dimListeners) {
                        listener.onDimStateChanged(state.eligible, state.revealed, state.amount)
                    }
                }
            }
            .launchIn(applicationScope)

        combine(
            isHidingClockNotifications,
            isHidingClockMedia,
        ) { hidingNotifs, hidingMedia ->
            hidingNotifs to hidingMedia
        }
            .distinctUntilChanged()
            .onEach { (hidingNotifs, hidingMedia) ->
                _hidingClockNotificationsStatic.value = hidingNotifs
                _hidingClockMediaStatic.value = hidingMedia
                notifyClockListeners()
            }
            .launchIn(applicationScope)
    }

    fun isStackGatingActive(): Boolean = stackGatingState.value.first

    fun isLeavingKeyguard(): Boolean = isModeActive.value && interactor.isKeyguardFadingAway.value

    fun isStackRevealed(): Boolean = stackGatingState.value.second

    fun shouldUseColorOsRevealFor(event: IslandEvent): Boolean =
        isModeActive.value && event.hasAssociatedLockscreenNotification()

    fun canRevealFromNowBar(): Boolean {
        val state = interactor.uiState.value
        val nowBar = interactor.settings.nowBarAppearance.value
        return nowBar.enabled && nowBar.colorOsSwipeUp &&
            isModeActive.value && !_isRevealed.value && pendingRevealDeadline == 0L &&
            !keyguardExpansion.isExpanded.value &&
            interactor.isOnKeyguard.value && !interactor.isDozing.value &&
            interactor.dozeAmount.value <= 0f && !interactor.isBouncerShowing.value &&
            !interactor.isPanelExpanded.value && interactor.qsExpansion.value <= 0f &&
            state.shouldShow && !state.manuallyHidden &&
            (hasRevealableEvents.value || hasNativeRevealContent())
    }

    fun revealFromNowBar(): Boolean {
        if (!canRevealFromNowBar()) return false
        return requestReveal()
    }

    private fun canPresentReveal(): Boolean =
        isModeActive.value && interactor.isOnKeyguard.value &&
            !interactor.isDozing.value && interactor.dozeAmount.value <= 0f &&
            !interactor.isBouncerShowing.value && !interactor.isPanelExpanded.value &&
            interactor.qsExpansion.value <= 0f && !interactor.isDreaming.value &&
            !interactor.isKeyguardFadingAway.value

    private fun hasNativeRevealContent(): Boolean =
        revealContentSource?.hasRevealableContent() == true

    fun reveal() {
        postToMain { requestReveal() }
    }

    // Called on the main thread by the stack gesture handler. StateFlow delivery
    // can trail the gesture, so consume an accepted request even while measuring.
    fun requestStackReveal(): Boolean = requestReveal()

    private fun requestReveal(): Boolean {
        if (!canPresentReveal() || _isRevealed.value || pendingRevealDeadline != 0L) {
            return false
        }
        if (keyguardExpansion.isExpanded.value) keyguardExpansion.collapse()
        pendingRevealDeadline = SystemClock.uptimeMillis() + REVEAL_CONTENT_TIMEOUT_MS
        tryCommitReveal()
        return _isRevealed.value || pendingRevealDeadline != 0L
    }

    private fun tryCommitReveal() {
        mainHandler.removeCallbacks(retryReveal)
        if (pendingRevealDeadline == 0L) return
        if (!canPresentReveal()) {
            collapse()
            return
        }
        if (!keyguardExpansion.isExpanded.value && hasNativeRevealContent()) {
            pendingRevealDeadline = 0L
            _isRevealed.value = true
            return
        }
        // Media removal can briefly invalidate the native row layout. Keep the pill
        // visible during that handoff and retry only for this bounded request.
        if (SystemClock.uptimeMillis() >= pendingRevealDeadline) {
            collapse()
        } else {
            mainHandler.postDelayed(retryReveal, REVEAL_CONTENT_RETRY_MS)
        }
    }

    private fun onNativeContentChanged(source: RevealContentSource, available: Boolean) {
        if (source !== revealContentSource) return
        if (available && pendingRevealDeadline != 0L) tryCommitReveal()
        if (!_isRevealed.value) return
        if (available) {
            mainHandler.removeCallbacks(verifyEmptyReveal)
            emptyCheckScheduled = false
        } else if (!emptyCheckScheduled) {
            emptyCheckScheduled = true
            mainHandler.postDelayed(verifyEmptyReveal, REVEAL_CONTENT_TIMEOUT_MS)
        }
    }

    fun collapse() {
        postToMain {
            pendingRevealDeadline = 0L
            emptyCheckScheduled = false
            mainHandler.removeCallbacks(retryReveal)
            mainHandler.removeCallbacks(verifyEmptyReveal)
            _isRevealed.value = false
        }
    }

    fun toggleReveal() {
        postToMain {
            if (_isRevealed.value || pendingRevealDeadline != 0L) collapse()
            else requestReveal()
        }
    }

    fun updatePillAnchorRect(left: Float, top: Float, right: Float, bottom: Float) {
        if (right <= left || bottom <= top) return
        synchronized(anchorLock) {
            pillAnchorRect.set(left, top, right, bottom)
        }
    }

    fun getPillAnchorRect(out: RectF): Boolean {
        synchronized(anchorLock) {
            if (pillAnchorRect.isEmpty) return false
            out.set(pillAnchorRect)
            return true
        }
    }

    fun addListener(listener: Listener) {
        staticListeners.add(listener)
        val (active, revealed, hideNotifsOnly) = stackGatingState.value
        postToMain { listener.onColorOsStateChanged(active, revealed, hideNotifsOnly) }
    }

    fun removeListener(listener: Listener) {
        staticListeners.remove(listener)
    }

    private fun notifyListeners() {
        postToMain {
            // A queued callback must not replay an obsolete reveal after collapse.
            val (currentActive, currentRevealed, hideNotifsOnly) = stackGatingState.value
            for (listener in staticListeners) {
                listener.onColorOsStateChanged(currentActive, currentRevealed, hideNotifsOnly)
            }
        }
    }

    private fun notifyClockListeners() {
        postToMain {
            // Never deliver a superseded clock-size decision after a rapid swipe.
            val hiding = _hidingClockNotificationsStatic.value
            for (listener in clockListeners) {
                listener.onClockNotificationHidingChanged(hiding)
            }
        }
    }

    private fun postToMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block()
        else mainHandler.post(block)
    }

    fun interface DimListener {
        fun onDimStateChanged(eligible: Boolean, revealed: Boolean, amount: Float)
    }

    fun interface ClockListener {
        fun onClockNotificationHidingChanged(hiding: Boolean)
    }

    companion object {
        @Volatile
        private var INSTANCE: AxDynamicBarColorOsController? = null

        private const val REVEAL_CONTENT_TIMEOUT_MS = 320L
        private const val REVEAL_CONTENT_RETRY_MS = 32L
        // Registered by the attached native stack on the main thread.
        private var revealContentSource: RevealContentSource? = null

        @JvmStatic
        fun registerRevealContentSource(source: RevealContentSource) {
            revealContentSource = source
        }

        @JvmStatic
        fun unregisterRevealContentSource(source: RevealContentSource) {
            if (revealContentSource === source) {
                revealContentSource = null
                INSTANCE?.collapse()
            }
        }

        @JvmStatic
        fun reportRevealContent(source: RevealContentSource, available: Boolean) {
            INSTANCE?.onNativeContentChanged(source, available)
        }

        private val staticListeners = CopyOnWriteArraySet<Listener>()
        private val clockListeners = CopyOnWriteArraySet<ClockListener>()
        private val dimListeners = CopyOnWriteArraySet<DimListener>()
        // Null until the legacy QS controller publishes its authoritative
        // notification-shade state. Scene-based shade keeps the existing fallback.
        private val legacyNotificationShadeDragging = MutableStateFlow<Boolean?>(null)

        @JvmStatic
        fun setLegacyNotificationShadeDragging(dragging: Boolean) {
            legacyNotificationShadeDragging.value = dragging
        }

        private val _hidingClockNotificationsStatic = MutableStateFlow(false)
        private val _hidingClockMediaStatic = MutableStateFlow(false)
        private val _mediaBlurFractionStatic = MutableStateFlow(1f)
        private val _revealFractionStatic = MutableStateFlow(0f)

        val hidingClockNotificationsFlow: StateFlow<Boolean> =
            _hidingClockNotificationsStatic.asStateFlow()

        val hidingClockMediaFlow: StateFlow<Boolean> =
            _hidingClockMediaStatic.asStateFlow()

        val mediaBlurFractionFlow: StateFlow<Float> =
            _mediaBlurFractionStatic.asStateFlow()

        val revealFractionFlow: StateFlow<Float> = _revealFractionStatic.asStateFlow()

        @JvmStatic
        fun updateRevealFraction(fraction: Float) {
            _revealFractionStatic.value = fraction.coerceIn(0f, 1f)
        }

        @JvmStatic
        fun updateMediaBlurFraction(fraction: Float) {
            val clamped = fraction.coerceIn(0f, 1f)
            val current = _mediaBlurFractionStatic.value
            if (kotlin.math.abs(current - clamped) < 0.005f &&
                !((clamped == 0f || clamped == 1f) && current != clamped)
            ) {
                return
            }
            _mediaBlurFractionStatic.value = clamped
        }

        /** ColorOS lockscreen notification presentation owns its own reveal gesture. */
        @JvmStatic
        fun isColorOsNotificationModeEnabled(): Boolean =
            INSTANCE?.isModeActive?.value == true

        @JvmStatic
        fun getOrNull(): AxDynamicBarColorOsController? = INSTANCE

        @JvmStatic
        fun isHidingClockNotificationsStatic(): Boolean = _hidingClockNotificationsStatic.value

        @JvmStatic
        fun isHidingClockMediaStatic(): Boolean = _hidingClockMediaStatic.value

        @JvmStatic
        fun registerListener(listener: Listener) {
            staticListeners.add(listener)
            INSTANCE?.let { controller ->
                val (active, revealed, hideNotifsOnly) = controller.stackGatingState.value
                controller.postToMain {
                    listener.onColorOsStateChanged(active, revealed, hideNotifsOnly)
                }
            }
        }

        @JvmStatic
        fun unregisterListener(listener: Listener) {
            staticListeners.remove(listener)
        }

        @JvmStatic
        fun registerDimListener(listener: DimListener) {
            dimListeners.add(listener)
            INSTANCE?.let { controller ->
                controller.postToMain {
                    if (dimListeners.contains(listener)) {
                        val state = controller.dimState.value
                        listener.onDimStateChanged(state.eligible, state.revealed, state.amount)
                    }
                }
            }
        }

        @JvmStatic
        fun unregisterDimListener(listener: DimListener) {
            dimListeners.remove(listener)
        }

        @JvmStatic
        fun registerClockListener(listener: ClockListener) {
            clockListeners.add(listener)
            INSTANCE?.postToMain {
                if (clockListeners.contains(listener)) {
                    listener.onClockNotificationHidingChanged(_hidingClockNotificationsStatic.value)
                }
            }
        }

        @JvmStatic
        fun unregisterClockListener(listener: ClockListener) {
            clockListeners.remove(listener)
        }
    }
}
