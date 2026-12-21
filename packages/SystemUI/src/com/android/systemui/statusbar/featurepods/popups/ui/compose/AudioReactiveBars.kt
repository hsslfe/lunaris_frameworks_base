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

package com.android.systemui.statusbar.featurepods.popups.ui.compose

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.NonCancellable
import java.util.concurrent.atomic.AtomicReference
import android.graphics.drawable.Drawable
import android.media.audiofx.Visualizer
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.InfiniteRepeatableSpec
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import androidx.palette.graphics.Palette
import kotlin.math.abs
import kotlin.math.sqrt
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val BAR_COUNT = 4

private const val STALE_SIGNAL_TIMEOUT_MS = 400L

private val PausedRestLevels = floatArrayOf(0.20f, 0.35f, 0.35f, 0.20f)

private val BeatSpring = spring<Float>(
    dampingRatio = 0.50f,
    stiffness = 280f,
)

private val SettleSpring = spring<Float>(
    dampingRatio = 0.72f,
    stiffness = 140f,
)

private data class IdleConfig(
    val minLevel: Float,
    val maxLevel: Float,
    val durationMs: Int,
    val phaseOffsetMs: Int,
)

private val IdleConfigs = arrayOf(
    IdleConfig(minLevel = 0.14f, maxLevel = 0.26f, durationMs = 2600, phaseOffsetMs = 300),
    IdleConfig(minLevel = 0.22f, maxLevel = 0.42f, durationMs = 2200, phaseOffsetMs = 0),
    IdleConfig(minLevel = 0.22f, maxLevel = 0.42f, durationMs = 2200, phaseOffsetMs = 150),
    IdleConfig(minLevel = 0.14f, maxLevel = 0.26f, durationMs = 2600, phaseOffsetMs = 450),
)

@Composable
fun AudioReactiveBars(
    isPlaying: Boolean,
    color: Color,
    modifier: Modifier = Modifier,
    artworkDrawable: Drawable? = null,
    barWidth: Dp = 2.5.dp,
    maxBarHeight: Dp = 13.dp,
    spacing: Dp = 1.6.dp,
    startPadding: Dp = 0.dp,
    active: Boolean = true,
    barCount: Int = BAR_COUNT,
    barStyle: Int = 0,
    glow: Boolean = false,
    motionEnabled: Boolean = true,
    drawingHeight: Dp = maxBarHeight,
    drawingHeightLimit: Dp = maxBarHeight,
    horizontalOffset: Dp = 0.dp,
    horizontalInset: Dp = 0.dp,
    customColor: Color? = null,
) {
    val count = barCount.coerceIn(2, 6)
    val captureActive = active && isPlaying && motionEnabled
    val rest = remember(count) {
        FloatArray(count) { i -> PausedRestLevels[(i * (BAR_COUNT - 1f) / (count - 1)).toInt()] }
    }
    val currentActive by rememberUpdatedState(captureActive)

    var rawAccentColor by remember { mutableStateOf<Color?>(null) }

    val paletteArtwork = if (customColor == null) artworkDrawable else null
    LaunchedEffect(paletteArtwork) {
        rawAccentColor = null
        if (paletteArtwork == null) return@LaunchedEffect
        val extracted = withContext(Dispatchers.Default) {
            runCatching {
                val bmp = paletteArtwork.toBitmap(width = 64, height = 64)
                val palette = Palette.from(bmp).generate()
                palette.vibrantSwatch?.rgb
                    ?: palette.lightVibrantSwatch?.rgb
                    ?: palette.mutedSwatch?.rgb
                    ?: palette.dominantSwatch?.rgb
            }.getOrNull()
        }
        rawAccentColor = extracted?.let { Color(it) }
    }

    val accentColor by animateColorAsState(
        targetValue = customColor ?: rawAccentColor?.let { accent ->
            Color(
                red = color.red * 0.70f + accent.red * 0.30f,
                green = color.green * 0.70f + accent.green * 0.30f,
                blue = color.blue * 0.70f + accent.blue * 0.30f,
                alpha = color.alpha,
            )
        } ?: color,
        animationSpec = tween(durationMillis = 600),
        label = "visualizer_accent",
    )

    val rawLevels = remember(count) { mutableStateListOf(*rest.toTypedArray()) }
    val animatedLevels: List<Animatable<Float, AnimationVector1D>> = remember(count) {
        List(count) { i -> Animatable(rest[i]) }
    }

    val mainHandler = remember { Handler(Looper.getMainLooper()) }

    var reactiveActive by remember(captureActive, count) { mutableStateOf(false) }

    LaunchedEffect(captureActive, count) {
        if (!captureActive) {
            rest.forEachIndexed { i, v -> rawLevels[i] = v }
            return@LaunchedEffect
        }

        val captureJob = checkNotNull(coroutineContext[kotlinx.coroutines.Job])
        // Keep one deadline while samples arrive, and no timer when capture is unavailable.
        var lastSample = 0L
        val checkSignal = object : Runnable {
            override fun run() {
                if (!captureJob.isActive) return
                val remaining = lastSample + STALE_SIGNAL_TIMEOUT_MS - SystemClock.uptimeMillis()
                if (remaining > 0) mainHandler.postDelayed(this, remaining)
                else reactiveActive = false
            }
        }
        val listener = object : Visualizer.OnDataCaptureListener {
            override fun onWaveFormDataCapture(
                visualizer: Visualizer?,
                waveform: ByteArray?,
                samplingRate: Int,
            ) {
                val safe = waveform ?: return
                if (safe.isEmpty() || !captureJob.isActive) return
                val energies = FloatArray(count) { idx ->
                    safe.windowEnergy(idx * safe.size / count, (idx + 1) * safe.size / count)
                }
                mainHandler.post {
                    if (!captureJob.isActive) return@post
                    lastSample = SystemClock.uptimeMillis()
                    if (!reactiveActive) {
                        reactiveActive = true
                        mainHandler.postDelayed(checkSignal, STALE_SIGNAL_TIMEOUT_MS)
                    }
                    for (i in energies.indices) {
                        rawLevels[i] = (rawLevels[i] * 0.55f + energies[i] * 0.45f)
                            .coerceIn(0.08f, 1f)
                    }
                }
            }

            override fun onFftDataCapture(
                visualizer: Visualizer?,
                fft: ByteArray?,
                samplingRate: Int,
            ) = Unit
        }

        val visualizerRef = AtomicReference<Visualizer?>(null)
        try {
            val created = withContext(Dispatchers.IO) {
                runCatching {
                    val v = Visualizer(0)
                    visualizerRef.set(v)
                    val captureSizes = Visualizer.getCaptureSizeRange()
                    v.captureSize = captureSizes[1].coerceAtMost(256)
                    check(v.setDataCaptureListener(
                        listener,
                        Visualizer.getMaxCaptureRate() / 2,
                        /* waveform = */ true,
                        /* fft = */ false,
                    ) == Visualizer.SUCCESS)
                    check(v.setEnabled(true) == Visualizer.SUCCESS)
                    v
                }.getOrNull()
            }
            if (created == null) {
                rest.forEachIndexed { i, v -> rawLevels[i] = v }
                return@LaunchedEffect
            }
            awaitCancellation()
        } finally {
            mainHandler.removeCallbacks(checkSignal)
            val toRelease = visualizerRef.getAndSet(null)
            if (toRelease != null) {
                withContext(NonCancellable + Dispatchers.IO) {
                    runCatching { toRelease.enabled = false }
                    runCatching { toRelease.release() }
                }
            }
        }
    }

    LaunchedEffect(count, motionEnabled) {
        if (!motionEnabled) return@LaunchedEffect
        snapshotFlow { rawLevels.toList() to currentActive }
            .distinctUntilChanged()
            .collectLatest { (targets, playing) ->
                val spec = if (playing) BeatSpring else SettleSpring
                coroutineScope {
                    targets.forEachIndexed { index, target ->
                        launch {
                            animatedLevels[index].animateTo(target, animationSpec = spec)
                        }
                    }
                }
            }
    }

    val idleFloats = if (active && motionEnabled && !reactiveActive) {
        val idleTransition = rememberInfiniteTransition(label = "visualizer_idle")
        List(count) { index ->
            val cfg = IdleConfigs[index * (BAR_COUNT - 1) / (count - 1)]
            val start = if (index % 2 == 0) cfg.minLevel else cfg.maxLevel
            val end = if (index % 2 == 0) cfg.maxLevel else cfg.minLevel
            idleTransition.animateFloat(
                initialValue = start,
                targetValue = end,
                animationSpec = InfiniteRepeatableSpec(
                    animation = tween(cfg.durationMs, delayMillis = cfg.phaseOffsetMs,
                        easing = FastOutSlowInEasing),
                    repeatMode = RepeatMode.Reverse,
                ),
                label = "idle_$index",
            )
        }
    } else emptyList()

    // Preserve the current indicator footprint even with six bars.
    val totalWidth = barWidth * BAR_COUNT + spacing * (BAR_COUNT - 1)

    Canvas(
        modifier = modifier
            .padding(start = startPadding)
            .size(width = totalWidth, height = maxBarHeight),
    ) {
        if (size.width <= 0f || size.height <= 0f) return@Canvas
        // Keep the measured footprint unchanged. Insets and offsets are draw-only.
        val inset = horizontalInset.toPx().coerceIn(0f, size.width / 4f)
        val usableWidth = size.width - 2f * inset
        val spacingPx = (spacing.toPx() * (4f / count)).coerceAtMost(usableWidth / (count * 2f))
        val barPx = ((usableWidth - spacingPx * (count - 1)) / count)
            .coerceAtLeast(0f).coerceAtMost(barWidth.toPx() * 1.35f)
        if (barPx <= 0f) return@Canvas
        // A compact caller may draw taller inside its already reserved row height.
        // If the canvas itself was constrained, do not draw outside that constraint.
        val heightLimit = if (size.height + 0.5f < maxBarHeight.toPx()) size.height
            else drawingHeightLimit.toPx()
        val maxH = drawingHeight.toPx().coerceIn(0f, heightLimit.coerceAtLeast(0f))
        if (maxH <= 0f) return@Canvas
        val originY = (size.height - maxH) / 2f
        val groupWidth = count * barPx + (count - 1) * spacingPx
        val maxShift = ((size.width - groupWidth) / 2f).coerceAtLeast(0f)
        val startX = maxShift + horizontalOffset.toPx().coerceIn(-maxShift, maxShift)
        val rootColor = customColor ?: color
        for (index in 0 until count) {
            val level = (if (reactiveActive) animatedLevels[index].value
                else idleFloats.getOrNull(index)?.value ?: rest[index]).coerceIn(0.08f, 1f)
            val position = index.toFloat() / (count - 1)
            val centerWeight = 1f - kotlin.math.abs(position * 2f - 1f)
            val heightLevel = when (barStyle) {
                1 -> (level * 0.85f + 0.15f)
                2 -> (level * (0.75f + 0.25f * centerWeight) + 0.08f)
                3 -> (level * (0.45f + 0.55f * centerWeight) + 0.10f)
                4 -> (level * (0.60f + 0.40f * position) + 0.12f)
                5 -> (0.65f + level * 0.35f) * barPx / maxH.coerceAtLeast(1f)
                else -> level
            }.coerceIn(0.04f, 1f)
            val barH = (maxH * heightLevel).coerceAtLeast(barPx * 0.45f).coerceAtMost(maxH)
            val left = startX + index * (barPx + spacingPx)
            val top = originY + if (barStyle == 4) maxH - barH else (maxH - barH) / 2f
            val radius = CornerRadius(if (barStyle == 4) barPx * 0.2f else barPx / 2f)
            val peakAlpha = if (barStyle == 2) (0.5f + level * 0.5f) else (0.65f + level * 0.35f)
            val rootAlpha = if (barStyle == 1 || barStyle == 5) peakAlpha * 0.85f else (0.22f + level * 0.18f)
            val brush = Brush.verticalGradient(
                colorStops = arrayOf(
                    0f to accentColor.copy(alpha = peakAlpha * accentColor.alpha),
                    1f to rootColor.copy(alpha = rootAlpha * rootColor.alpha),
                ),
                startY = top, endY = top + barH,
            )
            if (glow) {
                // A small soft halo around each glyph, independent of the chosen style.
                for (step in 3 downTo 1) {
                    val spread = step * 0.65.dp.toPx()
                    drawRoundRect(accentColor.copy(alpha = accentColor.alpha * (0.07f + level * 0.06f)),
                        topLeft = Offset(left - spread, top - spread),
                        size = Size(barPx + 2 * spread, barH + 2 * spread),
                        cornerRadius = CornerRadius(radius.x + spread))
                }
            }
            drawRoundRect(brush = brush, topLeft = Offset(left, top),
                size = Size(barPx, barH), cornerRadius = radius)
        }
    }
}

private fun ByteArray.windowEnergy(start: Int, end: Int): Float {
    if (start >= end || start < 0 || end > size) return 0.12f
    var sum = 0f
    var count = 0
    for (i in start until end) {
        val unsigned = this[i].toInt() and 0xFF
        val amplitude = unsigned - 128
        val n = abs(amplitude) / 128f
        sum += n * n
        count++
    }
    if (count == 0) return 0.12f
    return sqrt(sqrt(sum / count)).coerceIn(0.08f, 1f)
}
