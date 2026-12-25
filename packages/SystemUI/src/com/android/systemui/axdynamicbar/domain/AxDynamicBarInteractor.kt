package com.android.systemui.axdynamicbar.domain

import android.app.Notification
import android.media.AudioManager
import android.net.Uri
import android.os.UserHandle
import android.service.notification.StatusBarNotification
import com.android.systemui.axdynamicbar.data.IslandEventRepository
import com.android.systemui.islandevents.data.ForegroundApp
import com.android.systemui.islandevents.data.observeForegroundApp
import com.android.systemui.islandevents.data.source.NotificationIslandManager
import com.android.systemui.islandevents.model.IslandEvent
import com.android.systemui.islandevents.model.IslandEventOwner
import com.android.systemui.axdynamicbar.model.IslandState
import com.android.systemui.axdynamicbar.model.IslandUiState
import com.android.systemui.islandevents.model.RecordingState
import com.android.systemui.axdynamicbar.shared.IslandActions
import com.android.systemui.bouncer.data.repository.KeyguardBouncerRepository
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.haptics.slider.compose.ui.SliderHapticsViewModel
import com.android.systemui.media.controls.shared.MediaSeekBarStyle
import com.android.systemui.power.domain.interactor.PowerInteractor
import com.android.systemui.plugins.ActivityStarter
import com.android.systemui.plugins.statusbar.StatusBarStateController
import com.android.systemui.shade.data.repository.ShadeRepository
import com.android.systemui.qs.panels.data.repository.AxQsSettingsRepository
import com.android.systemui.shade.domain.interactor.ShadeInteractor
import com.android.systemui.statusbar.KeyguardIndicationController
import com.android.systemui.statusbar.NotificationLockscreenUserManager
import com.android.systemui.statusbar.StatusBarState
import com.android.systemui.statusbar.featurepods.popups.data.repository.DynamicIslandStateRepository
import com.android.systemui.statusbar.notification.collection.notifcollection.CommonNotifCollection
import com.android.systemui.statusbar.notification.collection.NotificationEntry
import com.android.systemui.statusbar.notification.collection.notifcollection.NotifCollectionListener
import com.android.systemui.statusbar.notification.domain.interactor.ActiveNotificationsInteractor
import com.android.systemui.statusbar.notification.interruption.KeyguardNotificationVisibilityProvider
import com.android.systemui.statusbar.notification.shared.ActiveNotificationModel
import com.android.systemui.statusbar.policy.KeyguardStateController
import com.android.systemui.statusbar.policy.ZenModeController
import com.android.systemui.util.settings.GlobalSettings
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

@SysUISingleton
class AxDynamicBarInteractor
@Inject
constructor(
    @Application private val applicationScope: CoroutineScope,
    private val repository: IslandEventRepository,
    val settings: AxDynamicBarSettings,
    qsSettings: AxQsSettingsRepository,
    private val statusBarStateController: StatusBarStateController,
    private val keyguardStateController: KeyguardStateController,
    bouncerRepository: KeyguardBouncerRepository,
    val sliderHapticsViewModelFactory: SliderHapticsViewModel.Factory,
    private val activityStarter: ActivityStarter,
    private val indicationController: KeyguardIndicationController,
    private val shadeInteractor: ShadeInteractor,
    private val shadeRepository: ShadeRepository,
    private val zenModeController: ZenModeController,
    private val globalSettings: GlobalSettings,
    private val audioManager: AudioManager,
    private val powerInteractor: PowerInteractor,
    private val lockscreenUserManager: NotificationLockscreenUserManager,
    private val notifCollection: CommonNotifCollection,
    private val activeNotificationsInteractor: ActiveNotificationsInteractor,
    private val keyguardNotificationVisibilityProvider: KeyguardNotificationVisibilityProvider,
    private val dynamicIslandStateRepository: DynamicIslandStateRepository,
) : IslandActions {
    private val _uiState = MutableStateFlow(IslandUiState())
    val uiState: StateFlow<IslandUiState> = _uiState.asStateFlow()
    private val _keyguardArrivals = MutableSharedFlow<Set<String>>(extraBufferCapacity = 8)
    val keyguardArrivals: SharedFlow<Set<String>> = _keyguardArrivals.asSharedFlow()
    private var eventsBuiltForKeyguard = false
    override val chargerReadings = repository.system.chargerReadings
    internal val legacyKeyguardArtwork = repository.media.legacyKeyguardArtwork

    private val _lockscreenPrivacyTick = MutableStateFlow(0)
    private val foregroundApp = MutableStateFlow<ForegroundApp?>(null)

    private fun IslandEvent.isOwnedBy(app: ForegroundApp?): Boolean =
        app != null && owner?.matches(app.packageName, app.userId) == true

    private fun IslandEvent.staysVisibleInOwnerApp(): Boolean =
        when (this) {
            is IslandEvent.Call -> callType == "Phone:incoming"
            is IslandEvent.Alarm -> isRinging
            is IslandEvent.Notification -> isActiveCall()
            else -> false
        }

    private val autoDismissJobs = ConcurrentHashMap<String, Job>()
    @Volatile private var notifAlertJob: Job? = null

    private val dismissedEventIds = MutableStateFlow<Set<String>>(emptySet())
    private val keyguardFallbackNotifCache = HashMap<String, IslandEvent.Notification>()
    private val _closeTargetOwners = MutableStateFlow<Map<IslandEventOwner, Boolean>>(emptyMap())
    internal val closeTargetOwners = _closeTargetOwners.asStateFlow()
    private val hiddenNowBarEventIds: MutableSet<String> = ConcurrentHashMap.newKeySet()
    @Volatile private var prioritizeMusicOnKeyguardEntry = false

    override var onFocusableRequested: ((Boolean) -> Unit)? = null

    var onCollapseRequested: (() -> Unit)? = null

    private var isInitialized = false

    @Volatile private var panelBlocking = false
    private val _isPanelExpanded = MutableStateFlow(false)
    
    val isPanelExpanded: StateFlow<Boolean> = _isPanelExpanded.asStateFlow()
    
    val qsExpansion: StateFlow<Float> = shadeInteractor.qsExpansion
    
    val legacyShadeExpansion: StateFlow<Float> = shadeRepository.legacyShadeExpansion
    val mediaMotionArt = qsSettings.mediaMotionArt
    val isShadeInteracting = shadeInteractor.isUserInteracting
    val mediaSeekBarStyle: StateFlow<MediaSeekBarStyle> = settings.seekBarStyle
    val mediaPlayerStyle = settings.mediaPlayerStyle
    val mediaPlayerAppearance = settings.mediaPlayerAppearance
    private val _isOnKeyguard = MutableStateFlow(false)
    val isOnKeyguard: StateFlow<Boolean> = _isOnKeyguard.asStateFlow()
    private val _isKeyguardFadingAway = MutableStateFlow(false)
    val isKeyguardFadingAway: StateFlow<Boolean> = _isKeyguardFadingAway.asStateFlow()
    private val primaryBouncerShowing = MutableStateFlow(false)
    // Fingerprint authentication can use the alternate bouncer without showing the PIN UI.
    val isBouncerShowing: StateFlow<Boolean> =
        combine(primaryBouncerShowing, bouncerRepository.alternateBouncerVisible) { primary, alternate ->
            primary || alternate
        }.stateIn(
            applicationScope,
            SharingStarted.Eagerly,
            keyguardStateController.isPrimaryBouncerShowing || bouncerRepository.alternateBouncerVisible.value,
        )
    private val _isDozing = MutableStateFlow(statusBarStateController.isDozing)
    val isDozing: StateFlow<Boolean> = _isDozing.asStateFlow()
    private val _dozeAmount = MutableStateFlow(0f)
    
    val dozeAmount: StateFlow<Float> = _dozeAmount.asStateFlow()
    private val _isDreaming = MutableStateFlow(statusBarStateController.isDreaming)
    val isDreaming: StateFlow<Boolean> = _isDreaming.asStateFlow()

    private val statusBlocking: Boolean
        get() = _isDozing.value || _isDreaming.value

    companion object {
        private const val TAG = "AxDynamicBarInteractor"
        private const val NOTIF_ALERT_DURATION_MS = 4500L

        private fun IslandEvent.Notification.isActiveCall(): Boolean {
            val extras = sbn.notification?.extras ?: return false
            return extras.containsKey(Notification.EXTRA_ANSWER_INTENT) ||
                extras.containsKey(Notification.EXTRA_DECLINE_INTENT) ||
                extras.containsKey(Notification.EXTRA_HANG_UP_INTENT)
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun init() {
        if (isInitialized) return
        isInitialized = true

        settings.init()

        applicationScope.launch {
            settings.isEnabled.flatMapLatest { enabled ->
                if (enabled) observeForegroundApp().onStart { emit(null) } else flowOf(null)
            }.collect { app ->
                foregroundApp.value = app
                val alert = _uiState.value.notificationAlert
                if (alert != null && !alert.staysVisibleInOwnerApp() && alert.isOwnedBy(app)) {
                    dismissNotificationAlert()
                }
            }
        }

        // Suppress only the exact call notification represented by an enabled
        // status-bar Dynamic Bar. Restore ordinary icons when it no longer owns the call.
        applicationScope.launch {
            combine(
                uiState,
                settings.isEnabled,
                settings.disabledEventTypes,
                isOnKeyguard,
            ) { state, enabled, disabled, keyguard ->
                if (!enabled || keyguard || "call" in disabled || !state.shouldShow) {
                    emptySet<String>()
                } else {
                    state.events.mapNotNull { event ->
                        when (event) {
                            is IslandEvent.Call -> event.sbn.key
                            is IslandEvent.AospChip -> event.active.key
                                .takeIf { it.startsWith("callChip-") }
                                ?.removePrefix("callChip-")
                                ?.takeIf { it.isNotEmpty() }
                            else -> null
                        }
                    }.toSet()
                }
            }.distinctUntilChanged().collect { keys ->
                dynamicIslandStateRepository?.setDynamicBarCallKeys(keys)
            }
        }

        repository.system.onChargingStarted = { scheduleAutoDismiss(it) }
        repository.system.onRingerChanged = { scheduleAutoDismiss(it) }
        repository.system.onClipboardCopied = { scheduleAutoDismiss(it) }

        repository.notification.activeMediaPackageProvider = { repository.media.activeMediaPackage }
        repository.notification.onNotificationPosted = repository.notification::coalesceNotification
        repository.notification.onNotificationRemoved = { key ->
            if (_uiState.value.notificationAlert?.sbn?.key == key) dismissNotificationAlert()
        }
        repository.notification.onAlarmEvent = {
            scheduleAutoDismiss(it, if (it.isRinging) 30_000L else 5_000L)
        }

        repository.media.onMediaSessionLost = { repository.media.clear() }

        repository.biometric.onBiometricUnlock = { scheduleAutoDismiss(it) }

        applicationScope.launch {
            repository.notification.audioRecordingEvent.collect { event ->
                if (event?.state == RecordingState.SAVED) {
                    scheduleAutoDismiss(event, 5_000L)
                }
            }
        }

        applicationScope.launch {
            repository.notification.notificationFlow.collect { notification ->
                if (!repository.notification.isActiveNotification(notification)) return@collect
                showNotificationAlert(notification)
            }
        }

        applicationScope.launch {
            combine(
                _uiState.map { state ->
                    state.shouldShow &&
                        state.events.any { it is IslandEvent.Media && it.isPlaying && it.duration > 0L }
                },
                _isPanelExpanded,
                qsExpansion.map { it > 0f },
                powerInteractor.isInteractive,
                _isDozing,
            ) { mediaActive, panelExpanded, qsOpen, interactive, dozing ->
                mediaActive && !panelExpanded && !qsOpen && interactive && !dozing
            }.distinctUntilChanged().collect { needsPolling ->
                if (needsPolling) repository.media.startProgressPolling()
                else repository.media.stopProgressPolling()
            }
        }

        _isOnKeyguard.value = statusBarStateController.state == StatusBarState.KEYGUARD
        repository.setNowBarLockscreenActive(_isOnKeyguard.value && !_isDozing.value)
        prioritizeMusicOnKeyguardEntry = _isOnKeyguard.value && !_isDozing.value
        _isKeyguardFadingAway.value = keyguardStateController.isKeyguardFadingAway
        primaryBouncerShowing.value = keyguardStateController.isPrimaryBouncerShowing

        keyguardStateController.addCallback(
            object : KeyguardStateController.Callback {
                override fun onKeyguardFadingAwayChanged() {
                    _isKeyguardFadingAway.value = keyguardStateController.isKeyguardFadingAway
                }

                override fun onPrimaryBouncerShowingChanged() {
                    primaryBouncerShowing.value = keyguardStateController.isPrimaryBouncerShowing
                }

                override fun onUnlockedChanged() {
                    _lockscreenPrivacyTick.update { it + 1 }
                }
            }
        )

        lockscreenUserManager.addNotificationStateChangedListener {
            _lockscreenPrivacyTick.update { it + 1 }
        }

        keyguardNotificationVisibilityProvider.addOnStateChangedListener {
            _lockscreenPrivacyTick.update { it + 1 }
        }

        notifCollection.addCollectionListener(
            object : NotifCollectionListener {
                override fun onEntryAdded(entry: NotificationEntry) {
                    if (_isOnKeyguard.value && settings.isKeyguardNotificationEventsActive()) {
                        repository.notification.refreshLockscreenNotifications(listOf(entry.sbn))
                    }
                }

                override fun onRankingApplied() {
                    if (_isOnKeyguard.value) {
                        _lockscreenPrivacyTick.update { it + 1 }
                    }
                }
            }
        )

        statusBarStateController.addCallback(
            object : StatusBarStateController.StateListener {
                override fun onExpandedChanged(isExpanded: Boolean) {
                    onPanelExpandedChanged(isExpanded)
                }

                override fun onStateChanged(newState: Int) {
                    val enteringKeyguard = newState == StatusBarState.KEYGUARD && !_isOnKeyguard.value
                    if (enteringKeyguard && !_isDozing.value) {
                        prioritizeMusicOnKeyguardEntry = true
                    } else if (newState != StatusBarState.KEYGUARD) {
                        prioritizeMusicOnKeyguardEntry = false
                    }
                    _isOnKeyguard.value = newState == StatusBarState.KEYGUARD
                    repository.setNowBarLockscreenActive(_isOnKeyguard.value && !_isDozing.value)
                    refreshNowBarNotifications()
                    if (newState != StatusBarState.SHADE) dismissNotificationAlert()
                    updateChipVisibility()
                }

                override fun onDozingChanged(dozing: Boolean) {
                    if (_isDozing.value && !dozing && _isOnKeyguard.value) {
                        prioritizeMusicOnKeyguardEntry = true
                    }
                    _isDozing.value = dozing
                    repository.setNowBarLockscreenActive(_isOnKeyguard.value && !dozing)
                    updateChipVisibility()
                }

                override fun onDozeAmountChanged(linear: Float, eased: Float) {
                    _dozeAmount.value = linear
                }

                override fun onDreamingChanged(dreaming: Boolean) {
                    _isDreaming.value = dreaming
                    updateChipVisibility()
                }
            }
        )

        indicationController.addIndicationListener { type, text ->
            val indicationType = mapIndicationType(type) ?: return@addIndicationListener
            if (indicationType == IslandEvent.KeyguardIndication.IndicationType.BIOMETRIC &&
                !settings.isKeyguardBiometricUnlockEventsActive()) {
                return@addIndicationListener
            }
            if (text != null && text.isNotEmpty()) {
                val event = IslandEvent.KeyguardIndication(
                    text = text.toString(),
                    indicationType = indicationType,
                )
                repository.updateIndicationEvent(event)
                scheduleAutoDismiss(event)
            } else {
                repository.clearIndicationEvent(indicationType)
            }
        }

        applicationScope.launch {
            combine(
                settings.isEnabled,
                settings.isKeyguardEnabled,
                settings.isKeyguardMusicPillEnabled,
                combine(settings.disabledEventTypes, settings.keyguardDisabledEventTypes) { a, b -> a to b },
                settings.nowBarAppearance.map { it.sourceTypes }.distinctUntilChanged(),
            ) { enabled, keyguardEnabled, pillEnabled, _, sources ->
                Triple(enabled || keyguardEnabled, pillEnabled, sources)
            }.collect { (enabled, pillEnabled, sources) ->
                if (!settings.isNotificationEventsActive()) dismissNotificationAlert()
                if (_isOnKeyguard.value && sources?.contains("charging") == true) {
                    autoDismissJobs.remove("charging")?.cancel()
                }
                if (enabled || pillEnabled || sources != null) {
                    repository.startListening()
                    refreshNowBarNotifications()
                } else {
                    repository.notification.updateVisibleNotifications = false
                    repository.stopListening()
                    autoDismissJobs.values.forEach { it.cancel() }
                    autoDismissJobs.clear()
                    dismissedEventIds.value = emptySet()
                    hiddenNowBarEventIds.clear()
                    repository.clearAllIndicationEvents()
                    eventsBuiltForKeyguard = false
                    _uiState.value = IslandUiState()
                }
            }
        }

        applicationScope.launch {
            combine(
                isOnKeyguard, isDozing, settings.isKeyguardMusicPillEnabled,
                settings.nowBarAppearance.map { it.enabled }.distinctUntilChanged(),
            ) { locked, dozing, music, nowBar ->
                locked && !dozing && music && !nowBar
            }.distinctUntilChanged().collect { active ->
                repository.media.setLegacyKeyguardArtworkActive(active)
            }
        }

        applicationScope.launch {
            settings.isHeadsUpEnabled.collect { enabled ->
                if (!enabled) dismissNotificationAlert()
            }
        }

        applicationScope.launch {
            val keyguardActiveNotifs =
                combine(
                    _isOnKeyguard,
                    settings.isKeyguardEnabled,
                    settings.keyguardDisabledEventTypes,
                    settings.nowBarAppearance,
                ) { kg, kgEnabled, kgDisabled, style ->
                    kg && (if (style.enabled) style.notifications
                        else kgEnabled && "notification" !in kgDisabled)
                }
                    .distinctUntilChanged()
                    .flatMapLatest { active ->
                        if (active) {
                            activeNotificationsInteractor.allRepresentativeNotifications
                                .distinctUntilChanged()
                        } else {
                            flowOf(emptyMap())
                        }
                    }

            combine(
                repository.events.onEach { sourceEvents ->
                    hiddenNowBarEventIds.removeAll { id -> sourceEvents.none { it.id == id } }
                },
                combine(settings.disabledEventTypes, settings.keyguardDisabledEventTypes) { a, b ->
                    a to b
                },
                combine(settings.isEnabled, settings.isKeyguardEnabled) { enabled, kgEnabled ->
                    enabled to kgEnabled
                },
                combine(
                    settings.isKeyguardMusicPillEnabled,
                    _lockscreenPrivacyTick,
                    keyguardActiveNotifs.combine(settings.nowBarAppearance) { active, _ -> active },
                ) { pill, tick, activeNotifs ->
                    Triple(pill, tick, activeNotifs)
                },
                combine(_isOnKeyguard, foregroundApp, dismissedEventIds) { kg, app, dismissed ->
                    Triple(kg, app, dismissed)
                },
            ) { raw, (_, kgDisabled), (enabled, kgEnabled), (pillEnabled, _, activeNotifs), (kg, app, dismissed) ->
                EventsSnapshot(
                    raw = raw,
                    activeNotifs = activeNotifs,
                    enabled = enabled,
                    kgEnabled = kgEnabled,
                    kgNotifsEnabled = kg && kgEnabled && "notification" !in kgDisabled,
                    pillEnabled = pillEnabled,
                    onKeyguard = kg,
                    foregroundApp = app,
                    dismissed = dismissed,
                )
            }.collect { snapshot ->
                val onKeyguard = snapshot.onKeyguard
                val app = snapshot.foregroundApp
                val dismissed = snapshot.dismissed
                if (onKeyguard != _isOnKeyguard.value) return@collect
                val barStyle = settings.nowBarAppearance.value
                val keyguardNotifsEnabled = if (onKeyguard && barStyle.enabled)
                    settings.isNowBarNotificationEnabled() else snapshot.kgNotifsEnabled

                if (dismissed.isNotEmpty()) {
                    val liveIds = snapshot.raw.mapTo(HashSet()) { it.id }
                    if (keyguardNotifsEnabled) {
                        for (key in snapshot.activeNotifs.keys) {
                            liveIds.add("notification_$key")
                        }
                    }
                    dismissedEventIds.update { ids -> ids.intersect(liveIds) }
                }

                val enabledNonNotif = snapshot.raw.filter { event ->
                    event !is IslandEvent.Notification &&
                        event.id !in dismissed &&
                        (if (onKeyguard && barStyle.enabled) barStyle.shows(event)
                        else if (onKeyguard && event is IslandEvent.Media) snapshot.pillEnabled
                        else (if (onKeyguard) snapshot.kgEnabled else snapshot.enabled) &&
                            settings.isEventEnabled(event, onKeyguard))
                }

                _closeTargetOwners.value =
                    if (onKeyguard) emptyMap()
                    else buildMap {
                        for (event in enabledNonNotif) {
                            val owner = event.owner ?: continue
                            if (!event.staysVisibleInOwnerApp()) {
                                putIfAbsent(owner, event.supportsCircularChip())
                            }
                        }
                    }

                val nonNotifEvents = enabledNonNotif.mapNotNull { e ->
                    if (!onKeyguard && !e.staysVisibleInOwnerApp() && e.isOwnedBy(app)) {
                        return@mapNotNull null
                    }
                    val appearance = settings.nowBarAppearance.value
                    val nowBar = onKeyguard && appearance.enabled
                    if (nowBar && e.id in hiddenNowBarEventIds) return@mapNotNull null
                    if (onKeyguard && e is IslandEvent.Charging && !nowBar) return@mapNotNull null
                    if (onKeyguard && e is IslandEvent.AppSwitch) return@mapNotNull null
                    if (!onKeyguard && e is IslandEvent.KeyguardIndication) return@mapNotNull null
                    e
                }

                val keyguardNotifications =
                    if (keyguardNotifsEnabled) {
                        buildKeyguardNotifications(
                            raw = snapshot.raw,
                            activeNotifs = snapshot.activeNotifs,
                            enabledNonNotif = nonNotifEvents,
                            dismissed = dismissed,
                        )
                    } else {
                        keyguardFallbackNotifCache.clear()
                        emptyList()
                    }

                val events =
                    if (keyguardNotifications.isEmpty()) nonNotifEvents
                    else (nonNotifEvents + keyguardNotifications).sorted()

                val current = _uiState.value

                val hasNewEvents = events.any { e -> current.events.none { it.id == e.id } }
                if (hasNewEvents && onKeyguard && eventsBuiltForKeyguard) {
                    val currentIds = current.events.mapTo(HashSet()) { it.id }
                    val arrivals = events.mapNotNullTo(HashSet()) { e ->
                        e.id.takeIf {
                            it !in currentIds &&
                                (e !is IslandEvent.KeyguardIndication ||
                                    e.behavior.autoDismissMs != null)
                        }
                    }
                    if (arrivals.isNotEmpty()) _keyguardArrivals.tryEmit(arrivals)
                }
                eventsBuiltForKeyguard = onKeyguard

                val userInitiatedRefresh =
                    events.any { e ->
                        e is IslandEvent.Torch &&
                            current.events.firstOrNull { it.id == e.id }?.let { it != e } == true
                    }

                val hasSignificantChange =
                    !hasNewEvents &&
                        events.any { e ->
                            val old =
                                current.events.firstOrNull { it.id == e.id } ?: return@any false
                            when {
                                e is IslandEvent.Media && old is IslandEvent.Media ->
                                    e.track != old.track || e.artist != old.artist
                                e is IslandEvent.Notification && old is IslandEvent.Notification ->
                                    e.title != old.title || e.text != old.text ||
                                        e.senderName != old.senderName
                                else -> false
                            }
                        }

                val newState =
                    when {
                        events.isEmpty() -> IslandState.HIDDEN
                        panelBlocking || statusBlocking -> IslandState.HIDDEN
                        else -> IslandState.CHIP
                    }

                val prevPinnedId =
                    current.events.getOrNull(current.pinnedEventIndex)?.id

                val musicOnEntryIndex = if (onKeyguard && prioritizeMusicOnKeyguardEntry &&
                    (settings.nowBarAppearance.value.enabled ||
                        settings.isKeyguardMusicPillEnabled.value)) {
                    val playing = events.indexOfFirst { it is IslandEvent.Media && it.isPlaying }
                    if (playing >= 0) playing else events.indexOfFirst { it is IslandEvent.Media }
                } else -1
                if (musicOnEntryIndex >= 0) prioritizeMusicOnKeyguardEntry = false
                // Unlock feedback temporarily owns the primary island.
                val unlockIndex = events.indexOfFirst { it is IslandEvent.BiometricUnlock }
                val pinnedIndex =
                    when {
                        unlockIndex >= 0 -> unlockIndex
                        musicOnEntryIndex >= 0 -> musicOnEntryIndex
                        hasNewEvents -> {
                            val currentIds = current.events.map { it.id }.toSet()
                            events.indexOfFirst { it.id !in currentIds }.coerceAtLeast(0)
                        }
                        hasSignificantChange -> {
                            val idx =
                                events.indexOfFirst { e ->
                                    val old =
                                        current.events.firstOrNull { it.id == e.id }
                                            ?: return@indexOfFirst false
                                    when {
                                        e is IslandEvent.Media && old is IslandEvent.Media ->
                                            e.track != old.track || e.artist != old.artist
                                        e is IslandEvent.Notification && old is IslandEvent.Notification ->
                                            e.title != old.title || e.text != old.text ||
                                                e.senderName != old.senderName
                                        else -> false
                                    }
                                }
                            if (idx >= 0) idx
                            else resolveByIdOrFallback(prevPinnedId, events, current)
                        }
                        userInitiatedRefresh -> 0
                        else -> resolveByIdOrFallback(prevPinnedId, events, current)
                    }
                val shouldReset = hasNewEvents || userInitiatedRefresh || hasSignificantChange

                _uiState.value =
                    IslandUiState(
                        events = events,
                        islandState = newState,
                        pinnedEventIndex = pinnedIndex,
                        manuallyHidden = if (shouldReset) false else current.manuallyHidden,
                        forceVisible = false,
                        notificationAlert = current.notificationAlert.takeUnless { onKeyguard },
                        keyguardContext = onKeyguard,
                    )
            }
        }
    }

    /**
     * Hide a single Now Bar activity until its source ends, without stopping
     * playback, a timer, a call, or the torch.
     */
    fun hideNowBarEvent(event: IslandEvent) {
        if (!settings.nowBarAppearance.value.enabled) return
        hiddenNowBarEventIds.add(event.id)
        val current = _uiState.value
        val remaining = current.events.filterNot { it.id == event.id }
        _uiState.value = current.copy(
            events = remaining,
            pinnedEventIndex = current.pinnedEventIndex.coerceAtMost(
                (remaining.size - 1).coerceAtLeast(0)),
            islandState = if (remaining.isEmpty()) IslandState.HIDDEN
                else current.islandState,
        )
    }

    fun cycleNext() {
        prioritizeMusicOnKeyguardEntry = false
        val current = _uiState.value
        if (current.events.size <= 1) return
        val next = (current.pinnedEventIndex + 1) % current.events.size
        _uiState.value = current.copy(pinnedEventIndex = next)
    }

    fun cyclePrev() {
        prioritizeMusicOnKeyguardEntry = false
        val current = _uiState.value
        if (current.events.size <= 1) return
        val prev = (current.pinnedEventIndex - 1 + current.events.size) % current.events.size
        _uiState.value = current.copy(pinnedEventIndex = prev)
    }

    fun pinEventAt(index: Int) {
        prioritizeMusicOnKeyguardEntry = false
        val current = _uiState.value
        if (index < 0 || index >= current.events.size) return
        _uiState.value = current.copy(pinnedEventIndex = index)
    }

    override fun dismissEvent(event: IslandEvent) {
        autoDismissJobs[event.id]?.cancel()
        autoDismissJobs.remove(event.id)
        if (event.behavior.suppressOnDismiss) {
            dismissedEventIds.update { it + event.id }
        }

        val current = _uiState.value
        val updatedEvents = current.events.filter { it.id != event.id }
        val newIndex =
            current.pinnedEventIndex.coerceAtMost((updatedEvents.size - 1).coerceAtLeast(0))

        _uiState.value =
            current.copy(
                events = updatedEvents,
                pinnedEventIndex = newIndex,
                islandState =
                    if (updatedEvents.isEmpty()) IslandState.HIDDEN else current.islandState,
            )

        when (event) {
            is IslandEvent.AudioRecording -> repository.notification.clearAudioRecording()
            is IslandEvent.Sports -> {
                repository.smartspace.clearSportsEvent(event.key)
                repository.notification.clearSportsEvent(event.key)
            }
            is IslandEvent.NowPlaying -> {}
            is IslandEvent.PromotedOngoing ->
                repository.notification.clearPromotedOngoing(event.sbn.key)
            is IslandEvent.Media -> repository.media.clear()
            is IslandEvent.Bluetooth -> repository.connectivity.clearBluetooth()
            is IslandEvent.Hotspot -> repository.connectivity.clearHotspot()
            is IslandEvent.Charging -> repository.system.clearCharging()
            is IslandEvent.Alarm -> repository.notification.clearAlarm()
            is IslandEvent.Call -> repository.notification.clearCall(event.sbn.key)
            is IslandEvent.Timer -> repository.notification.clearTimer()
            is IslandEvent.Stopwatch -> repository.notification.clearStopwatch()
            is IslandEvent.RingerMode -> repository.system.clearRinger()
            is IslandEvent.Vpn -> repository.connectivity.clearVpn()
            is IslandEvent.Clipboard -> repository.system.clearClipboard()
            is IslandEvent.Notification -> repository.notification.dismissNotification(event)
            is IslandEvent.AppSwitch -> repository.appTracking.clear()
            is IslandEvent.Torch -> {
                if (repository.torch.isEnabled) {
                    repository.torch.toggleTorch()
                }
                repository.torch.clear()
            }
            is IslandEvent.BiometricUnlock -> repository.biometric.clear()
            is IslandEvent.KeyguardIndication -> repository.clearIndicationEvent(event.indicationType)
            is IslandEvent.DoNotDisturb -> {}
            is IslandEvent.AospChip -> {}
        }
    }

    fun getTopEvent(): IslandEvent? = _uiState.value.topEvent

    override fun collapseIsland() {
        onCollapseRequested?.invoke()
    }

    override fun onNotificationInteraction(eventId: String) {
        autoDismissJobs[eventId]?.cancel()
        autoDismissJobs.remove(eventId)
    }

    override fun onNotificationInteractionEnd(eventId: String) {
        // Keyguard can filter out charging before the status bar panel finishes closing.
        val event = _uiState.value.events.find { it.id == eventId }
            ?: repository.system.chargingEvent.value?.takeIf { it.id == eventId }
            ?: return
        scheduleAutoDismiss(event)
    }

    override fun onNotificationAlertInteractionStart(eventId: String) {
        if (_uiState.value.notificationAlert?.id != eventId) return
        notifAlertJob?.cancel()
        notifAlertJob = null
    }

    override fun onNotificationAlertInteractionEnd(eventId: String) {
        val alert = _uiState.value.notificationAlert ?: return
        if (alert.id != eventId) return
        notifAlertJob?.cancel()
        notifAlertJob = null
        if (alert.isActiveCall() || alert.progress >= 0 || alert.isProgressIndeterminate) return
        notifAlertJob = applicationScope.launch {
            delay(NOTIF_ALERT_DURATION_MS)
            if (_uiState.value.notificationAlert?.id == eventId) dismissNotificationAlert()
        }
    }

    fun dismissNotificationAlert() {
        notifAlertJob?.cancel()
        notifAlertJob = null
        val current = _uiState.value
        if (current.notificationAlert != null) {
            _uiState.value = current.copy(notificationAlert = null)
        }
    }

    private fun shouldSuppressForDndOrRinger(notification: IslandEvent.Notification): Boolean =
        com.android.systemui.islandevents.domain.NotificationAlertPolicy.shouldSuppress(
            notification,
            enabled = settings.isHeadsUpEnabled.value,
            zenMode = zenModeController.zen,
            ringerMode = audioManager.ringerMode,
        )

    private fun showNotificationAlert(
        notification: IslandEvent.Notification,
    ) {
        if (!settings.isNotificationEventsActive()) return
        if (panelBlocking || statusBlocking || _isOnKeyguard.value) return
        if (shouldSuppressForDndOrRinger(notification)) return
        if (dynamicIslandStateRepository.shouldSuppressNotificationHeadsUp(notification.sbn)) return
        if (!notification.staysVisibleInOwnerApp() && notification.isOwnedBy(foregroundApp.value)) {
            return
        }
        val current = _uiState.value
        val existingAlert = current.notificationAlert
        if (existingAlert != null &&
            existingAlert.isActiveCall() &&
            !notification.isActiveCall()
        ) return

        val hasProgress = notification.progress >= 0 || notification.isProgressIndeterminate
        val isSameKey = existingAlert != null && existingAlert.sbn.key == notification.sbn.key

        if (isSameKey && hasProgress) {
            _uiState.value = current.copy(notificationAlert = notification)
            return
        }

        notifAlertJob?.cancel()
        _uiState.value = current.copy(notificationAlert = notification)

        if (hasProgress) return

        val duration =
            if (!notification.isActiveCall()) NOTIF_ALERT_DURATION_MS else null
        if (duration != null) {
            notifAlertJob = applicationScope.launch {
                delay(duration)
                dismissNotificationAlert()
            }
        }
    }

    override fun togglePlayPause() = repository.media.togglePlayPause()

    override fun skipNext() = repository.media.skipNext()

    override fun skipPrev() = repository.media.skipPrev()

    override fun sendCustomAction(action: String) = repository.media.sendCustomAction(action)

    override fun openMediaOutputSwitcher() = repository.media.openMediaOutputSwitcher()

    override fun disconnectBluetooth(address: String) = repository.connectivity.disconnectBluetooth(address)

    override fun openUrl(url: String) = repository.system.openUrl(url)

    override fun openMediaApp() {
        repository.media.getMediaAppIntent()?.let { activityStarter.startActivity(it, true) }
    }

    override fun seekTo(position: Long) = repository.media.seekTo(position)

    override fun setRingerMode(mode: Int) = repository.system.setRingerMode(mode)

    override fun toggleTorch() = repository.torch.toggleTorch()

    override fun launchNotificationDismissingKeyguard(event: IslandEvent.Notification) {
        val intent = event.sbn.notification?.contentIntent ?: return
        activityStarter.startPendingIntentDismissingKeyguard(intent)
    }

    override fun setTorchLevel(level: Int) = repository.torch.setLevel(level)

    override fun setTorchLevelTemporary(level: Int) = repository.torch.setLevelTemporary(level)

    override fun copyToClipboard(text: String) = repository.system.copyToClipboard(text)

    override fun copyUriToClipboard(uri: Uri) = repository.system.copyUriToClipboard(uri)

    override fun removeClipboardItem(id: Long) = repository.system.removeClipboardItem(id)

    override fun switchToApp(taskId: Int) = repository.appTracking.switchToApp(taskId)

    fun switchToPreviousApp(event: IslandEvent.AppSwitch) {
        val previousApp = event.previousApp ?: return
        val currentApp = event.recentApps.firstOrNull()
        if (previousApp.taskId < 0 || previousApp.taskId == currentApp?.taskId ||
            previousApp.packageName == currentApp?.packageName
        ) {
            return
        }
        repository.appTracking.switchToApp(previousApp.taskId)
    }

    override fun killApp(taskId: Int) = repository.appTracking.killApp(taskId)

    fun onPanelExpandedChanged(expanded: Boolean) {
        panelBlocking = expanded
        _isPanelExpanded.value = expanded
        if (expanded) dismissNotificationAlert()
        updateChipVisibility()
    }

    private fun updateChipVisibility() {
        val current = _uiState.value
        val shouldHide = panelBlocking || statusBlocking
        if (shouldHide && current.islandState == IslandState.CHIP) {
            _uiState.value = current.copy(islandState = IslandState.HIDDEN)
        } else if (!shouldHide && current.events.isNotEmpty() && current.islandState == IslandState.HIDDEN && !current.manuallyHidden) {
            _uiState.value = current.copy(islandState = IslandState.CHIP)
        }
    }

    private fun scheduleAutoDismiss(event: IslandEvent, delayOverride: Long? = null) {
        val nowBar = settings.nowBarAppearance.value
        if (event is IslandEvent.Charging && _isOnKeyguard.value && nowBar.enabled && nowBar.charging) return
        if (!settings.isAnyBarEnabled() && !(nowBar.enabled && nowBar.shows(event))) return
        val ms = delayOverride ?: event.behavior.autoDismissMs ?: return
        val eventId = event.id
        autoDismissJobs[eventId]?.cancel()
        autoDismissJobs[eventId] =
            applicationScope.launch {
                delay(ms)
                val current = _uiState.value.events.find { it.id == eventId } ?: event
                dismissEvent(current)
            }
    }

    private fun refreshNowBarNotifications() {
        val active = _isOnKeyguard.value && settings.isNowBarNotificationEnabled()
        repository.notification.updateVisibleNotifications = active
        if (active || (_isOnKeyguard.value && settings.isKeyguardNotificationEventsActive())) {
            repository.notification.refreshLockscreenNotifications(
                notifCollection.allNotifs.map { it.sbn },
            )
        }
    }

    private data class EventsSnapshot(
        val raw: List<IslandEvent>,
        val activeNotifs: Map<String, ActiveNotificationModel>,
        val enabled: Boolean,
        val kgEnabled: Boolean,
        val kgNotifsEnabled: Boolean,
        val pillEnabled: Boolean,
        val onKeyguard: Boolean,
        val foregroundApp: ForegroundApp?,
        val dismissed: Set<String>,
    )

    private fun buildKeyguardNotifications(
        raw: List<IslandEvent>,
        activeNotifs: Map<String, ActiveNotificationModel>,
        enabledNonNotif: List<IslandEvent>,
        dismissed: Set<String>,
    ): List<IslandEvent.Notification> {
        if (activeNotifs.isEmpty() || !lockscreenUserManager.shouldShowLockscreenNotifications()) {
            keyguardFallbackNotifCache.clear()
            return emptyList()
        }

        val dedicatedNotifKeys = buildSet {
            for (event in enabledNonNotif) {
                when (event) {
                    is IslandEvent.Call -> add(event.sbn.key)
                    is IslandEvent.PromotedOngoing -> add(event.sbn.key)
                    is IslandEvent.Sports -> {
                        add(event.key)
                        event.sbn?.key?.let(::add)
                    }
                    is IslandEvent.NowPlaying -> {
                        add(event.key)
                        event.sbn?.key?.let(::add)
                    }
                    is IslandEvent.Timer -> repository.notification.timerNotifKey?.let(::add)
                    is IslandEvent.Stopwatch -> repository.notification.stopwatchNotifKey?.let(::add)
                    is IslandEvent.Alarm -> repository.notification.alarmNotifKey?.let(::add)
                    is IslandEvent.AudioRecording ->
                        repository.notification.audioRecordingNotifKey?.let(::add)
                    is IslandEvent.AospChip -> {
                        if (event.active.key.startsWith("callChip-")) {
                            add(event.active.key.removePrefix("callChip-"))
                        }
                    }
                    else -> Unit
                }
            }
        }

        val rawNotifsByKey = HashMap<String, IslandEvent.Notification>()
        for (event in raw) {
            if (event is IslandEvent.Notification) {
                rawNotifsByKey[event.sbn.key] = event
            }
        }

        val isLocked =
            keyguardStateController.isMethodSecure && !keyguardStateController.canDismissLockScreen()
        val currentUserId = lockscreenUserManager.currentUserId
        val retainedCacheKeys = HashSet<String>()
        val result = ArrayList<IslandEvent.Notification>(activeNotifs.size)
        for ((key, model) in activeNotifs) {
            if (model.isGroupSummary) continue
            if (key in dedicatedNotifKeys) continue
            if ("notification_$key" in dismissed) continue
            val entry = notifCollection.getEntry(key) ?: continue
            val sbn = entry.sbn
            val notif = sbn.notification ?: continue
            if (notif.flags and Notification.FLAG_GROUP_SUMMARY != 0) continue
            if (NotificationIslandManager.isMediaNotification(sbn)) {
                continue
            }
            if (shouldHideOnKeyguard(entry, sbn, notif, isLocked, currentUserId)) continue

            val baseEvent =
                rawNotifsByKey[key]?.takeIf { it.sbn === sbn }
                    ?: getOrBuildKeyguardNotification(key, sbn, retainedCacheKeys)
                    ?: continue
            val userId = resolveNotificationUserId(sbn, currentUserId)
            val shouldRedact =
                isLocked &&
                    notif.visibility == Notification.VISIBILITY_PRIVATE &&
                    !lockscreenUserManager.userAllowsPrivateNotificationsInPublic(userId)
            val appearance = settings.nowBarAppearance.value
            if (appearance.enabled && (baseEvent.id in hiddenNowBarEventIds || !appearance.shows(baseEvent))) continue
            val privateContent = shouldRedact || baseEvent.isRedacted ||
                (appearance.enabled && appearance.hideNotificationContent)
            result.add(if (privateContent) baseEvent.copy(
                isRedacted = true, title = null, text = null, senderName = null,
                senderIcon = null, conversationTitle = null, notificationImage = null,
                actions = emptyList(), replyAction = null, isConversation = false,
                isGroupConversation = false,
            ) else baseEvent)
        }
        keyguardFallbackNotifCache.keys.retainAll(retainedCacheKeys)
        return result
    }

    private fun getOrBuildKeyguardNotification(
        key: String,
        sbn: StatusBarNotification,
        retainedCacheKeys: MutableSet<String>,
    ): IslandEvent.Notification? {
        val cached = keyguardFallbackNotifCache[key]
        if (cached != null && cached.sbn === sbn) {
            retainedCacheKeys.add(key)
            return cached
        }
        val createdAt = sbn.postTime.takeIf { it > 0L } ?: System.currentTimeMillis()
        val built = repository.notification.buildNotificationEvent(sbn, createdAt = createdAt)
            ?: return null
        keyguardFallbackNotifCache[key] = built
        retainedCacheKeys.add(key)
        return built
    }

    private fun resolveNotificationUserId(sbn: StatusBarNotification, currentUserId: Int): Int =
        sbn.user.identifier.let { if (it == UserHandle.USER_ALL) currentUserId else it }

    private fun shouldHideOnKeyguard(
        entry: NotificationEntry,
        sbn: StatusBarNotification,
        notif: Notification,
        isLocked: Boolean,
        currentUserId: Int,
    ): Boolean {
        if (keyguardNotificationVisibilityProvider.shouldHideNotification(entry)) return true
        if (notif.visibility == Notification.VISIBILITY_SECRET) return true
        val userId = resolveNotificationUserId(sbn, currentUserId)
        return isLocked && !lockscreenUserManager.userAllowsNotificationsInPublic(userId)
    }

    private fun resolveByIdOrFallback(
        pinnedId: String?,
        events: List<IslandEvent>,
        current: IslandUiState,
    ): Int {
        if (pinnedId != null) {
            val idx = events.indexOfFirst { it.id == pinnedId }
            if (idx >= 0) return idx
        }
        return current.pinnedEventIndex.coerceAtMost(
            (events.size - 1).coerceAtLeast(0)
        )
    }

    private fun mapIndicationType(type: Int): IslandEvent.KeyguardIndication.IndicationType? =
        when (type) {
            KeyguardIndicationController.AX_TYPE_BIOMETRIC ->
                IslandEvent.KeyguardIndication.IndicationType.BIOMETRIC
            KeyguardIndicationController.AX_TYPE_TRANSIENT ->
                IslandEvent.KeyguardIndication.IndicationType.TRANSIENT
            KeyguardIndicationController.AX_TYPE_TRUST ->
                IslandEvent.KeyguardIndication.IndicationType.TRUST
            KeyguardIndicationController.AX_TYPE_DISCLOSURE ->
                IslandEvent.KeyguardIndication.IndicationType.DISCLOSURE
            KeyguardIndicationController.AX_TYPE_OWNER_INFO ->
                IslandEvent.KeyguardIndication.IndicationType.OWNER_INFO
            KeyguardIndicationController.AX_TYPE_ALIGNMENT ->
                IslandEvent.KeyguardIndication.IndicationType.ALIGNMENT
            KeyguardIndicationController.AX_TYPE_PERSISTENT_UNLOCK ->
                IslandEvent.KeyguardIndication.IndicationType.PERSISTENT_UNLOCK
            else -> null
        }
}

internal fun IslandEvent.supportsCircularChip(): Boolean =
    this !is IslandEvent.AudioRecording &&
        this !is IslandEvent.Timer &&
        this !is IslandEvent.Stopwatch &&
        !(this is IslandEvent.Sports && team2Name.isNotEmpty())
