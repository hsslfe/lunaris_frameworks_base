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

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.provider.Settings
import com.android.systemui.Dependency
import com.android.systemui.settings.UserTracker
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged

object MediaSeekBarSettings {
    fun read(context: Context, setting: String = MediaSeekBarStyle.NOTIFICATION_SETTING,
             userId: Int = UserHandle.USER_CURRENT): MediaSeekBarStyle {
        val resolver = context.contentResolver
        val enabled = Settings.Secure.getIntForUser(
            resolver, MediaSeekBarStyle.animationKey(setting), 1, userId)
        if (enabled == 0) return MediaSeekBarStyle.PLAIN
        return MediaSeekBarStyle.fromValue(Settings.System.getIntForUser(resolver, setting, 0, userId))
    }

    fun observe(context: Context): Flow<MediaSeekBarStyle> =
        observe(context, Settings.System.MEDIA_WAVEFORM_SEEKBAR)

    fun observe(context: Context, setting: String): Flow<MediaSeekBarStyle> =
        callbackFlow {
                val resolver = context.contentResolver
                val userTracker = Dependency.get(UserTracker::class.java)
                val observer =
                    object : ContentObserver(Handler(Looper.getMainLooper())) {
                        override fun onChange(selfChange: Boolean) {
                            trySend(read(context, setting, userTracker.userId))
                        }
                    }
                val userCallback =
                    object : UserTracker.Callback {
                        override fun onUserChanged(newUser: Int, userContext: Context) {
                            trySend(read(context, setting, newUser))
                        }
                    }
                resolver.registerContentObserver(
                    Settings.System.getUriFor(setting),
                    false,
                    observer,
                    UserHandle.USER_ALL,
                )
                resolver.registerContentObserver(
                    Settings.Secure.getUriFor(MediaSeekBarStyle.animationKey(setting)),
                    false, observer, UserHandle.USER_ALL,
                )
                userTracker.addCallback(userCallback, context.mainExecutor)
                trySend(read(context, setting, userTracker.userId))
                awaitClose {
                    resolver.unregisterContentObserver(observer)
                    userTracker.removeCallback(userCallback)
                }
            }
            .distinctUntilChanged()
}
