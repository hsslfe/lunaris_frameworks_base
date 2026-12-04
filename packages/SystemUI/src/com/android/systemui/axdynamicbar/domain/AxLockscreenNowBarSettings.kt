/*
 * Copyright (C) 2026 Lunaris AOSP
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.axdynamicbar.domain

import android.content.ContentResolver
import android.provider.Settings
import com.android.systemui.islandevents.model.IslandEvent

/**
 * Independent lock-screen Now Bar mode. The classic Lunaris music pill remains unchanged when
 * [enabled] is false. When true, all seven looks use these same adjustable appearance values.
 * Expanded Lunaris Bar settings are intentionally never touched.
 */
data class AxLockscreenNowBarSettings(
    val enabled: Boolean = false,
    val look: Int = 0,
    val material: Int = 1,
    val color: Int = 1,
    val opacity: Int = 100,
    val outline: Int = 1,
    val shadow: Int = 0,
    val more: Int = 0,
    val height: Int = 58,
    val width: Int = 180,
    val corners: Int = 100,
    val raise: Int = 0,
    val art: Int = 0,
    val buttons: Int = 1,
    val text: Int = 1,
    val textSize: Int = 13,
    val scrollText: Boolean = true,
    val wave: Boolean = false,
    val music: Boolean = true,
    val timers: Boolean = true,
    val calls: Boolean = true,
    val hideCall: Boolean = true,
    val live: Boolean = true,
    val scores: Boolean = true,
    val recording: Boolean = true,
    val charging: Boolean = false,
    // Now Bar-only charging display: 0 = while charging, 1 = always.
    // When idle in Always mode, the compact battery pill is not an activity.
    val batteryMode: Int = 0,
    val flashlight: Boolean = false,
    val hotspot: Boolean = false,
    val buds: Boolean = true,
    val liveApps: Set<String> = emptySet(),
    val notifications: Boolean = true,
    val colorOsSwipeUp: Boolean = true,
    val expandedCosTileBackground: Boolean = false,
    val expandedWallpaperDim: Boolean = false,
    val expandedWallpaperDimAmount: Int = 75,
    val edgeGradient: Boolean = false,
    val edgeBlur: Boolean = false,
    val edgeBlurRadius: Int = 5,
    val edgeIntensity: Int = 80,
    val edgeWidth: Int = 10,
    val edgeAngle: Int = 135,
    val edgeCustom: Boolean = false,
    val edgeStart: Int = 0,
    val edgeEnd: Int = 0,
    val edgeTransition: Boolean = true,
    val mediaProgress: Int = 0,
    val progressWidth: Int = 15,
    val progressOffset: Int = 0,
    val progressOpacity: Int = 100,
    val progressCustom: Boolean = false,
    val progressColor: Int = 0,
    val progressGlow: Boolean = false,
    val progressAnimate: Boolean = true,
    val musicHeight: Int = 58,
    val musicWidth: Int = 180,
    val musicCorners: Int = 100,
    val musicRaise: Int = 0,
) {
    /** Resolve geometry once for the displayed activity; every renderer uses the same fields. */
    fun forEvent(event: IslandEvent?): AxLockscreenNowBarSettings =
        if (enabled && (event is IslandEvent.Media || event is IslandEvent.NowPlaying)) {
            copy(height = musicHeight, width = musicWidth, corners = musicCorners, raise = musicRaise)
        } else this

    // Null means the Now Bar is disabled. An enabled bar can have no activity sources.
    val sourceTypes: Set<String>? = if (!enabled) null else buildSet {
        if (music) addAll(listOf("media", "now_playing"))
        if (timers) addAll(listOf("timer", "stopwatch", "alarm"))
        if (calls) add("call")
        if (notifications) add("notification")
        if (live) add("promoted_ongoing")
        if (scores) add("sports")
        if (recording) add("audio_recording")
        if (charging) add("charging")
        if (flashlight) add("torch")
        if (hotspot) add("hotspot")
        if (buds) add("bluetooth")
    }

    /** Only the original Now Bar activity categories are shown when this mode is selected. */
    fun shows(event: IslandEvent): Boolean = when (event) {
        is IslandEvent.Media, is IslandEvent.NowPlaying -> music
        is IslandEvent.Timer, is IslandEvent.Stopwatch, is IslandEvent.Alarm -> timers
        is IslandEvent.Call -> calls
        is IslandEvent.Notification -> notifications
        is IslandEvent.AudioRecording -> recording
        is IslandEvent.Charging -> charging
        is IslandEvent.Torch -> flashlight
        is IslandEvent.Hotspot -> hotspot
        is IslandEvent.Bluetooth -> buds
        is IslandEvent.Sports -> scores
        is IslandEvent.PromotedOngoing -> live &&
            (liveApps.isEmpty() || event.sbn.packageName in liveApps)
        is IslandEvent.AospChip -> live
        else -> false
    }

    companion object {
        val KEYS = arrayOf(
            "now_bar", "now_bar_look", "now_bar_material", "now_bar_color",
            "now_bar_opacity", "now_bar_outline", "now_bar_shadow", "now_bar_more",
            "now_bar_height", "now_bar_width", "now_bar_corners", "now_bar_raise",
            "now_bar_music_height", "now_bar_music_width", "now_bar_music_corners",
            "now_bar_music_raise",
            "now_bar_art", "now_bar_buttons", "now_bar_text", "now_bar_text_size",
            "now_bar_scroll_text", "now_bar_wave", "now_bar_music", "now_bar_timers", "now_bar_calls",
            "now_bar_live_updates", "now_bar_live_apps", "now_bar_scores",
            "now_bar_expanded_cos_tile_bg",
            "now_bar_expanded_wallpaper_dim",
            "now_bar_expanded_wallpaper_dim_amount",
            "now_bar_recording", "now_bar_charging", "now_bar_battery_mode",
            "now_bar_flashlight", "now_bar_hotspot", "now_bar_buds",
            "now_bar_hide_call", "now_bar_notifications", "now_bar_coloros_swipe_up",
            "now_bar_fx_edge_gradient",
            "now_bar_fx_edge_blur",
            "now_bar_fx_edge_blur_radius",
            "now_bar_fx_edge_intensity",
            "now_bar_fx_edge_width",
            "now_bar_fx_edge_angle",
            "now_bar_fx_edge_custom",
            "now_bar_fx_edge_start",
            "now_bar_fx_edge_end",
            "now_bar_fx_edge_transition",
            "now_bar_fx_media_progress",
            "now_bar_fx_progress_width",
            "now_bar_fx_progress_offset",
            "now_bar_fx_progress_opacity",
            "now_bar_fx_progress_custom",
            "now_bar_fx_progress_color",
            "now_bar_fx_progress_glow",
            "now_bar_fx_progress_animate",
        )

        fun read(resolver: ContentResolver, userId: Int): AxLockscreenNowBarSettings {
            fun value(key: String, fallback: Int): Int =
                Settings.System.getIntForUser(resolver, key, fallback, userId)
            fun on(key: String, fallback: Boolean): Boolean =
                value(key, if (fallback) 1 else 0) != 0
            val packages = Settings.System.getStringForUser(
                resolver, "now_bar_live_apps", userId
            )?.split(",")?.filter { it.isNotBlank() }?.toSet() ?: emptySet()
            return AxLockscreenNowBarSettings(
                enabled = on("now_bar", false),
                look = value("now_bar_look", 0).coerceIn(0, 6),
                material = value("now_bar_material", 1).coerceIn(0, 1),
                color = value("now_bar_color", 1).coerceIn(0, 2),
                opacity = value("now_bar_opacity", 100).coerceIn(0, 100),
                outline = value("now_bar_outline", 1).coerceIn(0, 2),
                shadow = value("now_bar_shadow", 0).coerceIn(0, 2),
                more = value("now_bar_more", 0).coerceIn(0, 2),
                height = value("now_bar_height", 58).coerceIn(48, 96),
                // Convert previously stored three-choice values until Settings
                // opens and migrates them to the new dp seekbar.
                width = when (val savedWidth = value("now_bar_width", 180)) {
                    0 -> 130
                    1 -> 180
                    2 -> 320
                    else -> savedWidth.coerceIn(120, 420)
                },
                corners = value("now_bar_corners", 100).coerceIn(20, 100),
                raise = value("now_bar_raise", 0).coerceIn(0, 40),
                art = value("now_bar_art", 0).coerceIn(0, 3),
                buttons = value("now_bar_buttons", 1).coerceIn(0, 2),
                text = value("now_bar_text", 1).coerceIn(0, 2),
                textSize = value("now_bar_text_size", 13).coerceIn(11, 17),
                scrollText = on("now_bar_scroll_text", true),
                wave = on("now_bar_wave", false),
                music = on("now_bar_music", true),
                timers = on("now_bar_timers", true),
                calls = on("now_bar_calls", true),
                hideCall = on("now_bar_hide_call", true),
                live = on("now_bar_live_updates", true),
                scores = on("now_bar_scores", true),
                recording = on("now_bar_recording", true),
                charging = on("now_bar_charging", false),
                batteryMode = value("now_bar_battery_mode", 0).coerceIn(0, 1),
                flashlight = on("now_bar_flashlight", false),
                hotspot = on("now_bar_hotspot", false),
                buds = on("now_bar_buds", true),
                liveApps = packages,
                notifications = on("now_bar_notifications", true),
                colorOsSwipeUp = on("now_bar_coloros_swipe_up", true),
                expandedCosTileBackground = on("now_bar_expanded_cos_tile_bg", false),
                expandedWallpaperDim = on("now_bar_expanded_wallpaper_dim", false),
                expandedWallpaperDimAmount = value("now_bar_expanded_wallpaper_dim_amount", 75)
                    .coerceIn(0, 100),
                edgeGradient = on("now_bar_fx_edge_gradient", false),
                edgeBlur = on("now_bar_fx_edge_blur", false),
                edgeBlurRadius = value("now_bar_fx_edge_blur_radius", 5).coerceIn(1, 16),
                edgeIntensity = value("now_bar_fx_edge_intensity", 80).coerceIn(0, 100),
                edgeWidth = value("now_bar_fx_edge_width", 10).coerceIn(1, 30),
                edgeAngle = value("now_bar_fx_edge_angle", 135).coerceIn(0, 360),
                edgeCustom = on("now_bar_fx_edge_custom", false),
                edgeStart = value("now_bar_fx_edge_start", 0),
                edgeEnd = value("now_bar_fx_edge_end", 0),
                edgeTransition = on("now_bar_fx_edge_transition", true),
                mediaProgress = value("now_bar_fx_media_progress", 0).coerceIn(0, 5),
                progressWidth = value("now_bar_fx_progress_width", 15).coerceIn(5, 35),
                progressOffset = value("now_bar_fx_progress_offset", 0).coerceIn(0, 12),
                progressOpacity = value("now_bar_fx_progress_opacity", 100).coerceIn(0, 100),
                progressCustom = on("now_bar_fx_progress_custom", false),
                progressColor = value("now_bar_fx_progress_color", 0),
                progressGlow = on("now_bar_fx_progress_glow", false),
                progressAnimate = on("now_bar_fx_progress_animate", true),
                musicHeight = value("now_bar_music_height", 58).coerceIn(48, 96),
                musicWidth = value("now_bar_music_width", 180).coerceIn(120, 420),
                musicCorners = value("now_bar_music_corners", 100).coerceIn(20, 100),
                musicRaise = value("now_bar_music_raise", 0).coerceIn(0, 40),
            )
        }
    }
}
