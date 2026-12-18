/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.statusbar.policy

import android.content.Context
import android.database.ContentObserver
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.provider.Settings
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.android.internal.util.lunaris.OmniJawsClient
import com.android.systemui.Dependency
import com.android.systemui.plugins.DarkIconDispatcher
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
    private val marginObserver = object : ContentObserver(main) {
        override fun onChange(selfChange: Boolean) {
            if (attached && mode in BOTH..ICON) updatePlacement()
        }
    }
    private val provider = object : ContentObserver(main) {
        override fun onChange(selfChange: Boolean) = refresh()
    }

    fun attach() {
        attached = true
        users.addCallback(this, start.context.mainExecutor)
        for (key in listOf(MODE, POSITION, TEXT_SIZE, ICON_SIZE)) {
            resolver.registerContentObserver(
                Settings.System.getUriFor(key), false, preferences, UserHandle.USER_ALL
            )
        }
        resolver.registerContentObserver(
            Settings.System.getUriFor(START_MARGIN), false, marginObserver, UserHandle.USER_ALL
        )
        resolver.registerContentObserver(
            Settings.System.getUriFor(VERTICAL_OFFSET), false, marginObserver, UserHandle.USER_ALL
        )
        configure()
    }

    fun detach() {
        attached = false
        users.removeCallback(this)
        resolver.unregisterContentObserver(preferences)
        resolver.unregisterContentObserver(marginObserver)
        stop()
        scope.cancel()
    }

    override fun onUserChanged(newUser: Int, userContext: Context) {
        stop()
        configure()
    }

    private fun configure() {
        if (!attached) return
        val previousMode = mode
        mode = Settings.System.getIntForUser(resolver, MODE, OFF, users.userId)
        val next = when (Settings.System.getIntForUser(resolver, POSITION, 0, users.userId)) {
            BEFORE_ICONS -> beforeIcons
            AFTER_ICONS -> afterIcons
            CENTER -> center.view
            else -> start
        }
        if (next !== target || mode !in BOTH..ICON) stop()
        if (mode !in BOTH..ICON) return
        val resizeOnly = next === target && client != null && mode == previousMode
        target = next
        updatePlacement()
        val sp = Settings.System.getIntForUser(resolver, TEXT_SIZE, 14, users.userId)
        target.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, sp.coerceIn(8, 20).toFloat())
        val dp = Settings.System.getIntForUser(resolver, ICON_SIZE, 16, users.userId)
        iconSize = (dp.coerceIn(10, 24) * target.resources.displayMetrics.density + .5f).toInt()
        if (resizeOnly) {
            setIcon(target.compoundDrawablesRelative[0])
            return
        }
        if (client == null) {
            // Keep the provider cache local to the current user and away from the QS tile.
            val context = users.createCurrentUserContext(start.context)
            userContext = context
            client = OmniJawsClient().also { it.addObserver(context, this) }
            try {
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
        refresh()
    }

    private fun updatePlacement() {
        if (target === center.view) {
            center.position(Settings.System.getIntForUser(resolver, VERTICAL_OFFSET, 0, users.userId))
            return
        }
        val params = target.layoutParams as? ViewGroup.MarginLayoutParams ?: return
        val dp = Settings.System.getIntForUser(resolver, START_MARGIN, 0, users.userId)
        val px = (dp.coerceIn(0, 30) * target.resources.displayMetrics.density + .5f).toInt()
        if (params.marginStart != px) {
            params.marginStart = px
            target.layoutParams = params
        }
    }

    private fun stop() {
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
        visibility.unbind()
        target.visibility = View.GONE
        center.dismiss()
        target.text = null
        target.contentDescription = null
        target.setCompoundDrawablesRelative(null, null, null, null)
    }

    override fun weatherUpdated() = refresh()

    override fun weatherError(errorReason: Int) {
        if (errorReason == OmniJawsClient.EXTRA_ERROR_DISABLED) {
            query?.cancel()
            clear()
        }
    }

    private fun refresh() {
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
        setIcon(icon?.mutate())
        target.text = text
        target.contentDescription = listOfNotNull(data.condition, data.temperature).joinToString(", ")
        if (target === center.view) center.show()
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
        const val VERTICAL_OFFSET = "status_bar_weather_vertical_offset"
        const val START_MARGIN = "status_bar_weather_start_margin"
        const val TEXT_SIZE = "status_bar_weather_text_size"
        const val ICON_SIZE = "status_bar_weather_icon_size"
        const val OFF = 0
        const val BOTH = 1
        const val TEMPERATURE = 2
        const val ICON = 3
    }
}
