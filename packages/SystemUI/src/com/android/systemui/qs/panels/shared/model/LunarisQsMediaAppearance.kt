/* Copyright (C) 2026 Lunaris AOSP
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.qs.panels.shared.model

import com.android.systemui.media.remedia.shared.model.MediaPlayerAppearance

/** Modular QS-only choices. Keep existing persisted values stable. */
enum class LunarisQsMediaAppearance(
    val settingValue: Int,
    val background: MediaPlayerAppearance?,
) {
    DEFAULT(5, null),
    ALBUM_IMAGE(0, MediaPlayerAppearance.ALBUM_IMAGE),
    BLURRED_ALBUM_IMAGE(1, MediaPlayerAppearance.BLURRED_ALBUM_IMAGE),
    ALBUM_ART_GRADIENT(2, MediaPlayerAppearance.ALBUM_ART_GRADIENT),
    SOLID_COLOR(3, MediaPlayerAppearance.SOLID_COLOR),
    SOLID_GRADIENT(4, MediaPlayerAppearance.SOLID_GRADIENT);

    companion object {
        fun fromSetting(value: Int): LunarisQsMediaAppearance =
            entries.firstOrNull { it.settingValue == value } ?: DEFAULT
    }
}
