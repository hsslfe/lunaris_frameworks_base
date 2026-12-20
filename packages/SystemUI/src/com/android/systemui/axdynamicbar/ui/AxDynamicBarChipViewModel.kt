package com.android.systemui.axdynamicbar.ui

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.provider.Settings
import androidx.compose.ui.geometry.Rect
import com.android.systemui.power.domain.interactor.PowerInteractor
import com.android.systemui.animation.Expandable
import com.android.systemui.axdynamicbar.domain.AxDynamicBarInteractor
import com.android.systemui.islandevents.model.IslandEvent
import com.android.systemui.media.controls.shared.MediaSeekBarStyle
import com.android.systemui.statusbar.chips.ui.model.OngoingActivityChipModel
import com.android.systemui.biometrics.AuthController
import com.android.systemui.biometrics.domain.interactor.UdfpsOverlayInteractor
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.statusbar.KeyguardIndicationController
import com.android.systemui.statusbar.notification.domain.interactor.ActiveNotificationsInteractor
import com.android.systemui.statusbar.notification.collection.provider.LaunchFullScreenIntentProvider
import javax.inject.Inject
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.runningFold
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch

data class AxDynamicBarChipState(
    val event: IslandEvent,
    val eventCount: Int,
    val pinnedIndex: Int,
    val allEvents: List<IslandEvent>,
    val notificationAlert: IslandEvent.Notification? = null,
    val keyguardContext: Boolean = false,
)

/** Select the legacy keyguard event consistently for indication and battery ownership. */
internal fun AxDynamicBarChipState?.legacyKeyguardEvent(
    dynamicBar: Boolean,
    musicPill: Boolean,
): IslandEvent? {
    val state = this?.takeIf { it.keyguardContext } ?: return null
    val rawEvent = state.notificationAlert ?: state.event
    return when {
        !dynamicBar -> state.allEvents.firstOrNull { musicPill && it is IslandEvent.Media }
        musicPill -> rawEvent
        rawEvent is IslandEvent.Media -> state.allEvents.firstOrNull { it !is IslandEvent.Media }
        else -> rawEvent
    }
}

/** A null owner message represents the compact idle battery, not an activity. */
data class NowBarIdleContent(val ownerText: String? = null)

@OptIn(ExperimentalCoroutinesApi::class)
@SysUISingleton
class AxDynamicBarChipViewModel
@Inject
constructor(
    @Application private val applicationScope: CoroutineScope,
    @Application private val applicationContext: Context,
    private val powerInteractor: PowerInteractor,
    val interactor: AxDynamicBarInteractor,
    authController: AuthController,
    udfpsOverlayInteractor: UdfpsOverlayInteractor,
    keyguardIndicationController: KeyguardIndicationController,
    val keyguardExpansion: AxDynamicBarKeyguardExpansion,
    val statusBarExpansion: AxDynamicBarStatusBarExpansion,
    val colorOsController: AxDynamicBarColorOsController,
    activeNotificationsInteractor: ActiveNotificationsInteractor,
    fullScreenIntentProvider: LaunchFullScreenIntentProvider,
) {
    val isLowUdfps: StateFlow<Boolean> =
        udfpsOverlayInteractor.udfpsOverlayParams
            .map { params ->
                if (!authController.isUdfpsSupported) return@map false
                val sensorBottom = params.sensorBounds.bottom
                val displayHeight = params.naturalDisplayHeight
                if (displayHeight <= 0) return@map false
                sensorBottom > displayHeight * LOW_UDFPS_THRESHOLD
            }
            .distinctUntilChanged()
            .stateIn(applicationScope, SharingStarted.Eagerly, false)

    val chipState: StateFlow<AxDynamicBarChipState?> =
        interactor.uiState
            .map { uiState ->
                if (!uiState.shouldShow) return@map null
                // Keep pending heads-up content available after biometric feedback ends.
                val alert = uiState.notificationAlert?.takeUnless {
                    uiState.events.any { it is IslandEvent.BiometricUnlock }
                }
                val topEvent = uiState.topEvent ?: alert ?: return@map null
                AxDynamicBarChipState(
                    event = topEvent,
                    eventCount = uiState.events.count { it !is IslandEvent.Notification },
                    pinnedIndex = uiState.pinnedEventIndex,
                    allEvents = uiState.events,
                    notificationAlert = alert,
                    keyguardContext = uiState.keyguardContext,
                )
            }
            .distinctUntilChanged()
            .stateIn(applicationScope, SharingStarted.Lazily, null)

    val isEnabled: StateFlow<Boolean> = interactor.settings.isEnabled
    val isKeyguardEnabled: StateFlow<Boolean> = interactor.settings.isKeyguardEnabled
    val keyguardBatteryChipMode: StateFlow<Int> = interactor.settings.keyguardBatteryChipMode
    val isKeyguardMusicPillEnabled: StateFlow<Boolean> = interactor.settings.isKeyguardMusicPillEnabled
    val nowBarAppearance = interactor.settings.nowBarAppearance
    val isKeyguardColorOsActive: StateFlow<Boolean> = colorOsController.isModeActive
    val isKeyguardColorOsRevealed: StateFlow<Boolean> = colorOsController.isRevealed
    val totalNotificationCount: StateFlow<Int> =
        activeNotificationsInteractor.allRepresentativeNotifications
            .map { notifs -> notifs.values.count { !it.isGroupSummary } }
            .distinctUntilChanged()
            .stateIn(applicationScope, SharingStarted.Eagerly, 0)
    val isMediaEventTypeEnabled: StateFlow<Boolean> =
        interactor.settings.disabledEventTypes
            .map { "media" !in it }
            .distinctUntilChanged()
            .stateIn(applicationScope, SharingStarted.Eagerly, true)
    val mediaSeekBarStyle: StateFlow<MediaSeekBarStyle> = interactor.mediaSeekBarStyle
    val chipStyle: StateFlow<Int> = interactor.settings.chipStyle

    val keyguardBatteryInfo = keyguardExpansion.batteryInfo

    init {
        applicationScope.launch {
            val incomingCall =
                combine(
                    interactor.uiState,
                    interactor.isOnKeyguard,
                    fullScreenIntentProvider.requestedFullScreenIntentKeys,
                    powerInteractor.isInteractive,
                ) { state, onKeyguard, fullScreenKeys, interactive ->
                    val nowBar = nowBarAppearance.value
                    val enabled = if (onKeyguard) (if (nowBar.enabled) nowBar.calls else isKeyguardEnabled.value) else isEnabled.value
                    val incomingCallId = state.events
                        .firstOrNull {
                            interactive && state.shouldShow && enabled && it is IslandEvent.Call &&
                                it.callType == "Phone:incoming" &&
                                it.sbn.key !in fullScreenKeys &&
                                (if (onKeyguard && nowBar.enabled) nowBar.shows(it)
                                else interactor.settings.isEventEnabled(it, onKeyguard))
                        }?.id
                    incomingCallId to onKeyguard
                }
            combine(
                incomingCall,
                keyguardExpansion.canShow,
                interactor.isPanelExpanded,
                interactor.qsExpansion.map { it > 0f }.distinctUntilChanged(),
                combine(
                    interactor.legacyShadeExpansion.map { it > 0f }.distinctUntilChanged(),
                    colorOsController.isModeActive,
                ) { shadeOpen, colorOsActive -> shadeOpen to colorOsActive },
            ) { (incomingCallId, onKeyguard), keyguardCanShow, panelExpanded, qsOpen, (shadeOpen, colorOsActive) ->
                val canExpand =
                    if (onKeyguard) keyguardCanShow && !colorOsActive
                    else !panelExpanded && !qsOpen && !shadeOpen
                Triple(incomingCallId, onKeyguard, canExpand)
            }
                .distinctUntilChanged()
                .collect { (incomingCallId, onKeyguard, canExpand) ->
                    if (incomingCallId != null && canExpand) {
                        interactor.dismissNotificationAlert()
                        if (onKeyguard) {
                            keyguardExpansion.expand()
                        } else {
                            statusBarExpansion.expand()
                        }
                    } else {
                        statusBarExpansion.collapse()
                        keyguardExpansion.collapse()
                    }
                }
        }
    }

    private val batteryIndicationTick: kotlinx.coroutines.flow.Flow<Unit> = callbackFlow {
        val listener = KeyguardIndicationController.IndicationListener { type, _ ->
            if (type == KeyguardIndicationController.AX_TYPE_BATTERY) trySend(Unit)
        }
        keyguardIndicationController.addIndicationListener(listener)
        awaitClose { keyguardIndicationController.removeIndicationListener(listener) }
    }

    private val batteryInfoSettingTick: kotlinx.coroutines.flow.Flow<Unit> = callbackFlow {
        val resolver = applicationContext.contentResolver
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                trySend(Unit)
            }
        }
        resolver.registerContentObserver(
            Settings.System.getUriFor(Settings.System.LOCKSCREEN_BATTERY_INFO),
            false,
            observer,
            UserHandle.USER_ALL,
        )
        awaitClose { resolver.unregisterContentObserver(observer) }
    }

    val batteryString: StateFlow<String> =
        combine(
            keyguardBatteryInfo,
            batteryIndicationTick.onStart { emit(Unit) },
            batteryInfoSettingTick.onStart { emit(Unit) },
        ) { info, _, _ -> info }
            .map {
                if (it.isCharging) {
                    formatChargingString(keyguardIndicationController.powerChargingString)
                } else {
                    ""
                }
            }
            .distinctUntilChanged()
            .stateIn(applicationScope, SharingStarted.Lazily, "")

    // Driven by the text view's changes, not by polling or an indication queue.
    // This is separate from the Now Bar activity visibility flow, so showing a
    // hint cannot accidentally suppress the hint itself.
    val hasVisibleKeyguardText: StateFlow<Boolean> = callbackFlow<Boolean> {
        val listener = KeyguardIndicationController.LockScreenTextListener { hasText ->
            trySend(hasText)
        }
        keyguardIndicationController.addLockScreenTextListener(listener)
        awaitClose { keyguardIndicationController.removeLockScreenTextListener(listener) }
    }.distinctUntilChanged()
        .stateIn(applicationScope, SharingStarted.Eagerly, false)

    val isOnKeyguard: StateFlow<Boolean> = interactor.isOnKeyguard

    val customLockscreenText: StateFlow<String> = callbackFlow<String> {
        val listener = KeyguardIndicationController.IndicationListener { type, text ->
            if (type == KeyguardIndicationController.AX_TYPE_CUSTOM_OWNER_INFO) {
                trySend(text?.toString().orEmpty())
            }
        }
        keyguardIndicationController.addIndicationListener(listener)
        trySend(keyguardIndicationController.nowBarCustomOwnerInfo)
        awaitClose { keyguardIndicationController.removeIndicationListener(listener) }
    }.distinctUntilChanged().stateIn(applicationScope, SharingStarted.Eagerly, "")

    val idleBatteryWakeReady = powerInteractor.isInteractive

    // Owner text is a fallback presentation, never an activity page. This
    // preserves media, calls and charging priorities and prevents swiping
    // into a stale owner message.
    val shouldAdaptCustomLockscreenText = combine(
        isOnKeyguard, nowBarAppearance, interactor.isDozing,
    ) { locked, style, dozing -> locked && style.enabled && !dozing }
        .distinctUntilChanged().stateIn(applicationScope, SharingStarted.Eagerly, false)


    private val legacyKeyguardActivity = combine(
        chipState, isKeyguardEnabled, isKeyguardMusicPillEnabled,
    ) { state, enabled, music -> state.legacyKeyguardEvent(enabled, music) != null }
        .distinctUntilChanged()

    val shouldSuppressKeyguardIndication: StateFlow<Boolean> =
        combine(isOnKeyguard, isKeyguardEnabled, nowBarAppearance, interactor.uiState,
            combine(keyguardBatteryInfo, keyguardBatteryChipMode, legacyKeyguardActivity) {
                battery, mode, active -> Triple(battery, mode, active)
            }) { onKeyguard, keyguardEnabled, nowBar, state, (battery, mode, active) ->
            // Events survive doze even while their chips are hidden. Reserve the
            // indication slot before the first awake frame is drawn.
            onKeyguard && if (nowBar.enabled) {
                (nowBar.charging && battery.isCharging) ||
                    (!state.manuallyHidden && state.events.any { nowBar.shows(it) &&
                        (it !is IslandEvent.Charging || battery.isCharging) })
            } else keyguardEnabled && (active || (mode > 0 && battery.isCharging))
        }.distinctUntilChanged()
            .stateIn(applicationScope, SharingStarted.Eagerly, false)

    private val classicMusicVisible = combine(
        combine(isOnKeyguard, interactor.isDozing) { locked, dozing -> locked && !dozing },
        isKeyguardMusicPillEnabled, nowBarAppearance, chipState, keyguardExpansion.isExpanded,
    ) { awakeOnKeyguard, pill, nowBar, state, expanded ->
        when {
            !awakeOnKeyguard || !pill || nowBar.enabled -> false
            state == null && expanded -> null // The panel still displays its last media frame.
            else -> state.legacyKeyguardEvent(isKeyguardEnabled.value, pill) is IslandEvent.Media
        }
    }.runningFold(false) { visible, update -> update ?: visible }
        .stateIn(applicationScope, SharingStarted.Eagerly, false)

    /** Actual Now Bar activity, excluding its own compact idle-battery display. */
    private val nowBarActivityVisible =
        combine(
            isOnKeyguard, nowBarAppearance, interactor.isDozing,
            chipState, keyguardBatteryInfo,
        ) { onKeyguard, nowBar, dozing, state, battery ->
            // After the battery stops charging, a stale charging event must
            // not suppress normal lockscreen text during the event teardown.
            onKeyguard && nowBar.enabled && !dozing &&
                state?.allEvents?.any {
                    it !is IslandEvent.Charging || battery.isCharging
                } == true
        }.distinctUntilChanged()
            .stateIn(applicationScope, SharingStarted.Eagerly, false)

    val isLockscreenPillActivityVisible = combine(nowBarActivityVisible, classicMusicVisible) {
        nowBar, classic -> nowBar || classic
    }.stateIn(applicationScope, SharingStarted.Eagerly, false)

    // Native indications and owner text take precedence over an idle battery.
    // Only the battery entry is delayed: real activities and text never wait
    // for the idle timeout. A new event cancels any pending battery insertion.
    val nowBarIdleContent: StateFlow<NowBarIdleContent?> =
        combine(
            combine(
                isOnKeyguard, nowBarAppearance, interactor.isDozing,
                idleBatteryWakeReady, interactor.isBouncerShowing,
            ) { locked, style, dozing, ready, bouncer ->
                style.takeIf { locked && it.enabled && !dozing && ready && !bouncer }
            },
            combine(chipState, keyguardBatteryInfo, keyguardExpansion.isExpanded) {
                state, battery, expanded ->
                val hasActivity = state?.allEvents?.any {
                    it !is IslandEvent.Charging || battery.isCharging
                } == true
                (hasActivity || expanded) to battery.isCharging
            },
            hasVisibleKeyguardText,
            customLockscreenText,
        ) { style, (busy, charging), hasText, owner ->
            when {
                style == null || busy || hasText || (style.charging && charging) -> null
                owner.isNotBlank() -> NowBarIdleContent(owner)
                style.charging && style.batteryMode == 1 -> NowBarIdleContent()
                else -> null
            }
        }.distinctUntilChanged()
            .transformLatest { content ->
                if (content != null && content.ownerText == null) {
                    emit(null)
                    delay(IDLE_BATTERY_RETURN_DELAY_MS)
                }
                emit(content)
            }
            .stateIn(applicationScope, SharingStarted.Eagerly, null)

    // The legacy bar has its own battery mode (0 off, 1 charging, 2 always).
    // Share the idle timeout with Now Bar, without changing the status bar.
    val legacyKeyguardBatteryVisible: StateFlow<Boolean> =
        combine(
            combine(isOnKeyguard, isKeyguardEnabled, nowBarAppearance,
                interactor.isDozing, idleBatteryWakeReady) { locked, enabled, style, dozing, ready ->
                locked && enabled && !style.enabled && !dozing && ready
            },
            combine(keyguardExpansion.isExpanded, interactor.isBouncerShowing,
                isKeyguardColorOsRevealed) { expanded, bouncer, revealed ->
                expanded || bouncer || revealed
            },
            combine(keyguardBatteryInfo, keyguardBatteryChipMode) { info, mode ->
                info.isCharging to mode
            },
            legacyKeyguardActivity,
            hasVisibleKeyguardText,
        ) { eligible, blocked, (charging, mode), activity, text ->
            when {
                !eligible || blocked || activity || mode <= 0 -> 0
                charging -> 2
                mode > 1 && !text -> 1
                else -> 0
            }
        }.distinctUntilChanged()
            .transformLatest { mode ->
                if (mode == 1) {
                    emit(false)
                    delay(IDLE_BATTERY_RETURN_DELAY_MS)
                }
                emit(mode != 0)
            }
            .stateIn(applicationScope, SharingStarted.Eagerly, false)

    val isKeyguardChipVisible: StateFlow<Boolean> =
        combine(
            isOnKeyguard,
            isKeyguardMusicPillEnabled,
            isKeyguardEnabled,
            combine(nowBarAppearance, interactor.isDozing) { style, dozing ->
                style to dozing
            },
            combine(chipState, keyguardBatteryInfo, nowBarIdleContent) {
                state, info, idle -> Triple(state, info.isCharging, idle)
            },
        ) { onKeyguard, pillEnabled, keyguardEnabled, (nowBar, dozing),
                (state, charging, idle) ->
            onKeyguard && if (nowBar.enabled) {
                !dozing && (state?.allEvents?.any {
                    it !is IslandEvent.Charging || charging
                } == true || idle != null)
            } else {
                keyguardEnabled || (pillEnabled && state?.allEvents?.any { it is IslandEvent.Media } == true)
            }
        }.distinctUntilChanged()
            .stateIn(applicationScope, SharingStarted.Eagerly, false)

    val isKeyguardFadingAway: StateFlow<Boolean> = interactor.isKeyguardFadingAway

    val isBouncerShowing: StateFlow<Boolean> = interactor.isBouncerShowing

    private val _keyguardCarrierText = MutableStateFlow("")
    val keyguardCarrierText: StateFlow<String> = _keyguardCarrierText.asStateFlow()

    fun updateKeyguardCarrierText(text: String) {
        _keyguardCarrierText.value = text
    }

    private val _chipBoundsOnScreen = MutableStateFlow<Rect?>(null)
    val chipBoundsOnScreen: StateFlow<Rect?> = _chipBoundsOnScreen.asStateFlow()

    fun updateChipBounds(bounds: Rect) {
        if (bounds.width > 0f && bounds.height > 0f) _chipBoundsOnScreen.value = bounds
    }

    val isExpanded: StateFlow<Boolean> = statusBarExpansion.isExpanded

    val isKeyguardExpanded: StateFlow<Boolean> = keyguardExpansion.isExpanded

    @Volatile private var outsideCollapseDownTime = NO_OUTSIDE_COLLAPSE

    fun collapseFromOutsideTouch(downTime: Long) {
        if (!statusBarExpansion.isExpanded.value || downTime <= 0L) return
        outsideCollapseDownTime = downTime
        statusBarExpansion.collapse()
    }

    fun chipTapClosesPanel(downTime: Long): Boolean {
        val outside = outsideCollapseDownTime
        outsideCollapseDownTime = NO_OUTSIDE_COLLAPSE
        val sameGesture =
            outside != NO_OUTSIDE_COLLAPSE && abs(downTime - outside) <= SAME_GESTURE_TOLERANCE_MS
        return sameGesture || statusBarExpansion.isExpanded.value
    }

    fun cycleNext() = interactor.cycleNext()

    fun cyclePrev() = interactor.cyclePrev()

    fun cycleKeyguardNext() = keyguardExpansion.cycle(forward = true)

    fun cycleKeyguardPrev() = keyguardExpansion.cycle(forward = false)

    fun switchToPreviousApp(event: IslandEvent.AppSwitch) = interactor.switchToPreviousApp(event)

    fun dismissEvent(event: IslandEvent) = interactor.dismissEvent(event)

    fun togglePlayPause() = interactor.togglePlayPause()

    fun skipNext() = interactor.skipNext()

    fun skipPrev() = interactor.skipPrev()

    fun toggleTorch() = interactor.toggleTorch()

    fun launchNotificationFromKeyguard(event: IslandEvent.Notification) {
        interactor.launchNotificationDismissingKeyguard(event)
    }

    fun handleAospChipTap(event: IslandEvent.AospChip, expandable: Expandable): Boolean {
        val active = event.active
        return when (val behavior = active.clickBehavior) {
            is OngoingActivityChipModel.ClickBehavior.ShowHeadsUpNotification -> {
                behavior.onClick()
                true
            }
            is OngoingActivityChipModel.ClickBehavior.HideHeadsUpNotification -> {
                behavior.onClick()
                true
            }
            is OngoingActivityChipModel.ClickBehavior.ExpandAction -> {
                behavior.onClick(expandable)
                true
            }
            is OngoingActivityChipModel.ClickBehavior.None -> false
        }
    }

    companion object {
        private const val IDLE_BATTERY_RETURN_DELAY_MS = 300L
        private const val LOW_UDFPS_THRESHOLD = 0.93f
        private const val NO_OUTSIDE_COLLAPSE = -1L
        private const val SAME_GESTURE_TOLERANCE_MS = 100L
    }

    private fun formatChargingString(text: String?): String {
        val cleaned = text?.trim()
        return if (cleaned.isNullOrEmpty()) "" else cleaned
    }
}
