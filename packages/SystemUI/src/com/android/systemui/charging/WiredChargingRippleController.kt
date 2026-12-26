/*
 * Copyright (C) 2021 The Android Open Source Project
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

import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.om.IOverlayManager
import android.content.res.Configuration
import android.database.ContentObserver
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.PointF
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.os.ServiceManager
import android.os.SystemProperties
import android.os.UserHandle
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import com.android.internal.annotations.VisibleForTesting
import com.android.internal.logging.UiEvent
import com.android.internal.logging.UiEventLogger
import com.android.internal.util.lunaris.ThemeUtils
import com.android.settingslib.Utils
import com.android.settingslib.charging.BlissChargingAnimationView
import com.android.settingslib.charging.ChargingSketchView
import com.android.settingslib.charging.RrChargingStyles
import com.android.settingslib.charging.RrChargingView
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Background
import com.android.systemui.flags.FeatureFlags
import com.android.systemui.flags.Flags
import com.android.systemui.res.R
import com.android.systemui.statusbar.commandline.Command
import com.android.systemui.statusbar.commandline.CommandRegistry
import com.android.systemui.statusbar.policy.BatteryController
import com.android.systemui.statusbar.policy.ConfigurationController
import com.android.systemui.surfaceeffects.ripple.RippleView
import com.android.systemui.util.time.SystemClock
import java.io.PrintWriter
import java.util.concurrent.Executor
import javax.inject.Inject
import kotlin.math.min
import kotlin.math.pow

private const val MAX_DEBOUNCE_LEVEL = 3
private const val BASE_DEBOUNCE_TIME = 2000

/**
 * Plays explicit plug-in styles and the active theme overlay on a wired connection.
 * Notifier handles uncustomized charging and wireless feedback. Preview requests
 * are independent of the master switch and never modify the active theme.
 */
@SysUISingleton
class WiredChargingRippleController @Inject constructor(
    commandRegistry: CommandRegistry,
    private val batteryController: BatteryController,
    private val configurationController: ConfigurationController,
    featureFlags: FeatureFlags,
    private val context: Context,
    private val windowManager: WindowManager,
    private val systemClock: SystemClock,
    private val uiEventLogger: UiEventLogger,
    @Background private val executor: Executor,
) {
    private var pluggedIn: Boolean = false
    private var batteryLevel: Int = 0
    private val rippleEnabled: Boolean = featureFlags.isEnabled(Flags.CHARGING_RIPPLE) &&
            !SystemProperties.getBoolean("persist.debug.suppress-charging-ripple", false)
    private var normalizedPortPosX: Float = context.resources.getFloat(
            R.dimen.physical_charger_port_location_normalized_x)
    private var normalizedPortPosY: Float = context.resources.getFloat(
            R.dimen.physical_charger_port_location_normalized_y)
    private val windowLayoutParams = WindowManager.LayoutParams().apply {
        width = WindowManager.LayoutParams.MATCH_PARENT
        height = WindowManager.LayoutParams.MATCH_PARENT
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        format = PixelFormat.TRANSLUCENT
        type = WindowManager.LayoutParams.TYPE_KEYGUARD_DIALOG
        fitInsetsTypes = 0 // Ignore insets from all system bars
        title = "Wired Charging Animation"
        flags = (WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
        setTrustedOverlay()
    }
    private var lastTriggerTime: Long? = null
    private var debounceLevel = 0

    @VisibleForTesting
    var rippleView: RippleView = RippleView(context, attrs = null).also { it.setupShader() }
    @VisibleForTesting
    var axRippleView: AXRippleView = AXRippleView(context, attrs = null)
    @VisibleForTesting
    var axChargingCircleView: AXChargingCircleView = AXChargingCircleView(context, attrs = null)

    private val handler = Handler(Looper.getMainLooper())
    private var active: View? = null
    private val dismiss = Runnable { dismissStyle() }
    private val previewObserver = object : ContentObserver(handler) {
        override fun onChange(selfChange: Boolean) {
            val request = Settings.System.getStringForUser(
                context.contentResolver, RrChargingStyles.PREVIEW, UserHandle.USER_CURRENT
            ) ?: return
            val sent = request.substringAfter(':').toLongOrNull() ?: return
            if (android.os.SystemClock.uptimeMillis() - sent !in 0L..3000L) return
            showStyle(request.substringBefore(':'), preview = true)
        }
    }

    init {
        context.contentResolver.registerContentObserver(
            Settings.System.getUriFor(RrChargingStyles.PREVIEW), false,
            previewObserver, UserHandle.USER_ALL
        )
        pluggedIn = batteryController.isPluggedIn
        commandRegistry.registerCommand("charging-ripple") { ChargingRippleCommand() }
        updateRippleColor()
    }

    private fun isChargingOverlayActive(): Boolean {
        return try {
            val overlayManager = IOverlayManager.Stub.asInterface(
                ServiceManager.getService(Context.OVERLAY_SERVICE)
            )
            ThemeUtils.isOverlayEnabledForCategory(
                overlayManager,
                "com.android.systemui",
                ThemeUtils.OVERLAY_CATEGORY_CHARGING_ANIMATION,
                UserHandle.SYSTEM
            )
        } catch (e: Exception) {
            false
        }
    }

    fun registerCallbacks() {
        val batteryStateChangeCallback = object : BatteryController.BatteryStateChangeCallback {
            override fun onBatteryLevelChanged(
                level: Int,
                nowPluggedIn: Boolean,
                charging: Boolean
            ) {
                batteryLevel = level
                val wasPluggedIn = pluggedIn
                pluggedIn = nowPluggedIn
                if (!nowPluggedIn && wasPluggedIn) dismissStyle()
                // Suppresses the ripple when the state change comes from wireless charging or
                // its dock.
                if (batteryController.isPluggedInWireless ||
                        batteryController.isChargingSourceDock) {
                    return
                }

                if (!wasPluggedIn && nowPluggedIn &&
                    (selectedStyle().isNotEmpty() || isChargingOverlayActive())) {
                    startRippleWithDebounce()
                }
            }
        }
        batteryController.addCallback(batteryStateChangeCallback)

        val configurationChangedListener = object : ConfigurationController.ConfigurationListener {
            override fun onUiModeChanged() {
                updateRippleColor()
            }
            override fun onThemeChanged() {
                updateRippleColor()
            }

            override fun onConfigChanged(newConfig: Configuration?) {
                normalizedPortPosX = context.resources.getFloat(
                        R.dimen.physical_charger_port_location_normalized_x)
                normalizedPortPosY = context.resources.getFloat(
                        R.dimen.physical_charger_port_location_normalized_y)
            }
        }
        configurationController.addCallback(configurationChangedListener)
    }

    // Lazily debounce ripple to avoid triggering ripple constantly (e.g. from flaky chargers).
    internal fun startRippleWithDebounce() {
        val now = systemClock.elapsedRealtime()
        // Debounce wait time = 2 ^ debounce level
        if (lastTriggerTime == null ||
                (now - lastTriggerTime!!) > BASE_DEBOUNCE_TIME * (2.0.pow(debounceLevel))) {
            // Not waiting for debounce. Start ripple.
            startRipple()
            debounceLevel = 0
        } else {
            // Still waiting for debounce. Ignore ripple and bump debounce level.
            debounceLevel = min(MAX_DEBOUNCE_LEVEL, debounceLevel + 1)
        }
        lastTriggerTime = now
    }

    fun startRipple() {
        if (!isChargingAnimationSettingEnabled()) {
            return
        }
        showStyle(selectedStyle(), preview = false)
    }

    private fun selectedStyle() = Settings.System.getStringForUser(
        context.contentResolver, RrChargingStyles.SETTING, UserHandle.USER_CURRENT
    ).orEmpty()

    private fun dismissStyle() {
        val old = active ?: return
        active = null
        handler.removeCallbacks(dismiss)
        safeRemoveWindowOverlay(old)
    }

    private fun showStyle(style: String, preview: Boolean) {
        dismissStyle()
        if (style == RrChargingStyles.NONE) return
        if (style.isEmpty() || style == RrChargingStyles.PIXEL) {
            if (style == RrChargingStyles.PIXEL) {
                val ripple = WirelessChargingLayout.createPixel(context, batteryLevel)
                windowLayoutParams.packageName = context.opPackageName
                try {
                    windowManager.addView(ripple, windowLayoutParams)
                    active = ripple
                    handler.postDelayed(dismiss, ripple.getWindowDuration())
                    uiEventLogger.log(WiredChargingRippleEvent.CHARGING_RIPPLE_PLAYED)
                } catch (e: WindowManager.BadTokenException) {
                    Log.w("WiredCharging", "Cannot attach Pixel charging ripple", e)
                }
            } else if (context.resources.getBoolean(R.bool.config_useCustomChargingAnim)) {
                startCustomRipple()
            } else {
                startAospRipple()
            }
            return
        }

        val bliss = RrChargingStyles.blissStyle(style)
        val view: View = when {
            bliss != 0 -> BlissChargingAnimationView(context)
            style == RrChargingStyles.ONEPLUS ->
                ChargingSketchView(context, ChargingSketchView.ONEPLUS, batteryLevel, executor)
            preview && style in RrChargingStyles.OVERLAYS -> {
                val kind = if (style == RrChargingStyles.MOTO) ChargingSketchView.MOTO
                    else ChargingSketchView.NOTHING
                ChargingSketchView(context, kind, batteryLevel, executor)
            }
            else -> RrChargingStyles.drawn(context, style) ?: return startAospRipple()
        }
        val done = Runnable { if (active === view) dismissStyle() }
        if (view is RrChargingView) {
            view.level = batteryLevel
            val port = portPosition()
            view.portX = port.x
            view.portY = port.y
            updateSpeed(view)
        }
        if (view is BlissChargingAnimationView) view.configure(bliss, batteryLevel, done)
        windowLayoutParams.packageName = context.opPackageName
        try {
            windowManager.addView(view, windowLayoutParams)
        } catch (e: WindowManager.BadTokenException) {
            Log.w("WiredCharging", "Cannot attach charging animation", e)
            return
        }
        active = view
        handler.postDelayed(dismiss, if (view is ChargingSketchView) 3200L else 10000L)
        view.post {
            if (active !== view) return@post
            when (view) {
                is RrChargingView -> {
                    view.play(done)
                    // USB power negotiation often finishes after the plug callback.
                    view.postDelayed({ if (active === view) updateSpeed(view) }, 650L)
                }
                is BlissChargingAnimationView -> view.startAnimation()
            }
        }
        uiEventLogger.log(WiredChargingRippleEvent.CHARGING_RIPPLE_PLAYED)
    }

    private fun updateSpeed(view: RrChargingView) {
        context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let {
            RrChargingStyles.describe(view, it)
        }
    }

    private fun portPosition(): PointF =
        when (context.display?.rotation) {
            Surface.ROTATION_90 -> PointF(normalizedPortPosY, 1 - normalizedPortPosX)
            Surface.ROTATION_180 -> PointF(1 - normalizedPortPosX, 1 - normalizedPortPosY)
            Surface.ROTATION_270 -> PointF(1 - normalizedPortPosY, normalizedPortPosX)
            else -> PointF(normalizedPortPosX, normalizedPortPosY)
        }

    private fun isChargingAnimationSettingEnabled(): Boolean {
        return Settings.System.getIntForUser(
            context.contentResolver,
            Settings.System.CHARGING_ANIMATION,
            1,
            UserHandle.USER_CURRENT
        ) == 1
    }

    /** Removes [child] from its parent if still present (animation end can race with teardown). */
    private fun removeChildFromParentIfPresent(child: View) {
        val parent = child.parent as? ViewGroup ?: return
        try {
            parent.removeView(child)
        } catch (_: IllegalStateException) {
            // Already removed from parent.
        }
    }

    /**
     * Remove even before the first traversal if unplug is immediate. The end callback
     * can run after the view was already removed (rapid plug cycles, display changes, etc.).
     */
    private fun safeRemoveWindowOverlay(root: View) {
        try {
            windowManager.removeView(root)
        } catch (_: IllegalArgumentException) {
            // WindowManagerGlobal: "not attached to window manager"
        }
    }

    private fun startAospRipple() {
        if (rippleView.rippleInProgress() || rippleView.parent != null) {
            // Skip if ripple is still playing, or not playing but already added the parent
            // (which might happen just before the animation starts or right after
            // the animation ends.)
            return
        }
        windowLayoutParams.packageName = context.opPackageName

        val container = FrameLayout(context)
        container.addView(rippleView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))

        val percentText = TextView(context).apply {
            text = "$batteryLevel%"
            textSize = 48f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            alpha = 0f
        }
        container.addView(percentText, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ).apply { gravity = Gravity.CENTER })

        // Attach listener on rippleView so it runs when the overlay is shown (child attaches with container).
        rippleView.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewDetachedFromWindow(view: View) {}

            override fun onViewAttachedToWindow(view: View) {
                layoutRipple()
                rippleView.startRipple(Runnable {
                    removeChildFromParentIfPresent(rippleView)
                    safeRemoveWindowOverlay(container)
                })
                val fadeIn = ObjectAnimator.ofFloat(percentText, "alpha", 0f, 1f).apply {
                    duration = 300
                    startDelay = 100
                }
                val fadeOut = ObjectAnimator.ofFloat(percentText, "alpha", 1f, 0f).apply {
                    duration = 400
                    startDelay = 900
                }
                AnimatorSet().apply {
                    playTogether(fadeIn, fadeOut)
                    start()
                }
                rippleView.removeOnAttachStateChangeListener(this)
            }
        })
        windowManager.addView(container, windowLayoutParams)
        uiEventLogger.log(WiredChargingRippleEvent.CHARGING_RIPPLE_PLAYED)
    }

    private fun startCustomRipple() {
        val mode = context.resources.getInteger(R.integer.config_chargingAnimMode)
        if (mode == CHARGING_ANIM_MODE_CIRCLE) {
            startCircleAnimation()
        } else {
            startRippleAnimation()
        }
    }

    private fun startRippleAnimation() {
        if (axRippleView.rippleInProgress() || axRippleView.parent != null) {
            // Skip if ripple is still playing, or not playing but already added the parent
            // (which might happen just before the animation starts or right after
            // the animation ends.)
            return
        }
        axRippleView.preloadRes()
        windowLayoutParams.packageName = context.opPackageName
        axRippleView.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewDetachedFromWindow(view: View) {}

            override fun onViewAttachedToWindow(view: View) {
                axRippleView.startRipple(Runnable {
                    safeRemoveWindowOverlay(axRippleView)
                })
                axRippleView.removeOnAttachStateChangeListener(this)
            }
        })
        windowManager.addView(axRippleView, windowLayoutParams)
        uiEventLogger.log(WiredChargingRippleEvent.CHARGING_RIPPLE_PLAYED)
    }

    private fun startCircleAnimation() {
        if (axChargingCircleView.animationInProgress() || axChargingCircleView.parent != null) {
            // Skip if animation is still playing, or not playing but already added the parent
            // (which might happen just before the animation starts or right after
            // the animation ends.)
            return
        }
        axChargingCircleView.setBatteryLevel(batteryLevel)
        axChargingCircleView.preloadRes()
        windowLayoutParams.packageName = context.opPackageName
        axChargingCircleView.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewDetachedFromWindow(view: View) {}

            override fun onViewAttachedToWindow(view: View) {
                axChargingCircleView.startAnimation(Runnable {
                    safeRemoveWindowOverlay(axChargingCircleView)
                })
                axChargingCircleView.removeOnAttachStateChangeListener(this)
            }
        })
        windowManager.addView(axChargingCircleView, windowLayoutParams)
        uiEventLogger.log(WiredChargingRippleEvent.CHARGING_RIPPLE_PLAYED)
    }

    companion object {
        private const val CHARGING_ANIM_MODE_CIRCLE = 1
    }

    private fun layoutRipple() {
        val bounds = windowManager.currentWindowMetrics.bounds
        val width = bounds.width()
        val height = bounds.height()
        val maxDiameter = Integer.max(width, height) * 2f
        rippleView.setMaxSize(maxDiameter, maxDiameter)
        when (context.display?.rotation) {
            Surface.ROTATION_0 -> {
                rippleView.setCenter(
                        width * normalizedPortPosX, height * normalizedPortPosY)
            }
            Surface.ROTATION_90 -> {
                rippleView.setCenter(
                        width * normalizedPortPosY, height * (1 - normalizedPortPosX))
            }
            Surface.ROTATION_180 -> {
                rippleView.setCenter(
                        width * (1 - normalizedPortPosX), height * (1 - normalizedPortPosY))
            }
            Surface.ROTATION_270 -> {
                rippleView.setCenter(
                        width * (1 - normalizedPortPosY), height * normalizedPortPosX)
            }
        }
    }

    private fun updateRippleColor() {
        rippleView.setColor(Utils.getColorAttr(context, android.R.attr.colorAccent).defaultColor)
    }

    inner class ChargingRippleCommand : Command {
        override fun execute(pw: PrintWriter, args: List<String>) {
            startRipple()
        }

        override fun help(pw: PrintWriter) {
            pw.println("Usage: adb shell cmd statusbar charging-ripple")
        }
    }

    enum class WiredChargingRippleEvent(private val _id: Int) : UiEventLogger.UiEventEnum {
        @UiEvent(doc = "Wired charging ripple effect played")
        CHARGING_RIPPLE_PLAYED(829);

        override fun getId() = _id
    }
}
