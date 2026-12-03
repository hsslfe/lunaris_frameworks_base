/*
 * Copyright (C) 2026 Lunaris AOSP
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.media.remedia.data.repository

import android.provider.Settings
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.media.controls.shared.MediaSeekBarStyle
import com.android.systemui.media.remedia.shared.model.LockscreenMediaStyle
import com.android.systemui.media.remedia.shared.model.MediaPlayerAppearance
import com.android.systemui.shared.settings.data.repository.SystemSettingsRepository
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

@SysUISingleton
class LockscreenMediaSettingsRepository
@Inject
constructor(
    systemSettingsRepository: SystemSettingsRepository,
    @Application applicationScope: CoroutineScope,
) {
    val style =
        systemSettingsRepository
            .intSetting(LockscreenMediaStyle.SETTING, LockscreenMediaStyle.DEFAULT.settingValue)
            .map(LockscreenMediaStyle::fromSetting)
            .stateIn(applicationScope, SharingStarted.Eagerly, LockscreenMediaStyle.DEFAULT)

    val artworkGradient =
        systemSettingsRepository
            .intSetting("lockscreen_media_artwork_gradient", 0)
            .map { it != 0 }
            .stateIn(applicationScope, SharingStarted.Eagerly, false)

    val appearance = combine(
        systemSettingsRepository.intSetting(MediaPlayerAppearance.LOCKSCREEN_SETTING, -1),
        artworkGradient,
    ) { value, legacyGradient ->
        if (value == -1 && legacyGradient) MediaPlayerAppearance.ALBUM_ART_GRADIENT
        else MediaPlayerAppearance.fromSetting(value)
    }.stateIn(applicationScope, SharingStarted.Eagerly, MediaPlayerAppearance.ALBUM_IMAGE)

    val stockQsAppearance = systemSettingsRepository
        .intSetting(MediaPlayerAppearance.STOCK_QS_SETTING, MediaPlayerAppearance.ALBUM_IMAGE.settingValue)
        .map(MediaPlayerAppearance::fromSetting)
        .stateIn(applicationScope, SharingStarted.Eagerly, MediaPlayerAppearance.ALBUM_IMAGE)

    // Keep notification/QS media on the existing key; the lockscreen owns its selection.
    val seekBarStyle =
        systemSettingsRepository
            .intSetting(Settings.System.MEDIA_WAVEFORM_SEEKBAR, MediaSeekBarStyle.DEFAULT.value)
            .map(MediaSeekBarStyle::fromValue)
            .stateIn(applicationScope, SharingStarted.Eagerly, MediaSeekBarStyle.DEFAULT)

    val lockscreenSeekBarStyle =
        systemSettingsRepository
            .intSetting(MediaSeekBarStyle.LOCKSCREEN_SETTING, MediaSeekBarStyle.DEFAULT.value)
            .map(MediaSeekBarStyle::fromValue)
            .stateIn(applicationScope, SharingStarted.Eagerly, MediaSeekBarStyle.DEFAULT)
}
