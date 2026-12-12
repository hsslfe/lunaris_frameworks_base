// SPDX-License-Identifier: Apache-2.0
package com.android.systemui.preview

import android.media.AudioManager
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.widget.FrameLayout
import android.widget.SeekBar
import android.widget.ImageView
import lineageos.providers.LineageSettings
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.android.systemui.axion.volume.domain.interactor.AxionVolumeDialogInteractor
import com.android.systemui.axion.volume.domain.model.*
import com.android.systemui.axion.volume.ui.composable.*
import com.android.systemui.axion.volume.ui.viewmodel.*
import com.android.systemui.haptics.slider.compose.ui.SliderHapticsViewModel
import com.android.systemui.res.R
import com.android.systemui.volume.dialog.sliders.ui.compose.SliderTrack
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
internal fun showVolume(root: FrameLayout, args: Bundle, factory: SliderHapticsViewModel.Factory) {
    when (args.getInt("style")) {
        2 -> {
            val row = LayoutInflater.from(root.context).inflate(R.layout.volume_dialog_row, root, false)
            row.requireViewById<SeekBar>(R.id.volume_row_slider).apply {
                max = 100
                progress = 67
            }
            row.requireViewById<ImageView>(R.id.volume_row_icon).apply {
                setImageResource(R.drawable.ic_volume_media)
                visibility = android.view.View.VISIBLE
            }
            (row.layoutParams as FrameLayout.LayoutParams).gravity = Gravity.CENTER
            root.addView(row)
        }
        1 -> root.compose {
            val state = remember { SliderState(.67f) }
            SliderTrack(state, true, Modifier.width(48.dp).height(220.dp), isVertical = true)
        }
        else -> root.compose {
            val scope = rememberCoroutineScope()
            val source = remember {
                PreviewAudio(LineageSettings.Secure.getInt(root.context.contentResolver,
                    LineageSettings.Secure.VOLUME_PANEL_ON_LEFT, 0) != 0)
            }
            val model = remember { AxionVolumeDialogViewModel(source, factory, scope) }
            val style = VolumeStyle.from(args.getInt("volume"))
            val compact = args.getBoolean("compact")
            LaunchedEffect(model) {
                model.visibilityState = VisibilityState.SHOWING
                delay(420)
                source.level.value = .67f
            }
            val panel = @Composable { VolumeStyleDispatcher(model, style) }
            if (compact) CompactVolumePill(model, style, preview = true, panel = panel) else panel()
        }
    }
}

/** Isolate the normal volume UI from audio, haptics and navigation. */
private class PreviewAudio(left: Boolean) : AxionVolumeDialogInteractor {
    val level = MutableStateFlow(.38f)
    private fun stream(type: Int, value: Float) = AxionVolumeStreamModel(type, value, false, 15, 0)
    override val voiceCallStream = flowOf(stream(AudioManager.STREAM_VOICE_CALL, .55f))
    override val volumeDialogState = level.map {
        AxionVolumeDialogState(volumeStreams = listOf(
            stream(AudioManager.STREAM_MUSIC, it),
            stream(AudioManager.STREAM_RING, .5f),
            stream(AudioManager.STREAM_ALARM, .8f)
        ))
    }
    override val isLeftSide = flowOf(left)
    override val isHapticEnabled = flowOf(false)
    override fun getSupportedRingerModes() = AxionVolumeDialogState().supportedRingerModes
    override fun setVolume(streamType: Int, level: Float) {}
    override fun setActiveStream(streamType: Int) {}
    override fun setRingerMode(mode: AxionRingerMode) {}
    override fun toggleMute(streamType: Int) {}
    override fun toggleCaptions() {}
    override fun setAppVolume(packageName: String, volume: Float) {}
    override fun setAppMute(packageName: String, muted: Boolean) {}
    override fun openVolumePanel() {}
    override fun openSoundSettings() {}
    override fun rescheduleTimeout() {}
    override fun setExpanded(expanded: Boolean) {}
}
