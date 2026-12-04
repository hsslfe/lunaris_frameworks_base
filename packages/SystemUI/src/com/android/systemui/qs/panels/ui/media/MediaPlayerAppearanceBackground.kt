/* Copyright (C) 2026 Lunaris AOSP
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.qs.panels.ui.media

import java.io.File
import com.android.systemui.media.remedia.motionart.FadingLunarisMotionArtVideo
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.getValue
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.android.systemui.common.shared.model.Icon
import com.android.systemui.common.shared.model.asImageBitmap
import com.android.systemui.media.remedia.shared.model.MediaPlayerAppearance

/** Shared backgrounds for the lockscreen and status bar player. No playback-driven work. */
@Composable
internal fun MediaPlayerAppearanceBackground(
    appearance: MediaPlayerAppearance,
    artwork: Icon?,
    fallback: Color?,
    track: Any?,
    shape: Shape,
    modifier: Modifier = Modifier.fillMaxSize(),
    motionArt: File? = null,
    motionArtPlaying: Boolean = false,
    retainArtworkPalette: Boolean = false,
) {
    if (appearance == MediaPlayerAppearance.ALBUM_ART_GRADIENT ||
        appearance == MediaPlayerAppearance.SOLID_GRADIENT
    ) {
        MediaGlassBackground(
            artwork = artwork,
            fallback = fallback,
            track = track,
            artworkColors = appearance == MediaPlayerAppearance.ALBUM_ART_GRADIENT,
            shape = shape,
            modifier = modifier.clip(shape),
            retainArtworkPalette = retainArtworkPalette,
        )
        return
    }
    val targetBase = lerp(fallback ?: Color(0xFF303030), Color.Black, 0.72f)
    val base = if (retainArtworkPalette) {
        val animatedBase by animateColorAsState(targetBase, tween(260), label = "DynamicBarMediaBase")
        animatedBase
    } else targetBase
    Box(modifier.clip(shape).background(base)) {
        if (appearance == MediaPlayerAppearance.ALBUM_IMAGE ||
            appearance == MediaPlayerAppearance.BLURRED_ALBUM_IMAGE
        ) {
            val bitmap = remember(artwork) { (artwork as? Icon.Loaded)?.asImageBitmap() }
            if (bitmap != null || motionArt != null) {
                val blurred = appearance == MediaPlayerAppearance.BLURRED_ALBUM_IMAGE
                if (bitmap != null) Image(
                    bitmap = bitmap,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.matchParentSize().then(
                        if (blurred) Modifier.blur(40.dp) else Modifier
                    ),
                )
                if (!blurred && motionArt != null) {
                    FadingLunarisMotionArtVideo(
                        file = motionArt,
                        crop = true,
                        isPlaying = motionArtPlaying,
                        modifier = Modifier.matchParentSize(),
                    )
                }
                Box(
                    Modifier.matchParentSize()
                        .background(Color.Black.copy(alpha = 0.50f))
                        .background(Brush.verticalGradient(
                            0f to Color.Black.copy(alpha = 0.58f),
                            0.40f to Color.Transparent,
                            0.65f to Color.Transparent,
                            1f to Color.Black.copy(alpha = 0.72f),
                        ))
                        .background(Brush.horizontalGradient(
                            0f to Color.Black.copy(alpha = 0.48f),
                            0.23f to Color.Transparent,
                            0.77f to Color.Transparent,
                            1f to Color.Black.copy(alpha = 0.48f),
                        ))
                )
            }
        }
    }
}
