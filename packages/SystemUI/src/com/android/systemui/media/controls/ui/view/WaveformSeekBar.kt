/*
 * Copyright (C) 2025-2026 AxionOS
 * Copyright (C) 2026 Lunaris AOSP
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
package com.android.systemui.media.controls.ui.view

import android.content.Context
import android.util.AttributeSet
import com.android.systemui.media.MediaSessionManager

class WaveformSeekBar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = android.R.attr.seekBarStyle,
) : WaveformTrack(context, attrs, defStyleAttr), MediaSessionManager.MediaDataListener {
    var followsMediaColors = true

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (followsMediaColors) MediaSessionManager.get().addListener(this)
    }

    override fun onDetachedFromWindow() {
        MediaSessionManager.get().removeListener(this)
        super.onDetachedFromWindow()
    }

    override fun onMediaColorsChanged(color: Int) {
        if (followsMediaColors) {
            post { if (followsMediaColors && isAttachedToWindow) setWaveformColor(color) }
        }
    }
}
