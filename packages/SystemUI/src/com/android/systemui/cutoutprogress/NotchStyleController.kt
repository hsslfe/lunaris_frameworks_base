/*
 * Copyright (C) 2026 Lunaris AOSP
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.cutoutprogress

import android.app.ActivityTaskManager
import android.app.WindowConfiguration
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.database.ContentObserver
import android.graphics.Color
import android.graphics.PixelFormat
import android.hardware.biometrics.BiometricSourceType
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Handler
import android.os.UserHandle
import android.provider.Settings
import android.util.Log
import android.view.Choreographer
import android.view.Gravity
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import androidx.compose.runtime.mutableStateOf
import com.android.internal.statusbar.LetterboxDetails
import com.android.internal.view.AppearanceRegion
import com.android.internal.widget.NotchStyleView
import com.android.systemui.CoreStartable
import com.android.systemui.axdynamicbar.ui.AxDynamicBarChipViewModel
import com.android.systemui.broadcast.BroadcastDispatcher
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.dagger.qualifiers.Main
import com.android.systemui.plugins.statusbar.StatusBarStateController
import com.android.systemui.scene.shared.flag.SceneContainerFlag
import com.android.systemui.settings.UserTracker
import com.android.systemui.shade.data.repository.ShadeRepository
import com.android.systemui.shared.system.TaskStackChangeListener
import com.android.systemui.shared.system.TaskStackChangeListeners
import com.android.systemui.statusbar.CommandQueue
import com.android.systemui.statusbar.StatusBarState
import com.android.systemui.statusbar.phone.BiometricUnlockController
import com.android.systemui.statusbar.policy.ConfigurationController
import javax.inject.Inject
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.json.JSONObject

// The old and replacement Compose hosts may coexist briefly during reinflation.
internal object NotchIslandVisibility {
    const val ISLAND = 1
    const val BAR = 2
    const val RING = 4

    private var islands = 0
    private var bars = 0
    private var rings = 0
    private val blocked = mutableStateOf(0)
    var onChange: ((Int) -> Unit)? = null

    // All claims originate on the UI thread. Each host holds its own claim
    // through reinflation and releases it on disposal or detach.
    fun claimed(mask: Int) =
        (islands > 0 && mask and ISLAND != 0) ||
            (bars > 0 && mask and BAR != 0) ||
            (rings > 0 && mask and RING != 0)

    fun setOverlayMask(mask: Int) { blocked.value = mask }
    @JvmStatic fun waitingForOverlay(source: Int) = blocked.value and source != 0

    fun change(source: Int, visible: Boolean) {
        val delta = if (visible) 1 else -1
        when (source) {
            ISLAND -> islands = (islands + delta).coerceAtLeast(0)
            BAR -> bars = (bars + delta).coerceAtLeast(0)
            RING -> rings = (rings + delta).coerceAtLeast(0)
        }
        onChange?.invoke(source)
    }

    @JvmStatic fun setRingVisible(visible: Boolean) = change(RING, visible)
}

/** Main-thread mirror of the decoration window. Null restores normal weather policy. */
internal object NotchDecorationVisibility {
    private val listeners = mutableSetOf<() -> Unit>()
    private var displayId = -1
    private var opacity: Float? = null

    fun alpha(display: Int) = opacity.takeIf { display == displayId }
    fun observe(listener: () -> Unit) { listeners.add(listener) }
    fun remove(listener: () -> Unit) { listeners.remove(listener) }

    fun publish(display: Int, value: Float?) {
        if (displayId == display && opacity == value) return
        displayId = display
        opacity = value
        listeners.forEach { it() }
    }
}

@SysUISingleton
class NotchStyleController @Inject constructor(
    private val context: Context,
    private val users: UserTracker,
    private val status: StatusBarStateController,
    private val shadeRepository: dagger.Lazy<ShadeRepository>,
    private val commands: CommandQueue,
    private val broadcasts: BroadcastDispatcher,
    private val configuration: ConfigurationController,
    private val biometricUnlock: dagger.Lazy<BiometricUnlockController>,
    private val islandProvider: dagger.Lazy<AxDynamicBarChipViewModel>,
    @Application private val scope: CoroutineScope,
    @Main private val handler: Handler,
) : CoreStartable, CommandQueue.Callbacks, StatusBarStateController.StateListener,
    ConfigurationController.ConfigurationListener, UserTracker.Callback, TaskStackChangeListener {

    private val wm = context.getSystemService(WindowManager::class.java)!!
    private val cameras by lazy { context.getSystemService(CameraManager::class.java) }
    private val resolver = context.contentResolver
    private val view by lazy {
        NotchStyleView(context).also {
            it.animate().setUpdateListener { publishVisibility() }
        }
    }

    private fun publishVisibility() {
        val alpha = when {
            shuttingDown -> 0f
            !enabled || !config.optBoolean("enabled") -> null
            attached -> view.alpha
            else -> 0f
        }
        NotchDecorationVisibility.publish(context.displayId, alpha)
    }
    private var homeProfile = JSONObject()
    private var lockProfile: JSONObject? = null
    private val config get() = if (locked) lockProfile ?: homeProfile else homeProfile
    private var watchingUnlock = false
    private var enabled = false
    private var shuttingDown = false
    private val shutdownReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SHUTDOWN) hideForShutdown()
        }
    }

    // The shutdown UI is shown before ACTION_SHUTDOWN. The broadcast covers paths
    // that skip the SystemUI dialog, including recovery reboots.
    override fun handleShowShutdownUi(isReboot: Boolean, reason: String?, rebootCustom: Boolean) {
        hideForShutdown()
    }

    private fun hideForShutdown() {
        if (shuttingDown) return
        shuttingDown = true
        clearUnlockHandoff()
        handler.removeCallbacks(refreshOccupancy)
        hide(immediate = true)
        publishVisibility()
    }

    private var attached = false
    private var renderedLockProfile = false
    private var needsRefresh = false
    private var watchingCamera = false
    private var watchingTasks = false
    private var panelJob: Job? = null
    private var panelExpanded = false
    private var visibilityJob: Job? = null
    private var watchedSources = 0
    // Compose may dispose the home island a frame after the keyguard callback.
    private var keyguardEntryPending = false
    private var islandOccupied = false
    private var occupied = false
    private var islandInShade = false
    private val refreshOccupancy = Runnable { syncOccupancy() }
    private var reservedInShade = false
    private var collapsePending = false
    private var lastLayout: LayoutParams? = null
    private var home = false
    private var fullscreen = false
    private var tint = Color.WHITE
    private var locked = false
    private var homeStyle = 29
    private var lockStyle = 29
    private val style get() = if (locked && lockProfile != null) lockStyle else homeStyle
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
    private var awaitingUnlockIsland = false
    private val unlockTimeout = Runnable {
        awaitingUnlockIsland = false
        update()
    }

    private fun clearUnlockHandoff() {
        if (!awaitingUnlockIsland) return
        awaitingUnlockIsland = false
        handler.removeCallbacks(unlockTimeout)
    }

    private val unlockListener = object : BiometricUnlockController.BiometricUnlockEventsListener {
        override fun onModeChanged(mode: Int) {
            if (mode != BiometricUnlockController.MODE_UNLOCK_COLLAPSING ||
                biometricUnlock.get().biometricType != BiometricSourceType.FINGERPRINT) return

            val user = users.userId
            fun active(key: String) = Settings.System.getIntForUser(resolver, key, 0, user) != 0
            if (!active(Settings.System.STATUS_BAR_SHOW_DYNAMIC_ISLAND) ||
                !active("status_bar_dynamic_island_unlock")) return
            if (context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE &&
                active(Settings.System.STATUS_BAR_DYNAMIC_ISLAND_DISABLE_IN_LANDSCAPE)) return

            // Keyguard can disappear before Compose publishes the unlock chip. Keep the
            // overlay detached across that gap, even if a panel or task callback refreshes it.
            clearUnlockHandoff()
            awaitingUnlockIsland = true
            // A filtered or cancelled event may never acquire the cutout.
            handler.postDelayed(unlockTimeout, 1000L)
            update()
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
        clearUnlockHandoff()
        homeProfile = JSONObject()
        lockProfile = null
        reload()
    }

    private fun reload() {
        val next = NotchStyleView.parse(Settings.Secure.getStringForUser(
            resolver, NotchStyleView.KEY, users.userId))
        val separate = if (next.optBoolean("followHome", true)) null
            else next.optJSONObject("lockProfile")
        homeStyle = selectedStyle(next, homeProfile, homeStyle)
        lockStyle = separate?.let { selectedStyle(it, lockProfile, lockStyle) } ?: 29
        homeProfile = next
        lockProfile = separate
        // Keep the state listener while either profile can become visible.
        val active = next.optBoolean("enabled") || separate?.optBoolean("enabled") == true
        if (enabled != active) {
            enabled = active
            if (enabled) {
                locked = status.state != StatusBarState.SHADE
                panelExpanded = currentPanelExpanded()
                if (!SceneContainerFlag.isEnabled) {
                    panelJob = scope.launch(Dispatchers.Main.immediate) {
                        shadeRepository.get().legacyShadeExpansion
                            .map { it > 0f }
                            .distinctUntilChanged()
                            .collect { if (!locked) handlePanelExpansion(it) }
                    }
                }
                commands.addCallback(this)
                broadcasts.registerReceiver(
                    shutdownReceiver, IntentFilter(Intent.ACTION_SHUTDOWN),
                    user = UserHandle.ALL, flags = Context.RECEIVER_NOT_EXPORTED,
                )
                status.addCallback(this)
                configuration.addCallback(this)
            } else {
                panelJob?.cancel()
                panelJob = null
                panelExpanded = false
                commands.removeCallback(this)
                broadcasts.unregisterReceiver(shutdownReceiver)
                fullscreen = false
                tint = Color.WHITE
                status.removeCallback(this)
                configuration.removeCallback(this)
            }
        }
        // Fingerprint events can arrive before the state switches to the home profile.
        val unlock = homeProfile.optBoolean("enabled") && homeProfile.optInt("opacity", 100) > 0 &&
            homeProfile.optBoolean("island", true)
        if (unlock != watchingUnlock) {
            watchingUnlock = unlock
            if (unlock) {
                biometricUnlock.get().addListener(unlockListener)
            } else {
                biometricUnlock.get().removeListener(unlockListener)
                clearUnlockHandoff()
            }
        }
        applyProfile()
    }

    private fun selectedStyle(next: JSONObject, previous: JSONObject?, current: Int): Int {
        val selected = next.optInt("style", 29)
        return if (next.optBoolean("shuffle") && previous?.optBoolean("enabled") == true &&
            previous.optInt("style", 29) == selected) current else selected
    }

    // A lock-only profile never needs to query the foreground task. Sample it
    // synchronously when returning to an unlocked profile, before revealing the window.
    private fun watchTasks() {
        val watch = enabled && !locked && !status.isDozing && hasArtwork() &&
            config.optBoolean("home", true) != config.optBoolean("apps", true)
        if (watchingTasks == watch) return
        watchingTasks = watch
        val listeners = TaskStackChangeListeners.getInstance()
        if (watch) {
            listeners.registerTaskStackListener(this)
            home = isHomeTask()
        } else {
            listeners.unregisterTaskStackListener(this)
        }
    }

    private fun hasArtwork() = config.optBoolean("enabled") && config.optInt("opacity", 100) > 0

    private fun applyProfile(enteringKeyguard: Boolean = false) {
        watchTasks()
        watchCamera(hasArtwork() && config.optBoolean("camera", true))
        watchOccupancy()
        update(refresh = true, enteringKeyguard = enteringKeyguard)
    }

    private fun watchOccupancy() {
        val active = hasArtwork()
        val lunaris = active && config.optBoolean("island", true)
        val dynamic = active && config.optBoolean("dynamic", lunaris)
        val ring = active && config.optBoolean("ring", true)
        val sources = (if (lunaris) NotchIslandVisibility.ISLAND else 0) or
            (if (dynamic) NotchIslandVisibility.BAR else 0) or
            (if (ring) NotchIslandVisibility.RING else 0)
        if (sources == watchedSources) return
        watchedSources = sources
        NotchIslandVisibility.setOverlayMask(if (attached) sources else 0)
        handler.removeCallbacks(refreshOccupancy)
        NotchIslandVisibility.onChange = null
        reservedInShade = false
        visibilityJob?.cancel()
        visibilityJob = null
        islandInShade = false
        islandOccupied = islandClaimed()
        occupied = islandOccupied || ringClaimed()
        if (sources == 0) return

        // Never remove a window inside Compose apply or a ring draw. The incoming
        // host waits for detach and the next traversal draws it in the clear.
        NotchIslandVisibility.onChange = { source ->
            if (source and watchedSources != 0) {
                if (panelExpanded && source != NotchIslandVisibility.RING &&
                    NotchIslandVisibility.claimed(source)) {
                    islandInShade = true
                }
                handler.removeCallbacks(refreshOccupancy)
                handler.post(refreshOccupancy)
            }
        }
        if (dynamic) {
            val bar = islandProvider.get()
            visibilityJob = scope.launch(Dispatchers.Main.immediate) {
                combine(bar.chipState, bar.isExpanded, bar.isEnabled) { chip, open, on ->
                    open || (on && chip?.keyguardContext == false)
                }.distinctUntilChanged().collect { syncOccupancy() }
            }
        }
    }

    private fun ringClaimed() =
        NotchIslandVisibility.claimed(watchedSources and NotchIslandVisibility.RING)

    private fun islandClaimed() =
        NotchIslandVisibility.claimed(watchedSources and
            (NotchIslandVisibility.ISLAND or NotchIslandVisibility.BAR)) ||
        // The model can still describe the home chip until the next collection.
        // On keyguard only the actual Compose host can reserve the cutout.
        (!locked && watchedSources and NotchIslandVisibility.BAR != 0 && islandProvider.get().let {
            it.isExpanded.value || (it.isEnabled.value && it.chipState.value?.keyguardContext == false)
        })

    private fun syncOccupancy() {
        islandOccupied = islandClaimed()
        if (panelExpanded && islandOccupied) islandInShade = true
        val active = islandOccupied || ringClaimed()
        if (occupied == active) return
        occupied = active
        if (!active && !keyguardEntryPending) deferReveal(180L)
        update()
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

    private fun isHomeTask(): Boolean {
        val task = ActivityTaskManager.getInstance().getTasks(1).firstOrNull()
        return task?.configuration?.windowConfiguration?.activityType ==
            WindowConfiguration.ACTIVITY_TYPE_HOME
    }

    override fun onTaskStackChanged() {
        if (!watchingTasks) return
        val next = isHomeTask()
        if (home == next) return
        home = next
        update()
    }

    override fun onStateChanged(newState: Int) {
        if (newState != StatusBarState.KEYGUARD) keyguardEntryPending = false
        val wasLocked = locked
        locked = newState != StatusBarState.SHADE
        if (wasLocked == locked) {
            update(true)
            return
        }
        if (config.optBoolean("enabled") && config.optBoolean("shuffle")) {
            if (!locked) homeStyle = shuffled(homeStyle)
            else if (lockProfile != null) lockStyle = shuffled(lockStyle)
        }
        applyProfile(enteringKeyguard = newState == StatusBarState.KEYGUARD)
        handlePanelExpansion(currentPanelExpanded())
    }

    private fun shuffled(current: Int): Int {
        val count = NotchStyleView.LAST - NotchStyleView.FIRST + 1
        return NotchStyleView.FIRST + (current - NotchStyleView.FIRST +
            Random.nextInt(1, count)) % count
    }

    // Legacy QS can keep the combined expansion nonzero after the physical panel
    // closes. Use the same panel edge for both gestures on the unlocked shade.
    private fun currentPanelExpanded(): Boolean =
        if (locked || SceneContainerFlag.isEnabled) status.isExpanded
        else shadeRepository.get().legacyShadeExpansion.value > 0f

    override fun onExpandedChanged(isExpanded: Boolean) {
        if (locked || SceneContainerFlag.isEnabled) handlePanelExpansion(isExpanded)
    }

    private fun handlePanelExpansion(isExpanded: Boolean) {
        if (panelExpanded == isExpanded) return
        panelExpanded = isExpanded
        // Remember ownership even if the host is disposed while the shade is open.
        if (isExpanded) {
            islandInShade = islandInShade || islandOccupied || islandClaimed()
        } else {
            if (islandInShade || islandOccupied || islandClaimed()) deferReveal(350L)
            islandInShade = false
        }
        reservedInShade = isExpanded && occupied && watchedSources != 0
        if (!isExpanded && watchedSources != 0 && (!attached || fadingOut)) {
            if (fadingOut) hide(immediate = true)
            // Let returning hosts publish their cutout claims during traversal.
            // Recheck live state after the frame, including a possible shade reversal.
            if (!collapsePending) {
                collapsePending = true
                Choreographer.getInstance().postFrameCallback {
                    handler.post {
                        collapsePending = false
                        update()
                    }
                }
            }
            return
        }
        update()
    }

    override fun onDozingChanged(isDozing: Boolean) {
        if (isDozing) {
            keyguardEntryPending = false
            clearUnlockHandoff()
        }
        watchTasks()
        update(enteringKeyguard = !isDozing && status.state == StatusBarState.KEYGUARD)
    }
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
        val tintChanged = !locked && color != tint && config.optInt("color") == 1
        val visibilityChanged = !locked && fullscreen != hidden
        fullscreen = hidden
        tint = color
        if (enabled && (visibilityChanged || tintChanged)) update(tintChanged)
    }

    private var fadingOut = false
    private var resumeAfter = 0L
    private val reveal = Runnable { update(true) }

    private fun deferReveal(delay: Long) {
        resumeAfter = maxOf(resumeAfter, android.os.SystemClock.uptimeMillis() + delay)
    }

    private fun fadeIn() {
        val onLockscreen = locked && status.state == StatusBarState.KEYGUARD
        view.animate().alpha(1f)
            .setInterpolator(if (onLockscreen) android.view.animation.DecelerateInterpolator()
                else android.view.animation.AccelerateDecelerateInterpolator())
            .setDuration(if (onLockscreen) 200L else 160L)
            .start()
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
            view.animate().alpha(0f)
                .setInterpolator(android.view.animation.AccelerateDecelerateInterpolator())
                .setDuration(100L).withEndAction {
                if (fadingOut) detach()
            }.start()
        }
    }

    private fun detach() {
        fadingOut = false
        if (attached) {
            wm.removeViewImmediate(view)
            attached = false
            publishVisibility()
            NotchIslandVisibility.setOverlayMask(0)
            lastLayout = null
        }
    }

    private fun update(refresh: Boolean = false, enteringKeyguard: Boolean = false) {
        if (shuttingDown) return
        try {
            if (enteringKeyguard) keyguardEntryPending = true
            if (!enabled || !hasArtwork() || !locked || status.isDozing ||
                busy.isNotEmpty() || ringClaimed() || awaitingUnlockIsland ||
                (keyguardEntryPending && biometricUnlock.get().isWakeAndUnlock)) {
                keyguardEntryPending = false
            }
            updateDecoration(refresh, keyguardEntryPending)
        } finally {
            publishVisibility()
        }
    }

    private fun updateDecoration(refresh: Boolean, enteringKeyguard: Boolean) {
        if (refresh) needsRefresh = true
        // Never fade over a camera, island or progress ring. Suppress short gaps
        // between host transitions and recheck every policy before revealing.
        val island = islandClaimed()
        if (panelExpanded && island) islandInShade = true
        val claimed = island || ringClaimed()
        // Keyguard reports an expanded panel even with the shade closed. Only the
        // actual shade should retain a reservation after the live owner releases it.
        if (enteringKeyguard && !claimed && busy.isEmpty() && !awaitingUnlockIsland) {
            keyguardEntryPending = false
            occupied = false
            islandOccupied = false
            islandInShade = false
            resumeAfter = 0L
            handler.removeCallbacks(reveal)
        }
        if (watchedSources == 0 || !panelExpanded || status.state == StatusBarState.KEYGUARD) {
            reservedInShade = false
        } else if (occupied || claimed) {
            reservedInShade = true
        }
        if (awaitingUnlockIsland) {
            if (!NotchIslandVisibility.claimed(NotchIslandVisibility.ISLAND)) {
                return hide(immediate = true)
            }
            clearUnlockHandoff()
        }
        if (busy.isNotEmpty() || occupied || claimed || reservedInShade) {
            deferReveal(180L)
            hide(immediate = true)
            // A short claim can end before the combined flow emits either edge.
            if (claimed && !occupied && !reservedInShade) handler.postAtTime(reveal, resumeAfter)
            return
        }
        if (!enabled || !hasArtwork() || status.isDozing) {
            return hide(immediate = true)
        }
        val shade = status.state == StatusBarState.SHADE_LOCKED || (!locked && panelExpanded)
        if (shade && !config.optBoolean("shade")) return hide()
        if (locked && !homeProfile.has("followHome") &&
            !homeProfile.optBoolean("keyguard", true)) return hide()
        if (!locked && !shade && (!config.optBoolean(if (home) "home" else "apps", true) ||
                (fullscreen && !config.optBoolean("fullscreen")))) return hide()
        if (collapsePending && !attached && !enteringKeyguard) return
        if (android.os.SystemClock.uptimeMillis() < resumeAfter) {
            handler.removeCallbacks(reveal)
            handler.postAtTime(reveal, resumeAfter)
            return
        }
        if (fadingOut) {
            fadingOut = false
            view.animate().cancel()
            fadeIn()
        }
        if (attached && !needsRefresh) return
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
        needsRefresh = false
        val useLockProfile = locked && lockProfile != null
        if (attached && !enteringKeyguard && renderedLockProfile != useLockProfile) {
            view.animate().cancel()
            view.alpha = 0f
            fadeIn()
        }
        renderedLockProfile = useLockProfile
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
                NotchIslandVisibility.setOverlayMask(watchedSources)
                fadeIn()
            }
            lastLayout = lp
        } catch (e: WindowManager.BadTokenException) {
            Log.w("NotchStyle", "Could not attach decoration", e)
        } catch (e: WindowManager.InvalidDisplayException) {
            Log.w("NotchStyle", "Display removed", e)
        }
    }
}
