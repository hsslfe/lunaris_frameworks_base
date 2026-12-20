/*
 * Copyright (C) 2024-2026 Lunaris AOSP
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

package com.android.systemui.media.controls.shared

enum class MediaSeekBarStyle(val value: Int) {
    // Runtime only. Disabling animation never overwrites the chosen style.
    PLAIN(-1),
    DEFAULT(0),
    WAVEFORM(1),
    GLOWING(2),
    GRADIENT_WAVE(3),
    COS(4),
    COMET_TRAIL(5),
    DUAL_TONE_GLASS(6),
    SOFT_GRADIENT(7),
    SEGMENTED_BARS(8);

    companion object {
        const val NOTIFICATION_SETTING = "media_waveform_seekbar"
        const val QS_SETTING = "qs_media_seekbar_style"
        const val NOW_BAR_SETTING = "now_bar_media_seekbar_style"
        const val NOW_PLAYING_SETTING = "nowplaying_media_seekbar_style"
        const val DYNAMIC_SETTING = "ax_dynamic_bar_media_seekbar_style"
        const val LOCKSCREEN_SETTING = "lockscreen_media_seekbar_style"
        const val ISLAND_SETTING = "lunaris_island_media_seekbar_style"

        fun fromValue(value: Int): MediaSeekBarStyle =
            entries.firstOrNull { it != PLAIN && it.value == value } ?: DEFAULT

        fun animationKey(setting: String): String = when (setting) {
            NOTIFICATION_SETTING -> "media_squiggle_animation"
            else -> setting.removeSuffix("_seekbar_style") + "_squiggle_animation"
        }
    }
}
