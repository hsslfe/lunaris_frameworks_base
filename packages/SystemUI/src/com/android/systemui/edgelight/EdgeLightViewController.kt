/*
 * Copyright (C) 2025 The AxionAOSP Project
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
package com.android.systemui.edgelight

import android.app.Notification
import android.app.NotificationManager
import android.app.WallpaperManager
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Handler
import android.os.SystemClock
import android.os.UserHandle
import android.service.notification.NotificationListenerService.Ranking
import android.service.notification.StatusBarNotification
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.widget.FrameLayout
import com.android.internal.util.ContrastColorUtil
import com.android.internal.view.OneShotPreDrawListener
import com.android.settingslib.Utils
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.dagger.qualifiers.Main
import com.android.systemui.doze.DozeHost
import com.android.systemui.keyguard.WakefulnessLifecycle
import com.android.systemui.plugins.statusbar.StatusBarStateController
import com.android.systemui.settings.UserTracker
import com.android.systemui.statusbar.NotificationListener
import com.android.systemui.statusbar.StatusBarState
import com.android.systemui.statusbar.policy.ConfigurationController
import com.android.systemui.statusbar.policy.KeyguardStateController
import com.android.systemui.util.ScrimUtils
import java.util.concurrent.Executor
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

@SysUISingleton
class EdgeLightViewController @Inject constructor(
    private val context: Context,
    private val listener: NotificationListener,
    private val settingsRepo: EdgeLightSettingsRepository,
    private val windowManager: WindowManager,
    private val keyguardStateController: KeyguardStateController,
    private val statusBarStateController: StatusBarStateController,
    private val wakefulnessLifecycle: WakefulnessLifecycle,
    private val dozeHost: DozeHost,
    private val userTracker: UserTracker,
    configurationController: ConfigurationController,
    @Application private val scope: CoroutineScope,
    @Main private val mainDispatcher: CoroutineDispatcher,
    @Main private val mainHandler: Handler,
    @Main mainExecutor: Executor,
) : ScrimUtils.ScrimEventListener {
    private val edgeLightView = EdgeLightView(context)
    private val wallpaperManager = context.getSystemService(WallpaperManager::class.java)!!
    private var currentSettings = settingsRepo.currentSettings()
    private var lockscreenContainer: ViewGroup? = null
    private var overlayAdded = false
    private var auroraOverlay = false
    private var preDrawListener: OneShotPreDrawListener? = null
    private var ambientPulse = false
    private var requestGeneration = 0
    private var lastNotifColor = Utils.getColorAccentDefaultColor(context)
    private enum class Trigger { UNLOCK, CALL, NOTIFICATION }
    private data class AmbientAlert(val trigger: Trigger, val key: String, val time: Long)
    private var activeTrigger = Trigger.NOTIFICATION
    private var pendingAmbientAlert: AmbientAlert? = null
    private var activeNotificationKey: String? = null
    // Track the incoming notification through wakeup and CallStyle updates.
    private var ringingCallKey: String? = null
    private var pendingCallKey: String? = null
    private val notificationContents = LinkedHashMap<String, List<String?>>()
    private var keyguardWasShowing = keyguardStateController.isShowing
    private var unlockPending = false

    private val finishPulse = Runnable { stopPulse() }
    private val unlockPulse = Runnable { maybePulseOnUnlock() }
    private val refreshCall = Runnable { maybePulseForCall() }
    private val refreshAuroraOverlay = Runnable {
        if (isAuroraPulseContext()) {
            if (ambientPulse && !overlayAdded && edgeLightView.pulseRunning) {
                val key = activeNotificationKey
                val trigger = activeTrigger
                stopPulse()
                startLockscreenPulse(trigger, key)
            }
        } else if (auroraOverlay) {
            stopPulse()
        }
    }

    private val keyguardCallback = object : KeyguardStateController.Callback {
        override fun onKeyguardShowingChanged() {
            val showing = keyguardStateController.isShowing
            if (showing != keyguardWasShowing) {
                if (!isScreenCallPulse()) stopPulse()
                unlockPending = keyguardWasShowing && !showing
                keyguardWasShowing = showing
            }
            scheduleUnlockPulse()
        }

        override fun onKeyguardFadingAwayChanged() {
            if (keyguardStateController.isKeyguardFadingAway && !isScreenCallPulse()) stopPulse()
            scheduleUnlockPulse()
        }

        override fun onKeyguardGoingAwayChanged() {
            if (keyguardStateController.isKeyguardGoingAway && !isScreenCallPulse()) stopPulse()
            scheduleUnlockPulse()
        }
    }

    private val stateListener = object : StatusBarStateController.StateListener {
        override fun onStateChanged(newState: Int) {
            if (!isScreenCallPulse()) stopPulse()
            scheduleUnlockPulse()
            scheduleCallPulse()
        }

        override fun onDozingChanged(isDozing: Boolean) {
            stopPulse()
            if (isDozing) unlockPending = false
            scheduleUnlockPulse()
            scheduleCallPulse()
        }

        override fun onExpandedChanged(isExpanded: Boolean) {
            if (isExpanded && !keyguardStateController.isShowing && !isScreenCallPulse()) {
                stopPulse()
            }
            if (!isExpanded) scheduleUnlockPulse()
        }

        override fun onDreamingChanged(isDreaming: Boolean) {
            if (isDreaming) {
                unlockPending = false
                stopPulse()
            } else scheduleCallPulse()
        }
    }

    private val wakefulnessObserver = object : WakefulnessLifecycle.Observer {
        override fun onStartedGoingToSleep() {
            unlockPending = false
            pendingCallKey = null
            mainHandler.removeCallbacks(refreshCall)
            pendingAmbientAlert = null
            stopPulse()
        }

        override fun onStartedWakingUp() {
            pendingAmbientAlert = null
            stopPulse()
        }

        override fun onFinishedWakingUp() {
            scheduleUnlockPulse()
            scheduleCallPulse()
        }
    }

    private val userCallback = object : UserTracker.Callback {
        override fun onUserChanging(newUser: Int, userContext: Context) {
            unlockPending = false
            clearRingingCall()
            stopPulse()
        }

        override fun onUserChanged(newUser: Int, userContext: Context) {
            unlockPending = false
            clearRingingCall()
            stopPulse()
            pendingAmbientAlert = null
            notificationContents.clear()
            lastNotifColor = Utils.getColorAccentDefaultColor(context)
            applySettings(settingsRepo.currentSettings())
        }
    }

    private val configurationListener = object : ConfigurationController.ConfigurationListener {
        override fun onConfigChanged(newConfig: Configuration) {
            stopPulse()
            scheduleUnlockPulse()
            scheduleCallPulse()
        }
    }

    init {
        INSTANCE = this
        edgeLightView.onPulseFinished = {
            val generation = requestGeneration
            mainHandler.post {
                if (generation == requestGeneration && !edgeLightView.pulseRunning) stopPulse()
            }
        }
        edgeLightView.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) {}

            override fun onViewDetachedFromWindow(view: View) {
                if (overlayAdded) {
                    val generation = requestGeneration
                    mainHandler.post {
                        if (generation == requestGeneration && !edgeLightView.isAttachedToWindow) stopPulse()
                    }
                }
            }
        })
        ScrimUtils.get().addListener(this)
        keyguardStateController.addCallback(keyguardCallback)
        statusBarStateController.addCallback(stateListener)
        wakefulnessLifecycle.addObserver(wakefulnessObserver)
        userTracker.addCallback(userCallback, mainExecutor)
        configurationController.addCallback(configurationListener)
        dozeHost.addCallback(object : DozeHost.Callback {
            override fun onAuroraPulseChanged() {
                mainHandler.removeCallbacks(refreshAuroraOverlay)
                mainHandler.post(refreshAuroraOverlay)
            }
        })
        applySettings(currentSettings)
        scope.launch(mainDispatcher) { settingsRepo.settingsFlow.collect { applySettings(it) } }
    }

    fun attachToLockscreen(container: ViewGroup) {
        // A ringing call uses a screen overlay, not the lockscreen view hierarchy.
        if (isScreenCallPulse()) {
            lockscreenContainer = container
            return
        }
        stopPulse()
        lockscreenContainer = container
        attachLockscreenView()
        scheduleCallPulse()
    }

    private fun attachLockscreenView() {
        val container = lockscreenContainer ?: return
        if (edgeLightView.parent === container) return
        (edgeLightView.parent as? ViewGroup)?.removeView(edgeLightView)
        container.addView(edgeLightView, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
    }

    private fun applySettings(settings: EdgeLightSettings) {
        if (settings != currentSettings) {
            unlockPending = false
            stopPulse()
        }
        currentSettings = settings
        if (!enabled(Trigger.CALL)) clearRingingCall()
        edgeLightView.apply {
            userStrokeWidth = settings.strokeWidth
            edgeStyle = settings.edgeStyle
            edgeSide = settings.side
            animationEffect = settings.animationEffect
            userSpread = settings.spread
            userIntensity = settings.intensity
            animationSpeed = settings.animationSpeed
            designLength = settings.designLength
            designSize = settings.designSize
            designDensity = settings.designDensity
            animationDirection = settings.animationDirection
        }
        updateColor()
        scheduleCallPulse()
    }

    private fun getColor(): Int = when (currentSettings.colorMode) {
        COLOR_MODE_CUSTOM -> currentSettings.customColor
        COLOR_MODE_WALLPAPER -> wallpaperManager.getWallpaperColors(WallpaperManager.FLAG_SYSTEM)
            ?.primaryColor?.toArgb() ?: Utils.getColorAccentDefaultColor(context)
        COLOR_MODE_NOTIFICATION -> lastNotifColor
        else -> Utils.getColorAccentDefaultColor(context)
    }

    private fun updateColor() {
        edgeLightView.paintColor = getColor()
        edgeLightView.rainbow = currentSettings.colorMode == COLOR_MODE_RAINBOW
    }

    private fun isUnlockedContext(): Boolean =
        currentSettings.showWhenUnlocked &&
            wakefulnessLifecycle.wakefulness == WakefulnessLifecycle.WAKEFULNESS_AWAKE &&
            !keyguardStateController.isShowing &&
            !keyguardStateController.isKeyguardGoingAway &&
            !keyguardStateController.isKeyguardFadingAway &&
            !statusBarStateController.isDozing &&
            !statusBarStateController.isDreaming &&
            statusBarStateController.state == StatusBarState.SHADE &&
            !statusBarStateController.isExpanded

    // Incoming calls are allowed on both visible screen states regardless of
    // the normal display mode, including a full-screen incoming call activity.
    private fun canShowCallOverlay(): Boolean =
        wakefulnessLifecycle.wakefulness == WakefulnessLifecycle.WAKEFULNESS_AWAKE &&
            !statusBarStateController.isDozing && !statusBarStateController.isDreaming

    private fun isScreenCallPulse(): Boolean =
        overlayAdded && !auroraOverlay && activeTrigger == Trigger.CALL

    private fun clearRingingCall() {
        ringingCallKey = null
        pendingCallKey = null
        mainHandler.removeCallbacks(refreshCall)
        if (pendingAmbientAlert?.trigger == Trigger.CALL) pendingAmbientAlert = null
    }

    private fun endRingingCall(key: String) {
        if (ringingCallKey != key && pendingCallKey != key) return
        clearRingingCall()
        if (activeTrigger == Trigger.CALL && activeNotificationKey == key) stopPulse()
    }

    private fun scheduleCallPulse() {
        mainHandler.removeCallbacks(refreshCall)
        if (enabled(Trigger.CALL) && canShowCallOverlay() &&
            (pendingCallKey != null || (ringingCallKey != null && currentSettings.callPulseWhileRinging))) {
            mainHandler.post(refreshCall)
        }
    }

    private fun maybePulseForCall() {
        if (!enabled(Trigger.CALL) || !canShowCallOverlay()) return
        val key = pendingCallKey ?: ringingCallKey?.takeIf { currentSettings.callPulseWhileRinging }
            ?: return
        pendingCallKey = null
        if (isScreenCallPulse() && activeNotificationKey == key &&
            (preDrawListener != null || edgeLightView.pulseRunning)) return
        if (auroraOverlay || ambientPulse) stopPulse()
        requestUnlockedPulse(Trigger.CALL, key)
    }

    private fun enabled(trigger: Trigger): Boolean = currentSettings.isEnabled && when (trigger) {
        Trigger.UNLOCK -> currentSettings.triggerUnlock
        Trigger.CALL -> currentSettings.triggerCall
        Trigger.NOTIFICATION -> currentSettings.triggerNotification
    }

    private fun pulseCount(trigger: Trigger): Int = when (trigger) {
        Trigger.UNLOCK -> currentSettings.unlockPulseCount
        Trigger.CALL -> currentSettings.callPulseCount
        Trigger.NOTIFICATION -> currentSettings.notificationPulseCount
    }

    private fun scheduleUnlockPulse() {
        mainHandler.removeCallbacks(unlockPulse)
        if (unlockPending && enabled(Trigger.UNLOCK) && currentSettings.showWhenUnlocked) {
            mainHandler.postDelayed(unlockPulse, UNLOCK_SETTLE_DELAY_MS)
        } else if (!enabled(Trigger.UNLOCK) || !currentSettings.showWhenUnlocked) {
            unlockPending = false
        }
    }

    private fun maybePulseOnUnlock() {
        if (!unlockPending) return
        if (!enabled(Trigger.UNLOCK) || !currentSettings.showWhenUnlocked) {
            unlockPending = false
            return
        }
        if (!isUnlockedContext()) return
        if (isScreenCallPulse() || pendingCallKey != null) {
            unlockPending = false
            return
        }
        requestUnlockedPulse(Trigger.UNLOCK)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.userId != UserHandle.USER_ALL &&
            userTracker.userProfiles.none { it.id == sbn.userId }) return
        val notification = sbn.notification
        val callType = notification.extras.getInt(Notification.EXTRA_CALL_TYPE, 0)
        val isCall = notification.category == Notification.CATEGORY_CALL || callType in 1..3
        val incoming = callType == Notification.CallStyle.CALL_TYPE_INCOMING ||
            (callType == 0 && isCall && notification.fullScreenIntent != null)
        // Answered calls update CallStyle to ONGOING (often with the same key).
        // Stop immediately, even if the visible notification text did not change.
        if (!incoming) endRingingCall(sbn.key)
        if (isCall && !incoming) return
        val trigger = if (incoming) Trigger.CALL else Trigger.NOTIFICATION
        val contents = listOf(
            notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
            notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
            notification.extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString(),
        )
        val previous = notificationContents.put(sbn.key, contents)
        if (notificationContents.size > MAX_TRACKED_NOTIFICATIONS) {
            notificationContents.remove(notificationContents.keys.first())
        }
        if (!currentSettings.isEnabled) return

        val color = notification.color
        lastNotifColor = if (color == Color.TRANSPARENT || ContrastColorUtil.isColorDark(color)) {
            Utils.getColorAccentDefaultColor(context)
        } else color

        if (trigger == Trigger.CALL) {
            if (ringingCallKey == sbn.key || notification.isGroupSummary) return
        } else if (previous == contents ||
            (previous != null && notification.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0) ||
            sbn.isOngoing || notification.isGroupSummary) return
        val ranking = Ranking()
        if (listener.currentRanking?.getRanking(sbn.key, ranking) != true ||
            ranking.importance < NotificationManager.IMPORTANCE_DEFAULT || ranking.isSuspended ||
            !ranking.matchesInterruptionFilter() ||
            ranking.suppressedVisualEffects and (
                NotificationManager.Policy.SUPPRESSED_EFFECT_PEEK or
                    NotificationManager.Policy.SUPPRESSED_EFFECT_LIGHTS
            ) != 0) return
        if (trigger == Trigger.CALL && enabled(trigger)) {
            ringingCallKey = sbn.key
            pendingCallKey = sbn.key
            scheduleCallPulse()
            if (!statusBarStateController.isDozing) return
        } else if (isScreenCallPulse()) return
        if (statusBarStateController.isDozing) {
            // Retain the cause for the real notification-driven doze pulse; never wake the device here.
            pendingAmbientAlert = AmbientAlert(trigger, sbn.key, SystemClock.uptimeMillis())
            if ((currentSettings.showOnLockscreen || trigger == Trigger.CALL) &&
                currentSettings.colorMode == COLOR_MODE_NOTIFICATION) {
                updateColor()
            }
            return
        }
        if (!enabled(trigger)) return
        if (isUnlockedContext()) {
            requestUnlockedPulse(trigger, sbn.key)
        } else if (wakefulnessLifecycle.wakefulness == WakefulnessLifecycle.WAKEFULNESS_AWAKE) {
            startLockscreenPulse(trigger, sbn.key)
        }
    }

    private fun requestUnlockedPulse(trigger: Trigger, notificationKey: String? = null) {
        if (!enabled(trigger) ||
            !(if (trigger == Trigger.CALL) canShowCallOverlay() else isUnlockedContext())) return
        if (trigger != Trigger.CALL && isScreenCallPulse()) return
        unlockPending = false
        mainHandler.removeCallbacks(unlockPulse)
        activeTrigger = trigger
        activeNotificationKey = notificationKey
        if (overlayAdded) {
            if (preDrawListener == null && edgeLightView.isAttachedToWindow) startPulse()
            return
        }
        showOverlayPulse(requestGeneration)
    }

    private fun isAuroraPulseContext(): Boolean =
        (currentSettings.showOnLockscreen || enabled(Trigger.CALL) && activeTrigger == Trigger.CALL) &&
            statusBarStateController.isDozing &&
            dozeHost.auroraPulseBrightness >= 0f &&
            !keyguardStateController.isKeyguardGoingAway &&
            !keyguardStateController.isKeyguardFadingAway

    private fun showOverlayPulse(generation: Int, forAurora: Boolean = false) {
        auroraOverlay = forAurora
        (edgeLightView.parent as? ViewGroup)?.removeView(edgeLightView)
        edgeLightView.alpha = 0f
        edgeLightView.visible = true
        preDrawListener = OneShotPreDrawListener.add(edgeLightView) {
            preDrawListener = null
            if (generation == requestGeneration) {
                val allowed = if (forAurora) isAuroraPulseContext()
                    else if (activeTrigger == Trigger.CALL) canShowCallOverlay()
                    else isUnlockedContext()
                if (overlayAdded && edgeLightView.isAttachedToWindow && allowed && enabled(activeTrigger)) {
                    startPulse()
                } else {
                    stopPulse()
                }
            }
        }
        edgeLightView.requestLayout()
        val params = LayoutParams(
            LayoutParams.MATCH_PARENT,
            LayoutParams.MATCH_PARENT,
            LayoutParams.TYPE_SECURE_SYSTEM_OVERLAY,
            LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCHABLE or
                LayoutParams.FLAG_NOT_TOUCH_MODAL or LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            title = "EdgeLighting"
            layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            fitInsetsTypes = 0
            softInputMode = LayoutParams.SOFT_INPUT_ADJUST_NOTHING
            setTrustedOverlay()
        }
        try {
            windowManager.addView(edgeLightView, params)
            overlayAdded = true
            mainHandler.removeCallbacks(finishPulse)
            mainHandler.postDelayed(finishPulse, WINDOW_TIMEOUT_MS)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Unable to add edge lighting window", e)
            stopPulse()
            attachLockscreenView()
        }
    }

    private fun stopPulse() {
        requestGeneration++
        mainHandler.removeCallbacks(unlockPulse)
        mainHandler.removeCallbacks(finishPulse)
        preDrawListener?.removeListener()
        preDrawListener = null
        edgeLightView.pulseRunning = false
        edgeLightView.repeatPulseWhileRinging = false
        ambientPulse = false
        auroraOverlay = false
        activeNotificationKey = null
        activeTrigger = Trigger.NOTIFICATION
        if (overlayAdded) {
            overlayAdded = false
            try {
                windowManager.removeViewImmediate(edgeLightView)
            } catch (e: IllegalArgumentException) {
                Log.w(TAG, "Edge lighting window was already removed", e)
            }
            attachLockscreenView()
        }
    }

    override fun onDozePulseChanged(pulsing: Boolean, notificationPulse: Boolean) {
        if (!pulsing) {
            pendingAmbientAlert = null
            if (ambientPulse) stopPulse()
        } else if (notificationPulse && statusBarStateController.isDozing) {
            val alert = pendingAmbientAlert?.takeIf {
                SystemClock.uptimeMillis() - it.time <= AMBIENT_ALERT_MAX_AGE_MS
            }
            pendingAmbientAlert = null
            startLockscreenPulse(alert?.trigger ?: Trigger.NOTIFICATION, alert?.key)
        }
    }

    private fun startLockscreenPulse(trigger: Trigger, notificationKey: String? = null) {
        if (!enabled(trigger) || (trigger != Trigger.CALL && !currentSettings.showOnLockscreen) ||
            (!keyguardStateController.isShowing && !statusBarStateController.isDozing) ||
            keyguardStateController.isKeyguardGoingAway ||
            keyguardStateController.isKeyguardFadingAway ||
            (statusBarStateController.isDreaming && !statusBarStateController.isDozing) ||
            overlayAdded) return
        activeTrigger = trigger
        if (isAuroraPulseContext()) {
            activeNotificationKey = notificationKey
            ambientPulse = true
            showOverlayPulse(requestGeneration, forAurora = true)
            return
        }
        if (edgeLightView.parent !== lockscreenContainer || !edgeLightView.isAttachedToWindow) return
        activeNotificationKey = notificationKey
        ambientPulse = statusBarStateController.isDozing
        startPulse()
    }

    private fun startPulse() {
        mainHandler.removeCallbacks(finishPulse)
        edgeLightView.pulseRunning = false
        if (!enabled(activeTrigger)) return
        edgeLightView.userPulseCount = pulseCount(activeTrigger)
        // Only the visible incoming call overlay repeats. Doze retains its existing duration.
        edgeLightView.repeatPulseWhileRinging = activeTrigger == Trigger.CALL && !ambientPulse &&
            currentSettings.callPulseWhileRinging && ringingCallKey != null &&
            ringingCallKey == activeNotificationKey
        updateColor()
        edgeLightView.pulseRunning = true
    }

    override fun onScreenTurnedOff() {
        unlockPending = false
        mainHandler.removeCallbacks(refreshCall)
        stopPulse()
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        notificationContents.remove(sbn.key)
        endRingingCall(sbn.key)
        if (pendingAmbientAlert?.key == sbn.key) pendingAmbientAlert = null
        if (activeNotificationKey == sbn.key) stopPulse()
    }

    companion object {
        private const val TAG = "EdgeLightViewController"
        private const val MAX_TRACKED_NOTIFICATIONS = 64
        private const val UNLOCK_SETTLE_DELAY_MS = 200L
        private const val AMBIENT_ALERT_MAX_AGE_MS = 3000L
        private const val WINDOW_TIMEOUT_MS = 2000L
        private const val COLOR_MODE_NOTIFICATION = "notification"
        private const val COLOR_MODE_WALLPAPER = "wallpaper"
        private const val COLOR_MODE_CUSTOM = "custom"
        private const val COLOR_MODE_RAINBOW = "rainbow"

        @Volatile private var INSTANCE: EdgeLightViewController? = null

        @JvmStatic
        fun get(context: Context): EdgeLightViewController = INSTANCE
            ?: throw IllegalStateException("EdgeLightViewController not initialized")
    }
}
