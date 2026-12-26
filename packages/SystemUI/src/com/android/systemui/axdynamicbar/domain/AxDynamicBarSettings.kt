package com.android.systemui.axdynamicbar.domain

import android.database.ContentObserver
import android.os.Handler
import android.os.UserHandle
import android.provider.Settings
import android.provider.Settings.Global
import android.service.notification.StatusBarNotification
import com.android.systemui.islandevents.shared.CallNotificationInfo
import com.android.systemui.islandevents.domain.DuplicateMediaActivityFilter
import com.android.systemui.islandevents.model.IslandEvent
import com.android.systemui.axdynamicbar.shared.EVENT_TYPE_IDS
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Main
import com.android.systemui.media.controls.shared.MediaSeekBarStyle
import com.android.systemui.media.controls.shared.MediaSeekBarSettings
import com.android.systemui.media.remedia.shared.model.MediaPlayerAppearance
import com.android.systemui.media.remedia.shared.model.LockscreenMediaStyle
import com.android.systemui.plugins.statusbar.StatusBarStateController
import com.android.systemui.settings.UserTracker
import com.android.systemui.statusbar.StatusBarState
import com.android.systemui.util.settings.GlobalSettings
import com.android.systemui.util.settings.SecureSettings
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray

@SysUISingleton
class AxDynamicBarSettings @Inject constructor(
    @Main private val mainHandler: Handler,
    private val secureSettings: SecureSettings,
    private val context: android.content.Context,
    private val globalSettings: GlobalSettings,
    private val userTracker: UserTracker,
    private val statusBarStateController: StatusBarStateController,
) {
    companion object {
        internal fun resolveKeyguardColorOsMode(
            keyguardEnabled: Boolean,
            colorOsEnabled: Boolean,
            nowBar: AxLockscreenNowBarSettings,
        ): Boolean = if (nowBar.enabled) nowBar.colorOsSwipeUp
            else keyguardEnabled && colorOsEnabled

        const val KEY_ENABLED = "ax_dynamic_bar_enabled"
        const val KEY_EVENTS = "ax_dynamic_bar_events"
        const val KEY_KEYGUARD_ENABLED = "ax_dynamic_bar_lockscreen_enabled"
        const val KEY_KEYGUARD_EVENTS = "ax_dynamic_bar_lockscreen_events"
        private const val KEY_LEGACY_KEYGUARD_ENABLED = "ax_dynamic_bar_keyguard_enabled"
        const val KEY_KEYGUARD_MUSIC_PILL_ENABLED = "ax_dynamic_bar_keyguard_music_pill"
        const val KEY_KEYGUARD_COLOROS_STYLE = "ax_dynamic_bar_keyguard_coloros_style"
        const val KEY_KEYGUARD_COLOROS_DIM = "ax_dynamic_bar_keyguard_coloros_dim"
        const val KEY_KEYGUARD_COLOROS_DIM_AMOUNT = "ax_dynamic_bar_keyguard_coloros_dim_amount"
        private const val DEFAULT_COLOROS_DIM_AMOUNT = 75
        const val KEY_KEYGUARD_BATTERY_CHIP_MODE = "ax_dynamic_bar_keyguard_battery_chip_mode"
        const val KEY_CHIP_STYLE = "ax_dynamic_bar_chip_style"
        private const val KEY_MEDIA_SEEKBAR_STYLE = MediaSeekBarStyle.DYNAMIC_SETTING
        private const val KEY_MEDIA_PLAYER_STYLE = "ax_dynamic_bar_media_player_style"
        private const val KEY_MEDIA_PLAYER_APPEARANCE = "ax_dynamic_bar_media_player_appearance"
        const val KEY_STATUS_BAR_BLUR = "ax_dynamic_bar_status_bar_blur"
        const val KEY_COMPACT_NOTIFICATIONS = "ax_dynamic_bar_compact_notifications"
        private const val KEY_HIDE_DUPLICATE_MEDIA = DuplicateMediaActivityFilter.SETTING_KEY
    }

    private val contentResolver = context.contentResolver

    private val _nowBarAppearance =
        MutableStateFlow(AxLockscreenNowBarSettings.read(contentResolver, userTracker.userId))
    val nowBarAppearance: StateFlow<AxLockscreenNowBarSettings> =
        _nowBarAppearance.asStateFlow()

    private val _isEnabled = MutableStateFlow(false)
    @get:JvmName("getIsEnabled") val isEnabled: StateFlow<Boolean> = _isEnabled.asStateFlow()

    private val _isKeyguardEnabled = MutableStateFlow(false)
    val isKeyguardEnabled: StateFlow<Boolean> = _isKeyguardEnabled.asStateFlow()

    private val _isKeyguardMusicPillEnabled = MutableStateFlow(false)
    val isKeyguardMusicPillEnabled: StateFlow<Boolean> = _isKeyguardMusicPillEnabled.asStateFlow()

    private val _isKeyguardColorOsStyleEnabled = MutableStateFlow(false)
    val isKeyguardColorOsStyleEnabled: StateFlow<Boolean> =
        _isKeyguardColorOsStyleEnabled.asStateFlow()

    // A single snapshot keeps the toggle and intensity consistent during user changes.
    private val _keyguardColorOsDim = MutableStateFlow(false to DEFAULT_COLOROS_DIM_AMOUNT)
    val keyguardColorOsDim: StateFlow<Pair<Boolean, Int>> = _keyguardColorOsDim.asStateFlow()

    private val _keyguardBatteryChipMode = MutableStateFlow(1)
    val keyguardBatteryChipMode: StateFlow<Int> = _keyguardBatteryChipMode.asStateFlow()

    private val _seekBarStyle = MutableStateFlow(MediaSeekBarStyle.DEFAULT)
    val seekBarStyle: StateFlow<MediaSeekBarStyle> = _seekBarStyle.asStateFlow()
    private val _mediaPlayerStyle = MutableStateFlow(LockscreenMediaStyle.DEFAULT)
    val mediaPlayerStyle = _mediaPlayerStyle.asStateFlow()
    private val _mediaPlayerAppearance = MutableStateFlow(MediaPlayerAppearance.BLURRED_ALBUM_IMAGE)
    val mediaPlayerAppearance = _mediaPlayerAppearance.asStateFlow()
    
    private val _statusBarBlur = MutableStateFlow(true)
    val statusBarBlur: StateFlow<Boolean> = _statusBarBlur.asStateFlow()

    private val _chipStyle = MutableStateFlow(0)
    val chipStyle: StateFlow<Int> = _chipStyle.asStateFlow()

    private val _hideDuplicateMedia = MutableStateFlow(true)
    val hideDuplicateMedia: StateFlow<Boolean> = _hideDuplicateMedia.asStateFlow()

    private val _compactNotifications = MutableStateFlow(true)
    val compactNotifications: StateFlow<Boolean> = _compactNotifications.asStateFlow()

    private val _isHeadsUpEnabled = MutableStateFlow(true)
    val isHeadsUpEnabled: StateFlow<Boolean> = _isHeadsUpEnabled.asStateFlow()

    private val _disabledEventTypes = MutableStateFlow<Set<String>>(emptySet())
    val disabledEventTypes: StateFlow<Set<String>> = _disabledEventTypes.asStateFlow()

    private val _keyguardDisabledEventTypes = MutableStateFlow<Set<String>>(emptySet())
    val keyguardDisabledEventTypes: StateFlow<Set<String>> =
        _keyguardDisabledEventTypes.asStateFlow()

    init {
        refresh()
    }

    private val settingsObserver =
        object : ContentObserver(mainHandler) {
            override fun onChange(selfChange: Boolean) {
                refresh()
            }
        }

    // Slider changes only refresh the dim setting, not media/event configuration.
    private val dimObserver = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean) {
            refreshColorOsDim()
        }
    }

    private var initialized = false
    private val userCallback = object : UserTracker.Callback {
        override fun onUserChanged(newUser: Int, userContext: android.content.Context) {
            refresh()
        }
    }

    fun init() {
        if (initialized) return
        initialized = true
        userTracker.addCallback(userCallback, context.mainExecutor)
        refresh()
        secureSettings.registerContentObserverForUserSync(
            KEY_ENABLED,
            false,
            settingsObserver,
            UserHandle.USER_ALL,
        )
        secureSettings.registerContentObserverForUserSync(
            KEY_EVENTS,
            false,
            settingsObserver,
            UserHandle.USER_ALL,
        )
        secureSettings.registerContentObserverForUserSync(
            KEY_KEYGUARD_ENABLED,
            false,
            settingsObserver,
            UserHandle.USER_ALL,
        )
        secureSettings.registerContentObserverForUserSync(
            KEY_KEYGUARD_EVENTS,
            false,
            settingsObserver,
            UserHandle.USER_ALL,
        )
        secureSettings.registerContentObserverForUserSync(
            KEY_KEYGUARD_MUSIC_PILL_ENABLED,
            false,
            settingsObserver,
            UserHandle.USER_ALL,
        )
        secureSettings.registerContentObserverForUserSync(
            KEY_KEYGUARD_COLOROS_STYLE,
            false,
            settingsObserver,
            UserHandle.USER_ALL,
        )
        for (key in listOf(KEY_KEYGUARD_COLOROS_DIM, KEY_KEYGUARD_COLOROS_DIM_AMOUNT)) {
            secureSettings.registerContentObserverForUserSync(
                key, false, dimObserver, UserHandle.USER_ALL,
            )
        }
        secureSettings.registerContentObserverForUserSync(
            KEY_KEYGUARD_BATTERY_CHIP_MODE,
            false,
            settingsObserver,
            UserHandle.USER_ALL,
        )
        secureSettings.registerContentObserverForUserSync(
            KEY_STATUS_BAR_BLUR,
            false,
            settingsObserver,
            UserHandle.USER_ALL,
        )
        secureSettings.registerContentObserverForUserSync(
            KEY_CHIP_STYLE,
            false,
            settingsObserver,
            UserHandle.USER_ALL,
        )
        contentResolver.registerContentObserver(
            Settings.System.getUriFor(KEY_MEDIA_SEEKBAR_STYLE),
            false,
            settingsObserver,
            UserHandle.USER_ALL,
        )
        contentResolver.registerContentObserver(
            Settings.Secure.getUriFor(MediaSeekBarStyle.animationKey(KEY_MEDIA_SEEKBAR_STYLE)),
            false, settingsObserver, UserHandle.USER_ALL,
        )
        for (key in listOf(KEY_MEDIA_PLAYER_STYLE, KEY_MEDIA_PLAYER_APPEARANCE,
            KEY_HIDE_DUPLICATE_MEDIA)) {
            contentResolver.registerContentObserver(
                Settings.System.getUriFor(key), false, settingsObserver, UserHandle.USER_ALL,
            )
        }
        for (key in AxLockscreenNowBarSettings.KEYS) {
            contentResolver.registerContentObserver(
                Settings.System.getUriFor(key), false, settingsObserver, UserHandle.USER_ALL,
            )
        }
        secureSettings.registerContentObserverForUserSync(
            KEY_COMPACT_NOTIFICATIONS,
            false,
            settingsObserver,
            UserHandle.USER_ALL,
        )
        globalSettings.registerContentObserverSync(
            Global.HEADS_UP_NOTIFICATIONS_ENABLED,
            false,
            settingsObserver,
        )
    }

    fun destroy() {
        if (!initialized) return
        initialized = false
        userTracker.removeCallback(userCallback)
        secureSettings.getContentResolver().unregisterContentObserver(settingsObserver)
        secureSettings.getContentResolver().unregisterContentObserver(dimObserver)
        contentResolver.unregisterContentObserver(settingsObserver)
        globalSettings.getContentResolver().unregisterContentObserver(settingsObserver)
    }

    private fun refreshColorOsDim() {
        val enabled = secureSettings.getIntForUser(
            KEY_KEYGUARD_COLOROS_DIM, 0, UserHandle.USER_CURRENT,
        ) != 0
        val amount = secureSettings.getIntForUser(
            KEY_KEYGUARD_COLOROS_DIM_AMOUNT, DEFAULT_COLOROS_DIM_AMOUNT, UserHandle.USER_CURRENT,
        ).coerceIn(0, 100)
        _keyguardColorOsDim.value = enabled to amount
    }

    private fun refresh() {
        refreshColorOsDim()
        _nowBarAppearance.value =
            AxLockscreenNowBarSettings.read(contentResolver, userTracker.userId)
        if (secureSettings.getStringForUser(KEY_KEYGUARD_ENABLED, UserHandle.USER_CURRENT) == null) {
            val wasEnabled =
                secureSettings.getIntForUser(KEY_ENABLED, 0, UserHandle.USER_CURRENT) == 1 &&
                    secureSettings.getIntForUser(
                        KEY_LEGACY_KEYGUARD_ENABLED, 1, UserHandle.USER_CURRENT,
                    ) == 1
            secureSettings.putIntForUser(
                KEY_KEYGUARD_ENABLED, if (wasEnabled) 1 else 0, UserHandle.USER_CURRENT,
            )
        }
        if (secureSettings.getStringForUser(KEY_KEYGUARD_EVENTS, UserHandle.USER_CURRENT) == null) {
            secureSettings.putStringForUser(
                KEY_KEYGUARD_EVENTS,
                secureSettings.getStringForUser(KEY_EVENTS, UserHandle.USER_CURRENT) ?: "",
                UserHandle.USER_CURRENT,
            )
        }
        _isEnabled.value =
            secureSettings.getIntForUser(KEY_ENABLED, 0, UserHandle.USER_CURRENT) == 1
        _isKeyguardEnabled.value =
            secureSettings.getIntForUser(KEY_KEYGUARD_ENABLED, 0, UserHandle.USER_CURRENT) == 1
        _keyguardBatteryChipMode.value =
            secureSettings.getIntForUser(KEY_KEYGUARD_BATTERY_CHIP_MODE, 1, UserHandle.USER_CURRENT)
        _isKeyguardMusicPillEnabled.value =
            secureSettings.getIntForUser(KEY_KEYGUARD_MUSIC_PILL_ENABLED, 0, UserHandle.USER_CURRENT) == 1
        _isKeyguardColorOsStyleEnabled.value =
            secureSettings.getIntForUser(KEY_KEYGUARD_COLOROS_STYLE, 0, UserHandle.USER_CURRENT) == 1
        _statusBarBlur.value =
            secureSettings.getIntForUser(KEY_STATUS_BAR_BLUR, 1, UserHandle.USER_CURRENT) == 1
        _chipStyle.value =
            secureSettings.getIntForUser(KEY_CHIP_STYLE, 0, UserHandle.USER_CURRENT)
        _seekBarStyle.value = MediaSeekBarSettings.read(context, KEY_MEDIA_SEEKBAR_STYLE, userTracker.userId)
        _mediaPlayerStyle.value = LockscreenMediaStyle.fromSetting(Settings.System.getIntForUser(
            contentResolver, KEY_MEDIA_PLAYER_STYLE, 0, userTracker.userId,
        ))
        _mediaPlayerAppearance.value = MediaPlayerAppearance.fromSetting(Settings.System.getIntForUser(
            contentResolver, KEY_MEDIA_PLAYER_APPEARANCE, 1, userTracker.userId,
        ))
        _hideDuplicateMedia.value = Settings.System.getIntForUser(
            contentResolver, KEY_HIDE_DUPLICATE_MEDIA, 1, userTracker.userId,
        ) != 0
        _compactNotifications.value =
            secureSettings.getIntForUser(KEY_COMPACT_NOTIFICATIONS, 1, UserHandle.USER_CURRENT) == 1
        _isHeadsUpEnabled.value =
            globalSettings.getInt(Global.HEADS_UP_NOTIFICATIONS_ENABLED, 1) == 1

        _disabledEventTypes.value = readDisabledEvents(KEY_EVENTS)
        _keyguardDisabledEventTypes.value = readDisabledEvents(KEY_KEYGUARD_EVENTS)
    }

    private fun readDisabledEvents(key: String): Set<String> {
        val json = secureSettings.getStringForUser(key, UserHandle.USER_CURRENT) ?: ""
        return try {
            if (json.isBlank()) emptySet()
            else {
                val arr = JSONArray(json)
                (0 until arr.length()).mapNotNull { arr.optString(it) }.toSet()
            }
        } catch (_: Exception) {
            emptySet()
        }
    }

    fun isEventEnabled(event: IslandEvent, onKeyguard: Boolean = false): Boolean {
        val typeId = when {
            event is IslandEvent.NowPlaying -> "media"
            event is IslandEvent.AospChip && event.active.key.startsWith("callChip-") -> "call"
            event is IslandEvent.KeyguardIndication &&
                event.indicationType == IslandEvent.KeyguardIndication.IndicationType.BIOMETRIC ->
                "biometric_unlock"
            else -> EVENT_TYPE_IDS[event::class.java] ?: return true
        }
        val disabled = if (onKeyguard) _keyguardDisabledEventTypes.value else _disabledEventTypes.value
        return typeId !in disabled
    }

    fun isKeyguardBiometricUnlockEventsActive(): Boolean =
        _isKeyguardEnabled.value && "biometric_unlock" !in _keyguardDisabledEventTypes.value

    fun isNotificationEventsActive(): Boolean =
        _isEnabled.value && statusBarStateController.state == StatusBarState.SHADE &&
            "notification" !in _disabledEventTypes.value

    fun isKeyguardNotificationEventsActive(): Boolean =
        statusBarStateController.state == StatusBarState.KEYGUARD &&
            if (nowBarAppearance.value.enabled) {
                isNowBarNotificationEnabled()
            } else {
                _isKeyguardEnabled.value && "notification" !in _keyguardDisabledEventTypes.value
            }

    val isKeyguardColorOsActive: Boolean
        get() = resolveKeyguardColorOsMode(
            _isKeyguardEnabled.value, _isKeyguardColorOsStyleEnabled.value, nowBarAppearance.value,
        )

    fun isNowBarNotificationEnabled(): Boolean =
        nowBarAppearance.value.let { it.enabled && it.notifications }

    fun shouldSuppressHeadsUp(notification: StatusBarNotification): Boolean {
        if (CallNotificationInfo.from(notification) != null) {
            return when (statusBarStateController.state) {
                StatusBarState.KEYGUARD ->
                    _isKeyguardEnabled.value && "call" !in _keyguardDisabledEventTypes.value
                StatusBarState.SHADE -> _isEnabled.value && "call" !in _disabledEventTypes.value
                else -> false
            }
        }
        return isNotificationEventsActive()
    }

    fun isAnyBarEnabled(): Boolean = _isEnabled.value || _isKeyguardEnabled.value

    fun isEventSourceNeeded(typeId: String): Boolean =
        (_isEnabled.value && typeId !in _disabledEventTypes.value) ||
            (_isKeyguardEnabled.value && typeId !in _keyguardDisabledEventTypes.value)
}
