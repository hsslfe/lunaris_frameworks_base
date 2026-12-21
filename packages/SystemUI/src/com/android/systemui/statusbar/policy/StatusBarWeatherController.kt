/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.statusbar.policy

import android.content.Context
import android.database.ContentObserver
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.provider.Settings
import android.util.Log
import android.view.View
import android.widget.TextView
import com.android.internal.util.lunaris.OmniJawsClient
import com.android.systemui.Dependency
import com.android.systemui.plugins.DarkIconDispatcher
import com.android.systemui.plugins.statusbar.StatusBarStateController
import com.android.systemui.statusbar.StatusBarState
import com.android.systemui.res.R
import com.android.systemui.settings.UserTracker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** One subscription per status bar. OmniJaws owns location, units and refresh scheduling. */
internal class StatusBarWeatherController(
    root: View,
    private val dispatcher: DarkIconDispatcher,
) : OmniJawsClient.OmniJawsObserver, DarkIconDispatcher.DarkReceiver, UserTracker.Callback {
    private val start = root.requireViewById<TextView>(R.id.status_bar_weather_start)
    private val beforeIcons = root.requireViewById<TextView>(R.id.status_bar_weather_end)
    private val afterIcons = root.requireViewById<TextView>(R.id.status_bar_weather_after_icons)
    private val center = CenteredWeatherPanel(root)
    private val visibility = WeatherVisibility(root, center)
    private val users = Dependency.get(UserTracker::class.java)
    private val resolver = root.context.contentResolver
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(Dispatchers.Main.immediate)
    private val queryLock = Mutex()
    private var query: Job? = null
    private val pendingRefresh = Runnable { queryWeather() }
    private var userContext: Context? = null
    private var attached = false
    private var client: OmniJawsClient? = null
    private var mode = OFF
    private var iconSize = 0
    private var target = start
    private val layoutListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
        dispatcher.applyDark(this)
        visibility.update()
    }
    private val preferences = object : ContentObserver(main) {
        override fun onChange(selfChange: Boolean) = configure()
    }
    private val status = Dependency.get(StatusBarStateController::class.java)
    private val keyguard = Dependency.get(KeyguardStateController::class.java)
    private var anchor: TextView? = null
    private var reading: Reading? = null
    private var locked = false
    private val stateListener = object : StatusBarStateController.StateListener {
        override fun onStateChanged(newState: Int) = configure()
        override fun onDozingChanged(isDozing: Boolean) = configure()
    }
    private val lockListener = object : KeyguardStateController.Callback {
        override fun onKeyguardShowingChanged() = configure()
    }
    private val provider = object : ContentObserver(main) {
        override fun onChange(selfChange: Boolean) = refresh()
    }

    fun attach() {
        attached = true
        users.addCallback(this, start.context.mainExecutor)
        status.addCallback(stateListener)
        keyguard.addCallback(lockListener)
        for (key in listOf(MODE, POSITION, TEXT_SIZE, ICON_SIZE, SCREENS,
                HOME_X, HOME_Y, LOCK_X, LOCK_Y)) {
            resolver.registerContentObserver(
                Settings.System.getUriFor(key), false, preferences, UserHandle.USER_ALL
            )
        }
        configure()
    }

    fun detach() {
        attached = false
        users.removeCallback(this)
        resolver.unregisterContentObserver(preferences)
        status.removeCallback(stateListener)
        keyguard.removeCallback(lockListener)
        stop()
        scope.cancel()
    }

    override fun onUserChanged(newUser: Int, userContext: Context) {
        stop()
        configure()
    }

    private fun configure() {
        if (!attached) return
        if (status.isDozing) return stop()
        fun setting(key: String, default: Int = 0) =
            Settings.System.getIntForUser(resolver, key, default, users.userId)
        val wasLocked = locked
        locked = keyguard.isShowing || status.state != StatusBarState.SHADE
        val screens = setting(SCREENS)
        val nextMode = setting(MODE)
        if (nextMode !in BOTH..ICON ||
            (locked && (screens == HOME_ONLY || keyguard.isOccluded ||
                status.state != StatusBarState.KEYGUARD)) || (!locked && screens == LOCK_ONLY)) {
            stop()
            return
        }
        val slot = when (setting(POSITION)) {
            BEFORE_ICONS -> beforeIcons
            AFTER_ICONS -> afterIcons
            CENTER -> null
            else -> start
        }
        val x = setting(if (locked) LOCK_X else HOME_X)
        val y = setting(if (locked) LOCK_Y else HOME_Y)
        // A translated child would be cropped at the status bar window boundary.
        val next = if (slot == null || locked || x != 0 || y != 0) center.view else slot
        val nextAnchor = if (next === center.view) slot else null
        val reload = mode != nextMode || locked != wasLocked || client == null
        val rebind = next !== target || nextAnchor !== anchor
        mode = nextMode
        if (rebind) {
            target.removeOnLayoutChangeListener(layoutListener)
            clear()
            target = next
            anchor = nextAnchor
            if (client != null) target.addOnLayoutChangeListener(layoutListener)
        }
        if (target === center.view) center.position(x, y, anchor, locked)
        val previousSize = iconSize
        val sp = setting(TEXT_SIZE, 14).coerceIn(8, 20).toFloat()
        target.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, sp)
        anchor?.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, sp)
        iconSize = (setting(ICON_SIZE, 16).coerceIn(10, 24) *
            target.resources.displayMetrics.density + .5f).toInt()
        if (client == null) {
            // Keep the provider cache local to the current user and away from the QS tile.
            val context = users.createCurrentUserContext(start.context)
            userContext = context
            client = OmniJawsClient().also { it.addObserver(context, this) }
            try {
                resolver.registerContentObserver(
                    OmniJawsClient.WEATHER_URI, true, provider, users.userId
                )
                resolver.registerContentObserver(
                    OmniJawsClient.SETTINGS_URI, true, provider, users.userId
                )
            } catch (e: SecurityException) {
                // Some provider versions expose updates only through the weather broadcasts.
                Log.w(TAG, "Weather settings observer unavailable", e)
            }
            dispatcher.addDarkReceiver(this)
            target.addOnLayoutChangeListener(layoutListener)
        }
        if (previousSize != iconSize) reading?.let { render(it) }
        if (reload || rebind) refresh()
    }

    private fun stop() {
        main.removeCallbacks(pendingRefresh)
        query?.cancel()
        query = null
        val old = client ?: return
        client = null
        old.removeObserver(userContext ?: start.context, this)
        userContext = null
        resolver.unregisterContentObserver(provider)
        target.removeOnLayoutChangeListener(layoutListener)
        dispatcher.removeDarkReceiver(this)
        clear()
    }

    private fun clear() {
        reading = null
        visibility.unbind()
        anchor?.apply {
            visibility = View.GONE
            text = null
            setCompoundDrawablesRelative(null, null, null, null)
            alpha = 1f
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        }
        target.visibility = View.GONE
        center.dismiss()
        target.text = null
        target.contentDescription = null
        target.setCompoundDrawablesRelative(null, null, null, null)
    }

    override fun weatherUpdated() = refresh()

    override fun weatherError(errorReason: Int) {
        if (errorReason == OmniJawsClient.EXTRA_ERROR_DISABLED) {
            main.removeCallbacks(pendingRefresh)
            query?.cancel()
            clear()
        }
    }

    private fun refresh() {
        // A single publication can notify both provider URIs and send a broadcast.
        // Coalesce callbacks before starting an uninterruptible provider query.
        if (!main.hasCallbacks(pendingRefresh)) main.post(pendingRefresh)
    }

    private fun queryWeather() {
        val source = client ?: return
        val context = userContext ?: return
        val showIcon = mode != TEMPERATURE
        query?.cancel()
        query = scope.launch {
            val data = withContext(Dispatchers.IO) {
                // Cancelling a job cannot interrupt a provider query already in progress.
                queryLock.withLock { readWeather(source, context, showIcon) }
            }
            if (data == null) clear() else render(data)
        }
    }

    private fun readWeather(
        source: OmniJawsClient,
        context: Context,
        showIcon: Boolean,
    ): Reading? {
        return try {
            source.queryWeather(context)
            val info = source.weatherInfo ?: return null
            val icon = if (showIcon && info.conditionCode >= 0) {
                source.getWeatherConditionImage(context, info.conditionCode)
            } else null
            val temp = info.temp?.takeUnless { it.isBlank() || it == "-" }
            Reading(temp?.plus(info.tempUnits.orEmpty()), info.condition, icon)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Unable to load weather", e)
            null
        }
    }

    private fun setIcon(icon: Drawable?) {
        icon?.setBounds(0, 0, iconSize, iconSize)
        target.setCompoundDrawablesRelative(icon, null, null, null)
    }

    private fun render(data: Reading) {
        val text = if (mode == ICON) null else data.temperature
        val icon = data.icon
        if (text == null && icon == null) return clear()
        reading = data
        // Reserve the same inline width so the clock chip and other icons stay put.
        anchor?.apply {
            alpha = 0f
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            this.text = text
            val spacer = icon?.let { ColorDrawable(0).apply { setBounds(0, 0, iconSize, iconSize) } }
            setCompoundDrawablesRelative(spacer, null, null, null)
            visibility = View.VISIBLE
        }
        setIcon(icon?.mutate())
        target.text = text
        target.contentDescription = listOfNotNull(data.condition, data.temperature).joinToString(", ")
        target.visibility = View.VISIBLE
        visibility.bind(target)
        dispatcher.applyDark(this)
    }

    override fun onDarkChanged(areas: ArrayList<Rect>, darkIntensity: Float, tint: Int) {
        visibility.setTint(DarkIconDispatcher.getTint(areas, target, tint))
    }

    private data class Reading(val temperature: String?, val condition: String?, val icon: Drawable?)

    private companion object {
        const val TAG = "StatusBarWeather"
        const val MODE = "status_bar_weather"
        const val POSITION = "status_bar_weather_position"
        const val BEFORE_ICONS = 1
        const val AFTER_ICONS = 4
        const val CENTER = 5
        const val SCREENS = "status_bar_weather_screens"
        const val HOME_ONLY = 0
        const val LOCK_ONLY = 1
        const val HOME_X = "status_bar_weather_horizontal_offset"
        const val HOME_Y = "status_bar_weather_vertical_offset"
        const val LOCK_X = "status_bar_weather_lock_horizontal_offset"
        const val LOCK_Y = "status_bar_weather_lock_vertical_offset"
        const val TEXT_SIZE = "status_bar_weather_text_size"
        const val ICON_SIZE = "status_bar_weather_icon_size"
        const val OFF = 0
        const val BOTH = 1
        const val TEMPERATURE = 2
        const val ICON = 3
    }
}
