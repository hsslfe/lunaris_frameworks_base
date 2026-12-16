/*
 * Copyright (C) 2024-2025 Lunaris AOSP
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
package com.android.systemui.charging

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Resources
import android.database.ContentObserver
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.UserHandle
import android.provider.Settings
import android.view.View
import com.android.internal.util.lunaris.ThemeUtils
import com.android.settingslib.charging.RrChargingStyles
import com.android.systemui.dagger.qualifiers.Background
import com.android.systemui.settings.UserTracker
import java.util.concurrent.Executor
import android.os.BatteryManager
import android.util.Log
import android.widget.FrameLayout
import com.android.settingslib.Utils
import com.android.settingslib.charging.ChargingAnimationView
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.util.ScrimUtils
import com.android.systemui.res.R
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import javax.inject.Inject

@SysUISingleton
class ChargingAnimationViewController
@Inject
constructor(
    private val context: Context,
    @Background loader: Executor,
    private val users: UserTracker,
) : ScrimUtils.ScrimEventListener {

    private val chargingView = ChargingAnimationView(context)
    private val main = Handler(Looper.getMainLooper())
    private val animation = LockscreenChargingAnimation(context, loader)
    private val host = FrameLayout(context).apply {
        addView(chargingView)
        addView(this@ChargingAnimationViewController.animation)
    }
    private var awake = context.getSystemService(PowerManager::class.java)?.isInteractive == true
    private var bouncer = false
    private var fading = false
    private var dismissed = false
    private var always = false
    private var dim = RrChargingStyles.DEFAULT_DIM
    private var style = RrChargingStyles.PIXEL
    private var battery: Intent? = null
    private val observer = object : ContentObserver(main) {
        override fun onChange(selfChange: Boolean) = readLockSettings()
    }
    private val userCallback = object : UserTracker.Callback {
        override fun onUserChanged(newUser: Int, userContext: Context) {
            dismissed = false
            readLockSettings()
        }
    }
    private val settingsRepo = ChargingAnimationSettingsRepository(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var currentSettings = settingsRepo.currentSettings()
    private var settingsJob: Job? = null

    private var isCharging: Boolean = false
    private var batteryLevel: Int = 0
    private var isKeyguardShowing: Boolean = false
    private var isKeyguardGoingAway: Boolean = false
    private var isDozing: Boolean = false

    private var shouldShowAnimation: Boolean = false
    private var effectVisible: Boolean = false

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_BATTERY_CHANGED -> {
                    updateBatteryStatus(intent)
                }
                Intent.ACTION_POWER_CONNECTED -> {
                    isCharging = true
                    shouldShowAnimation = true
                    updateVisibility()
                }
                Intent.ACTION_POWER_DISCONNECTED -> {
                    isCharging = false
                    shouldShowAnimation = false
                    updateVisibility()
                }
            }
        }
    }

    init {
        INSTANCE = this
        host.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = updateVisibility()
            override fun onViewDetachedFromWindow(v: View) {
                animation.stop()
                effectVisible = false
            }
        })
        users.addCallback(userCallback, context.mainExecutor)
        for (key in listOf(Settings.System.CHARGING_ANIMATION, RrChargingStyles.SETTING,
                RrChargingStyles.ALWAYS_ON_LOCKSCREEN, RrChargingStyles.LOCKSCREEN_DIM)) {
            context.contentResolver.registerContentObserver(Settings.System.getUriFor(key),
                false, observer, UserHandle.USER_ALL)
        }
        readLockSettings()
        
        try {
            val scrim = ScrimUtils.get(context)
            isKeyguardShowing = scrim.isKeyguardShowing()
            isDozing = scrim.isDozing()
            scrim.addListener(this)
        } catch (e: Exception) {
            Log.e(TAG, "Error adding ScrimUtils listener", e)
        }
        
        observeSettings()
        registerBatteryReceiver()
        queryInitialBatteryState()
        loadImageFlowDrawables()
    }

    fun getChargingView(): FrameLayout = host

    private fun readLockSettings() {
        val cr = context.contentResolver
        val user = users.userId
        fun value(key: String, default: Int) = Settings.System.getIntForUser(cr, key, default, user)
        val enabled = value(RrChargingStyles.ALWAYS_ON_LOCKSCREEN, 0) != 0 &&
            value(Settings.System.CHARGING_ANIMATION, 1) != 0
        if (enabled != always) dismissed = false
        always = enabled
        if (enabled) {
            dim = value(RrChargingStyles.LOCKSCREEN_DIM, RrChargingStyles.DEFAULT_DIM).coerceIn(0, 100)
            style = Settings.System.getStringForUser(cr, RrChargingStyles.SETTING, user)
                ?.takeIf { it.isNotEmpty() } ?: run {
                    val themes = ThemeUtils(context)
                    RrChargingStyles.OVERLAYS.entries.firstOrNull {
                        themes.isOverlayEnabled(it.value)
                    }?.key ?: RrChargingStyles.PIXEL
                }
        }
        updateVisibility()
    }

    private fun observeSettings() {
        settingsJob?.cancel()
        settingsJob = scope.launch {
            settingsRepo.settingsFlow
                .catch { e -> 
                    Log.e(TAG, "Error observing settings", e)
                }
                .collect { settings ->
                    currentSettings = settings
                    updateViewWithSettings(settings)
                }
        }
    }

    private fun updateViewWithSettings(settings: ChargingAnimationSettings) {
        val accentColor = Utils.getColorAccentDefaultColor(context)
        
        chargingView.apply {
            defaultChargingColor = 0xFF4CAF50.toInt()
            this.accentColor = accentColor
            colorMode = settings.colorMode
            animationStyle = settings.animationStyle
            rippleOpacity = settings.rippleOpacity
            glowIntensity = settings.glowIntensity
            arcCount = settings.arcCount
            imageFlowOpacity = settings.imageFlowOpacity
            imageFlowStrength = settings.imageFlowStrength
            imageFlowDrawableIndex = settings.imageFlowDrawableIndex
        }
        
        updateVisibility()
    }

    private fun loadImageFlowDrawables() {
        val drawables: Array<Drawable?> = IMAGE_FLOW_DRAWABLE_RES_IDS.map { resId ->
            try {
                context.getDrawable(resId)
            } catch (e: Resources.NotFoundException) {
                Log.e(TAG, "Missing image flow drawable resource: $resId", e)
                null
            }
        }.toTypedArray()

        chargingView.setImageFlowDrawables(drawables)
    }

    private fun registerBatteryReceiver() {
        try {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_BATTERY_CHANGED)
                addAction(Intent.ACTION_POWER_CONNECTED)
                addAction(Intent.ACTION_POWER_DISCONNECTED)
            }
            context.registerReceiver(batteryReceiver, filter)
        } catch (e: Exception) {
            Log.e(TAG, "Error registering battery receiver", e)
        }
    }

    private fun queryInitialBatteryState() {
        try {
            val batteryStatus = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            batteryStatus?.let { 
                updateBatteryStatus(it)
                if (isCharging) {
                    shouldShowAnimation = true
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error querying initial battery state", e)
        }
    }

    private fun updateBatteryStatus(intent: Intent) {
        battery = intent
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, 0)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        
        val wasChargingBefore = isCharging
        isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                     status == BatteryManager.BATTERY_STATUS_FULL
        
        batteryLevel = (level * 100 / scale.coerceAtLeast(1)).coerceIn(0, 100)
        chargingView.batteryLevel = batteryLevel
        
        if (!wasChargingBefore && isCharging) {
            shouldShowAnimation = true
            updateVisibility()
        } else if (wasChargingBefore && !isCharging) {
            shouldShowAnimation = false
            updateVisibility()
        } else if (isCharging && shouldShowAnimation) {
            updateVisibility()
        }
    }

    private fun updateVisibility() {
        // Shade expansion may arrive on ScrimUtils' background executor.
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { updateVisibility() }
            return
        }
        if (!isCharging) dismissed = false
        val available = host.isAttachedToWindow && isCharging && shouldShowAnimation &&
            !isKeyguardGoingAway && !fading && !bouncer && ScrimUtils.get(context).isPanelFullyCollapsed()
        val lockscreen = available && isKeyguardShowing && !isDozing
        val persistent = always && lockscreen && awake && !dismissed
        val showEffect = available && !persistent && (isDozing || awake) && currentSettings.isEnabled &&
            (if (isDozing) currentSettings.showOnAod else lockscreen && currentSettings.showOnLockscreen)
        // A normal effect fade may still be drawing when the lock screen wakes.
        if (persistent) {
            if (chargingView.visible || effectVisible) chargingView.hideImmediately()
            effectVisible = false
            animation.show(style, dim, batteryLevel, battery)
        } else {
            animation.stop()
            if (showEffect != effectVisible) {
                effectVisible = showEffect
                if (showEffect) chargingView.show()
                else if (always) chargingView.hideImmediately()
                else chargingView.hide()
            }
        }
    }

    override fun onPrimaryBouncerShowingChanged(showing: Boolean) {
        bouncer = showing
        updateVisibility()
    }

    override fun onKeyguardShowingChanged(showing: Boolean) {
        if (!showing) dismissed = false
        isKeyguardShowing = showing
        updateVisibility()
    }

    override fun onKeyguardFadingAwayChanged(fadingAway: Boolean) {
        fading = fadingAway
        updateVisibility()
    }

    override fun onKeyguardGoingAwayChanged(goingAway: Boolean) {
        isKeyguardGoingAway = goingAway
        updateVisibility()
    }

    override fun onDozingChanged(dozing: Boolean) {
        isDozing = dozing
        updateVisibility()
    }

    override fun setPulsing(pulsing: Boolean) {
        if (pulsing && currentSettings.showOnAod && isCharging && shouldShowAnimation) {
            updateVisibility()
        }
    }

    override fun onExpandedFractionChanged(expandedFraction: Float) {
        updateVisibility()
    }

    override fun onQsVisibilityChanged(visible: Boolean) {
        updateVisibility()
    }

    override fun onBarStateChanged(state: Int) {
        updateVisibility()
    }

    override fun onStartedWakingUp() {
        awake = true
        updateVisibility()
    }

    override fun onScreenTurnedOff() {
        awake = false
        dismissed = false
        updateVisibility()
    }

    fun cleanup() {
        users.removeCallback(userCallback)
        context.contentResolver.unregisterContentObserver(observer)
        animation.stop()
        if (INSTANCE === this) INSTANCE = null
        try {
            context.unregisterReceiver(batteryReceiver)
            ScrimUtils.get()?.removeListener(this)
        } catch (e: Exception) {
            Log.e(TAG, "Error during cleanup", e)
        }
        settingsJob?.cancel()
        scope.cancel()
    }

    companion object {
        private const val TAG = "ChargingAnimViewController"

        private val IMAGE_FLOW_DRAWABLE_RES_IDS = intArrayOf(
            R.drawable.charging_flow_1,
            R.drawable.charging_flow_2,
            R.drawable.charging_flow_3,
            R.drawable.charging_flow_4,
            R.drawable.charging_flow_5,
            R.drawable.charging_flow_6,
            R.drawable.charging_flow_7,
            R.drawable.charging_flow_8,
            R.drawable.charging_flow_9
        )
        
        @Volatile
        private var INSTANCE: ChargingAnimationViewController? = null
        
        @JvmStatic
        fun dismissLockAnimation() {
            val controller = INSTANCE ?: return
            if (controller.animation.visibility != View.VISIBLE) return
            controller.dismissed = true
            controller.updateVisibility()
        }

        @JvmStatic
        fun get(context: Context): ChargingAnimationViewController {
            return INSTANCE ?: throw IllegalStateException(
                "ChargingAnimationViewController not initialized"
            )
        }
    }
}
