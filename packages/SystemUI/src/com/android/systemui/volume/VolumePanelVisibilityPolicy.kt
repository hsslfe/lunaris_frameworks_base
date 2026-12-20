/*
 * Copyright (C) 2026 The Android Open Source Project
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

package com.android.systemui.volume

import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.keyguard.domain.interactor.KeyguardInteractor
import com.android.systemui.shade.domain.interactor.ShadeInteractor
import com.android.systemui.shared.settings.data.repository.SystemSettingsRepository
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

@SysUISingleton
class VolumePanelVisibilityPolicy @Inject constructor(
    shade: ShadeInteractor,
    keyguard: KeyguardInteractor,
    settings: SystemSettingsRepository,
    @Application scope: CoroutineScope,
) {
    val dismissReason =
        combine(
            shade.isQsExpanded,
            keyguard.isKeyguardVisible,
            settings.boolSetting("volume_panel_show_in_qs", false),
            settings.boolSetting("volume_panel_show_on_lockscreen", true),
        ) { expanded, locked, showInQs, showOnLockscreen ->
            when {
                expanded && !showInQs -> Events.DISMISS_REASON_QUICK_SETTINGS_EXPANDED
                locked && !showOnLockscreen -> Events.DISMISS_REASON_LOCKSCREEN
                else -> Events.DISMISS_REASON_UNKNOWN
            }
        }.stateIn(scope, SharingStarted.Eagerly, Events.DISMISS_REASON_UNKNOWN)
}
