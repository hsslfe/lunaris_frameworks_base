/* Copyright (C) 2026 Lunaris AOSP
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.media.remedia.shared.model

enum class MediaPlayerAppearance(val settingValue: Int) {
    ALBUM_IMAGE(0),
    BLURRED_ALBUM_IMAGE(1),
    ALBUM_ART_GRADIENT(2),
    SOLID_COLOR(3),
    SOLID_GRADIENT(4);

    companion object {
        const val LOCKSCREEN_SETTING = "lockscreen_media_player_appearance"
        const val STOCK_QS_SETTING = "qs_media_player_appearance"

        fun fromSetting(value: Int): MediaPlayerAppearance =
            entries.firstOrNull { it.settingValue == value } ?: ALBUM_IMAGE
    }
}
