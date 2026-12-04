/*
 * Copyright (C) 2026 Lunaris AOSP
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.qs.panels.ui.media

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.graphics.drawable.BitmapDrawable
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp
import com.android.systemui.common.shared.model.Icon
import com.android.systemui.media.remedia.domain.model.MediaSessionModel
import com.android.systemui.media.remedia.ui.compose.LocalMediaAnimationsEnabled
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs

private data class GlassPalette(val top: Color, val bottom: Color)

private val NeutralGlass = GlassPalette(Color(0xFF777777), Color(0xFF565656))

/**
 * Opaque black glass with two softly feathered highlights and a thin specular rim.
 * Artwork is sampled only on a track/artwork change, never on playback progress.
 */
@Composable
internal fun MediaGlassBackground(
    session: MediaSessionModel?,
    artworkColors: Boolean,
    shape: Shape,
) {
    MediaGlassBackground(
        artwork = session?.background,
        fallback = session?.colorScheme?.primary,
        track = Triple(session?.key, session?.title, session?.subtitle),
        artworkColors = artworkColors,
        shape = shape,
    )
}

/** Shared by the native media card and the modular media styles. */
@Composable
internal fun MediaGlassBackground(
    artwork: Icon?,
    fallback: Color?,
    track: Any?,
    artworkColors: Boolean,
    shape: Shape,
    modifier: Modifier = Modifier.fillMaxSize(),
    retainArtworkPalette: Boolean = false,
) {
    val palette = if (retainArtworkPalette) {
        remember(artworkColors, track) {
            mutableStateOf(if (artworkColors && fallback != null)
                GlassPalette(fallback, lerp(fallback, Color(0xFF606078), 0.3f))
            else NeutralGlass)
        }
    } else {
        remember(artwork, track, artworkColors, fallback) { mutableStateOf(NeutralGlass) }
    }
    LaunchedEffect(artwork, track, artworkColors, if (retainArtworkPalette) null else fallback) {
        if (artworkColors && artwork != null) {
            val sampled = withContext(Dispatchers.Default) {
                runCatching { sampleGlassPalette(artwork) }.getOrNull()
            }
            // A failed/partial extraction must not replace a valid palette with neutral.
            palette.value = sampled ?: if (retainArtworkPalette) palette.value else
                fallback?.let { GlassPalette(it, lerp(it, Color(0xFF606078), 0.3f)) }
                    ?: NeutralGlass
        }
    }
    val animated = LocalMediaAnimationsEnabled.current
    val top by animateColorAsState(
        palette.value.top, tween(if (animated) 260 else 0), label = "MediaGlassTop",
    )
    val bottom by animateColorAsState(
        palette.value.bottom, tween(if (animated) 260 else 0), label = "MediaGlassBottom",
    )
    val colored = artworkColors && (retainArtworkPalette || palette.value != NeutralGlass)
    val rim = remember(top, bottom, colored) {
        Brush.verticalGradient(
            0f to top.copy(alpha = if (colored) 0.67f else 0.58f),
            0.42f to Color.White.copy(alpha = 0.10f),
            0.65f to Color.White.copy(alpha = 0.09f),
            1f to bottom.copy(alpha = if (colored) 0.62f else 0.40f),
        )
    }
    Box(
        modifier.drawWithCache {
                val base = Brush.verticalGradient(
                    0f to Color(0xFF171719),
                    0.27f to Color(0xFF09090B),
                    0.68f to Color(0xFF08080A),
                    1f to Color(0xFF141416),
                )
                val radius = maxOf(size.width * 0.57f, size.height * 0.78f).coerceAtLeast(1f)
                val topGlow = Brush.radialGradient(
                    0f to top.copy(alpha = if (colored) 0.53f else 0.27f),
                    0.30f to top.copy(alpha = if (colored) 0.24f else 0.12f),
                    0.72f to top.copy(alpha = 0.035f),
                    1f to top.copy(alpha = 0f),
                    center = Offset(size.width * 0.68f, -size.height * 0.11f),
                    radius = radius,
                )
                val bottomGlow = Brush.radialGradient(
                    0f to bottom.copy(alpha = if (colored) 0.48f else 0.18f),
                    0.33f to bottom.copy(alpha = if (colored) 0.20f else 0.08f),
                    0.78f to bottom.copy(alpha = 0.025f),
                    1f to bottom.copy(alpha = 0f),
                    center = Offset(size.width * 0.24f, size.height * 1.10f),
                    radius = radius,
                )
                val sheen = Brush.verticalGradient(
                    0f to top.copy(alpha = if (colored) 0.28f else 0.19f),
                    0.045f to top.copy(alpha = 0.075f),
                    0.20f to Color.Transparent,
                    0.82f to Color.Transparent,
                    0.96f to bottom.copy(alpha = 0.07f),
                    1f to bottom.copy(alpha = if (colored) 0.25f else 0.14f),
                )
                onDrawBehind {
                    drawRect(base)
                    drawRect(topGlow)
                    drawRect(bottomGlow)
                    drawRect(sheen)
                }
            }
            .border(0.75.dp, rim, shape)
    )
}

/** Small, bounded hue histogram; retain two distinct hues when the cover contains them. */
private fun sampleGlassPalette(artwork: Icon): GlassPalette? {
    val bitmap = ((artwork as? Icon.Loaded)?.drawable as? BitmapDrawable)?.bitmap ?: return null
    if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return null
    val scaled = Bitmap.createScaledBitmap(bitmap, 40, 40, true)
    val readable = if (scaled.config == Bitmap.Config.HARDWARE)
        scaled.copy(Bitmap.Config.ARGB_8888, false) else scaled
    try {
        if (readable == null) return null
        val pixels = IntArray(readable.width * readable.height)
        readable.getPixels(pixels, 0, readable.width, 0, 0, readable.width, readable.height)
        val weights = FloatArray(12)
        val hueX = FloatArray(12)
        val hueY = FloatArray(12)
        val saturation = FloatArray(12)
        val hsv = FloatArray(3)
        for (pixel in pixels) {
            if (AndroidColor.alpha(pixel) < 128) continue
            AndroidColor.colorToHSV(pixel, hsv)
            if (hsv[1] < 0.20f || hsv[2] < 0.15f) continue
            val bin = (hsv[0] / 30f).toInt().coerceIn(0, 11)
            val weight = hsv[1] * hsv[2]
            val radians = Math.toRadians(hsv[0].toDouble())
            weights[bin] += weight
            hueX[bin] += (kotlin.math.cos(radians) * weight).toFloat()
            hueY[bin] += (kotlin.math.sin(radians) * weight).toFloat()
            saturation[bin] += hsv[1] * weight
        }
        val first = weights.indices.maxByOrNull { weights[it] } ?: return null
        if (weights[first] <= 0f) return null
        val second = weights.indices.filter {
            val distance = abs(it - first)
            minOf(distance, 12 - distance) >= 2 && weights[it] >= weights[first] * 0.13f
        }.maxByOrNull { weights[it] } ?: first
        fun tint(bin: Int): Color {
            val hue = (Math.toDegrees(kotlin.math.atan2(
                hueY[bin].toDouble(), hueX[bin].toDouble(),
            )).toFloat() + 360f) % 360f
            return Color(AndroidColor.HSVToColor(
                floatArrayOf(hue, (saturation[bin] / weights[bin]).coerceIn(0.50f, 0.92f), 0.92f)
            ))
        }
        return GlassPalette(tint(first), tint(second))
    } finally {
        if (readable != null && readable !== scaled && readable !== bitmap) readable.recycle()
        if (scaled !== bitmap) scaled.recycle()
    }
}
