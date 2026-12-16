/*
 * Copyright (C) 2026 Lunaris AOSP
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.cutoutprogress

import android.app.ActivityTaskManager
import android.app.WindowConfiguration
import android.content.Context
import android.content.res.Configuration
import android.database.ContentObserver
import android.graphics.Color
import android.graphics.PixelFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Handler
import android.os.UserHandle
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import com.android.internal.statusbar.LetterboxDetails
import com.android.internal.view.AppearanceRegion
import com.android.internal.widget.NotchStyleView
import com.android.systemui.CoreStartable
import com.android.systemui.axdynamicbar.ui.AxDynamicBarChipViewModel
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.dagger.qualifiers.Main
import com.android.systemui.plugins.statusbar.StatusBarStateController
import com.android.systemui.settings.UserTracker
import com.android.systemui.shared.system.TaskStackChangeListener
import com.android.systemui.shared.system.TaskStackChangeListeners
import com.android.systemui.statusbar.CommandQueue
import com.android.systemui.statusbar.StatusBarState
import com.android.systemui.statusbar.policy.ConfigurationController
import javax.inject.Inject
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import org.json.JSONObject

// The old and replacement Compose hosts may coexist briefly during reinflation.
internal object NotchIslandVisibility {
    val hosts = MutableStateFlow(0)
    val ring = MutableStateFlow(false)
    // Each CutoutRingView reports only transitions and balances its claim on detach.
    private var rings = 0
    @JvmStatic fun setRingVisible(visible: Boolean) {
        rings = if (visible) rings + 1 else (rings - 1).coerceAtLeast(0)
        ring.value = rings > 0
    }
    fun enter() { hosts.value++ }
    fun leave() { hosts.value = (hosts.value - 1).coerceAtLeast(0) }
}

@SysUISingleton
class NotchStyleController @Inject constructor(
    private val context: Context,
    private val users: UserTracker,
    private val status: StatusBarStateController,
    private val commands: CommandQueue,
    private val configuration: ConfigurationController,
    private val islandProvider: dagger.Lazy<AxDynamicBarChipViewModel>,
    @Application private val scope: CoroutineScope,
    @Main private val handler: Handler,
) : CoreStartable, CommandQueue.Callbacks, StatusBarStateController.StateListener,
    ConfigurationController.ConfigurationListener, UserTracker.Callback, TaskStackChangeListener {

    private val wm = context.getSystemService(WindowManager::class.java)!!
    private val cameras by lazy { context.getSystemService(CameraManager::class.java) }
    private val resolver = context.contentResolver
    private val view by lazy { NotchStyleView(context) }
    private var config = JSONObject()
    private var enabled = false
    private var attached = false
    private var watchingCamera = false
    private var watchingTasks = false
    private var visibilityJob: Job? = null
    private var watchedSources = 0
    private var occupied = false
    private var reservedInShade = false
    private var lastLayout: LayoutParams? = null
    private var home = false
    private var fullscreen = false
    private var tint = Color.WHITE
    private var locked = false
    private var style = 29
    private val front = mutableSetOf<String>()
    private val busy = mutableSetOf<String>()
    private val cameraCallback = object : CameraManager.AvailabilityCallback() {
        override fun onCameraUnavailable(id: String) {
            if (watchingCamera && id in front && busy.add(id)) update()
        }
        override fun onCameraAvailable(id: String) {
            if (busy.remove(id)) update()
        }
    }
    private val observer = object : ContentObserver(handler) {
        override fun onChange(selfChange: Boolean) = reload()
    }

    override fun start() {
        users.addCallback(this, context.mainExecutor)
        resolver.registerContentObserver(Settings.Secure.getUriFor(NotchStyleView.KEY),
            false, observer, UserHandle.USER_ALL)
        reload()
    }

    override fun onUserChanged(newUser: Int, userContext: Context) {
        config = JSONObject()
        reload()
    }

    private fun reload() {
        val next = NotchStyleView.parse(Settings.Secure.getStringForUser(
            resolver, NotchStyleView.KEY, users.userId))
        if (next.optInt("style", 29) != config.optInt("style", -1) ||
            !next.optBoolean("shuffle") || !enabled) style = next.optInt("style", 29)
        config = next
        val active = config.optBoolean("enabled")
        if (enabled != active) {
            enabled = active
            if (enabled) {
                locked = status.state != StatusBarState.SHADE
                commands.addCallback(this)
                status.addCallback(this)
                configuration.addCallback(this)
            } else {
                commands.removeCallback(this)
                fullscreen = false
                tint = Color.WHITE
                status.removeCallback(this)
                configuration.removeCallback(this)
            }
        }
        val tasks = enabled && config.optBoolean("home", true) != config.optBoolean("apps", true)
        if (tasks != watchingTasks) {
            watchingTasks = tasks
            val listeners = TaskStackChangeListeners.getInstance()
            if (tasks) {
                listeners.registerTaskStackListener(this)
                onTaskStackChanged()
            } else listeners.unregisterTaskStackListener(this)
        }
        watchCamera(enabled && config.optBoolean("camera", true))
        watchOccupancy()
        update(true)
    }

    private fun watchOccupancy() {
        val lunaris = enabled && config.optBoolean("island", true)
        val dynamic = enabled && config.optBoolean("dynamic", lunaris)
        val ring = enabled && config.optBoolean("ring", true)
        val sources = (if (lunaris) 1 else 0) or (if (dynamic) 2 else 0) or (if (ring) 4 else 0)
        if (sources == watchedSources) return
        watchedSources = sources
        reservedInShade = false
        visibilityJob?.cancel()
        visibilityJob = null
        val bar = if (dynamic) islandProvider.get() else null
        fun blockedByBar() = bar != null && (bar.isExpanded.value ||
            (bar.isEnabled.value && bar.chipState.value?.keyguardContext == false))
        occupied = (lunaris && NotchIslandVisibility.hosts.value > 0) ||
            (ring && NotchIslandVisibility.ring.value) || blockedByBar()
        if (sources == 0) return

        // Dispatch outside the ring's draw pass. Only transitions change the overlay.
        visibilityJob = scope.launch(Dispatchers.Main) {
            val barActive = if (bar == null) flowOf(false) else {
                combine(bar.chipState, bar.isExpanded, bar.isEnabled) { chip, open, on ->
                    open || (on && chip?.keyguardContext == false)
                }.distinctUntilChanged()
            }
            combine(barActive,
                if (lunaris) NotchIslandVisibility.hosts else flowOf(0),
                if (ring) NotchIslandVisibility.ring else flowOf(false)
            ) { active, hosts, showingRing ->
                active || hosts > 0 || showingRing
            }.distinctUntilChanged().collect { hidden ->
                if (occupied != hidden) {
                    if (!hidden) deferReveal(180L)
                    occupied = hidden
                    update()
                }
            }
        }
    }

    private fun watchCamera(watch: Boolean) {
        if (watchingCamera == watch) return
        val manager = cameras ?: return
        busy.clear()
        front.clear()
        watchingCamera = watch
        if (!watch) {
            manager.unregisterAvailabilityCallback(cameraCallback)
            return
        }
        try {
            for (id in manager.cameraIdList) {
                if (manager.getCameraCharacteristics(id)[CameraCharacteristics.LENS_FACING] ==
                    CameraCharacteristics.LENS_FACING_FRONT) front.add(id)
            }
            manager.registerAvailabilityCallback(cameraCallback, handler)
        } catch (e: Exception) {
            watchingCamera = false
            Log.w("NotchStyle", "Camera availability unavailable", e)
        }
    }

    override fun onTaskStackChanged() {
        if (!watchingTasks) return
        val task = ActivityTaskManager.getInstance().getTasks(1).firstOrNull()
        home = task?.configuration?.windowConfiguration?.activityType ==
            WindowConfiguration.ACTIVITY_TYPE_HOME
        update()
    }

    override fun onStateChanged(newState: Int) {
        val wasLocked = locked
        locked = newState != StatusBarState.SHADE
        if (wasLocked && !locked && config.optBoolean("shuffle")) {
            val count = NotchStyleView.LAST - NotchStyleView.FIRST + 1
            style = NotchStyleView.FIRST + (style - NotchStyleView.FIRST +
                Random.nextInt(1, count)) % count
        }
        update(true)
    }

    override fun onExpandedChanged(isExpanded: Boolean) {
        // Shade and cutout hosts are updated by different callbacks. Give returning
        // content a chance to claim the cutout before revealing a hidden decoration.
        if (isExpanded) reservedInShade = occupied && watchedSources != 0
        else reservedInShade = false
        if (!isExpanded && watchedSources != 0 && (!attached || fadingOut)) {
            deferReveal(350L)
            if (fadingOut) hide(immediate = true)
        }
        update()
    }
    override fun onDozingChanged(isDozing: Boolean) = update()
    override fun onConfigChanged(newConfig: Configuration) = update(true)
    override fun onThemeChanged() = update(true)

    override fun onSystemBarAttributesChanged(displayId: Int, appearance: Int,
        appearanceRegions: Array<out AppearanceRegion>?, navbarColorManagedByIme: Boolean,
        behavior: Int, requestedVisibleTypes: Int, packageName: String?,
        letterboxDetails: Array<out LetterboxDetails>?) {
        if (displayId != context.displayId) return
        val hidden = requestedVisibleTypes and WindowInsets.Type.statusBars() == 0
        val dark = appearance and WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS != 0 ||
            appearanceRegions?.any { it.appearance and
                WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS != 0 } == true
        val color = if (dark) Color.BLACK else Color.WHITE
        if (fullscreen == hidden && color == tint) return
        fullscreen = hidden
        tint = color
        if (enabled) update(config.optInt("color") == 1)
    }

    private var fadingOut = false
    private var resumeAfter = 0L
    private val reveal = Runnable { update(true) }

    private fun deferReveal(delay: Long) {
        resumeAfter = maxOf(resumeAfter, android.os.SystemClock.uptimeMillis() + delay)
    }

    private fun hide(immediate: Boolean = false) {
        handler.removeCallbacks(reveal)
        if (!attached) return
        if (immediate) {
            view.animate().cancel()
            detach()
        } else if (!fadingOut) {
            fadingOut = true
            view.animate().cancel()
            view.animate().alpha(0f).setDuration(100L).withEndAction {
                if (fadingOut) detach()
            }.start()
        }
    }

    private fun detach() {
        fadingOut = false
        if (attached) {
            wm.removeViewImmediate(view)
            attached = false
            lastLayout = null
        }
    }

    private fun update(refresh: Boolean = false) {
        // Never fade over a camera, island or progress ring. Suppress short gaps
        // between host transitions and recheck every policy before revealing.
        val claimed = (watchedSources and 1 != 0 && NotchIslandVisibility.hosts.value > 0) ||
            (watchedSources and 4 != 0 && NotchIslandVisibility.ring.value) ||
            (watchedSources and 2 != 0 && islandProvider.get().let {
                it.isExpanded.value || (it.isEnabled.value && it.chipState.value?.keyguardContext == false)
            })
        if (watchedSources == 0 || !status.isExpanded) reservedInShade = false
        else if (occupied || claimed) reservedInShade = true
        if (busy.isNotEmpty() || occupied || claimed || reservedInShade) {
            deferReveal(180L)
            hide(immediate = true)
            // A short claim can end before the combined flow emits either edge.
            if (claimed && !occupied && !reservedInShade) handler.postAtTime(reveal, resumeAfter)
            return
        }
        if (!enabled || status.isDozing || config.optInt("opacity", 100) == 0) {
            return hide(immediate = true)
        }
        val shade = status.state == StatusBarState.SHADE_LOCKED || (!locked && status.isExpanded)
        if (shade && !config.optBoolean("shade")) return hide()
        if (locked && !config.optBoolean("keyguard", true)) return hide()
        if (!locked && !shade && (!config.optBoolean(if (home) "home" else "apps", true) ||
                (fullscreen && !config.optBoolean("fullscreen")))) return hide()
        if (android.os.SystemClock.uptimeMillis() < resumeAfter) {
            handler.removeCallbacks(reveal)
            handler.postAtTime(reveal, resumeAfter)
            return
        }
        if (fadingOut) {
            fadingOut = false
            view.animate().cancel()
            view.animate().alpha(1f).setDuration(160L).start()
        }
        if (attached && !refresh) return
        val metrics = wm.maximumWindowMetrics
        val bounds = metrics.bounds
        val landscape = bounds.width() > bounds.height()
        if (landscape && !config.optBoolean("landscape")) return hide()
        val cutout = metrics.windowInsets.displayCutout ?: return hide()
        val rect = cutout.boundingRects.filterNot { it.isEmpty }
            .minByOrNull { it.width().toLong() * it.height() } ?: return hide()
        val d = context.resources.displayMetrics.density
        val side = rect == cutout.boundingRectLeft || rect == cutout.boundingRectRight
        val diameter = if (side) rect.height() else rect.width()
        if (diameter > 48 * d) return hide()
        val rotation = when (rect) {
            cutout.boundingRectLeft -> -90f
            cutout.boundingRectRight -> 90f
            cutout.boundingRectBottom -> 180f
            else -> 0f
        }
        view.setAnchor(diameter / (2f*d), rotation)
        view.apply(config, style, if (locked) Color.WHITE else tint)
        // Keep the composited surface close to the artwork, including glow and motion.
        val w = if (side) view.artworkHeight else view.artworkWidth
        val h = if (side) view.artworkWidth else view.artworkHeight
        val lp = LayoutParams(minOf(w, bounds.width()), minOf(h, bounds.height()),
            LayoutParams.TYPE_NAVIGATION_BAR_PANEL,
            LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCHABLE or
                LayoutParams.FLAG_LAYOUT_IN_SCREEN or LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            x = rect.centerX() - this.width/2
            y = rect.centerY() - this.height/2
            layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            setFitInsetsTypes(0)
            setTitle("LunarisNotchStyle")
        }
        val old = lastLayout
        if (attached && old != null && old.width == lp.width && old.height == lp.height &&
            old.x == lp.x && old.y == lp.y) return
        try {
            if (attached) wm.updateViewLayout(view, lp) else {
                view.alpha = 0f
                wm.addView(view, lp)
                attached = true
                view.animate().alpha(1f).setDuration(160L).start()
            }
            lastLayout = lp
        } catch (e: WindowManager.BadTokenException) {
            Log.w("NotchStyle", "Could not attach decoration", e)
        } catch (e: WindowManager.InvalidDisplayException) {
            Log.w("NotchStyle", "Display removed", e)
        }
    }
}
