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

import androidx.compose.runtime.State
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import android.animation.ValueAnimator
import android.graphics.drawable.Drawable
import android.media.audiofx.Visualizer
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import androidx.palette.graphics.Palette
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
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

// Original four-bar footprint: 4 × 2.5 dp + 3 × 1.6 dp.
internal val MUSIC_INDICATOR_SLOT_WIDTH = 14.8.dp
internal const val MUSIC_INDICATOR_DEFAULT_HEIGHT = 18

// Preserve the IDs of Rounded, Spectrum and Dots.
private fun indicatorStyle(value: Int): Int = when (value) {
    1, 4, 5, in 6..13 -> value
    else -> 1
}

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
    barStyle: Int = 1,
    glow: Boolean = false,
    motionEnabled: Boolean = true,
    colorMode: Int = 2,
    customColor: Color = Color.White,
    horizontalOffset: Dp = 0.dp,
    slotWidth: Dp = barWidth * BAR_COUNT + spacing * (BAR_COUNT - 1) + 4.dp,
    slotHeight: Dp = maxBarHeight,
    drawingWidth: Dp = 20.dp,
    drawingScale: Float = 1f,
) {
    val count = barCount.coerceIn(2, 8)
    val style = indicatorStyle(barStyle)
    val captureActive = active && isPlaying && motionEnabled && ValueAnimator.areAnimatorsEnabled()
    val artwork = if (colorMode == 2) artworkDrawable else null
    val rest = remember(count) {
        FloatArray(count) { i -> PausedRestLevels[(i * (BAR_COUNT - 1f) / (count - 1)).toInt()] }
    }
    val currentActive by rememberUpdatedState(captureActive)

    var rawAccentColor by remember { mutableStateOf<Color?>(null) }

    LaunchedEffect(artwork) {
        rawAccentColor = null
        if (artwork == null) return@LaunchedEffect
        val extracted = withContext(Dispatchers.Default) {
            runCatching {
                val bmp = artwork.toBitmap(width = 64, height = 64)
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
        targetValue = when (colorMode) {
            1 -> customColor
            2 -> rawAccentColor ?: color
            else -> color
        },
        animationSpec = tween(durationMillis = if (active) 400 else 0),
        label = "visualizer_accent",
    )

    val rawLevels = remember(count) { mutableStateListOf(*rest.toTypedArray()) }
    val animatedLevels: List<Animatable<Float, AnimationVector1D>> = remember(count) {
        List(count) { i -> Animatable(rest[i]) }
    }

    val mainHandler = remember { Handler(Looper.getMainLooper()) }

    var lastCaptureUptimeMs by remember { mutableStateOf(0L) }
    var reactiveActive by remember { mutableStateOf(false) }

    LaunchedEffect(captureActive, count, barStyle) {
        lastCaptureUptimeMs = 0L
        reactiveActive = false
        if (!captureActive) {
            rest.forEachIndexed { i, v -> rawLevels[i] = v }
            return@LaunchedEffect
        } else {

            val captureJob = coroutineContext[kotlinx.coroutines.Job]
            val listener = object : Visualizer.OnDataCaptureListener {
                override fun onWaveFormDataCapture(
                    visualizer: Visualizer?,
                    waveform: ByteArray?,
                    samplingRate: Int,
                ) {
                    val safe = waveform ?: return
                    if (safe.isEmpty()) return

                    val energies = FloatArray(count) { idx ->
                        safe.windowEnergy(idx * safe.size / count, (idx + 1) * safe.size / count)
                    }
                    mainHandler.post {
                        if (captureJob?.isActive != true) return@post
                        lastCaptureUptimeMs = SystemClock.uptimeMillis()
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
                    v.setDataCaptureListener(
                        listener,
                        Visualizer.getMaxCaptureRate() / 2,
                        /* waveform = */ true,
                        /* fft = */ false,
                    )
                    v.enabled = true
                    v
                }.getOrNull()
            }
            if (created == null) {
                rest.forEachIndexed { i, v -> rawLevels[i] = v }
                return@LaunchedEffect
            }
            awaitCancellation()
        } finally {
            val toRelease = visualizerRef.getAndSet(null)
            if (toRelease != null) {
                withContext(NonCancellable + Dispatchers.IO) {
                    runCatching { toRelease.enabled = false }
                    runCatching { toRelease.release() }
                }
            }
        }
            }
    }

    LaunchedEffect(count, active) {
        if (!active) return@LaunchedEffect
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

    val phase = if (captureActive) rememberInfiniteTransition(label = "indicator_motion").animateFloat(
        initialValue = 0f, targetValue = (2 * PI).toFloat(),
        animationSpec = infiniteRepeatable(tween(8000, easing = LinearEasing)),
        label = "indicator_phase",
    ) else null

    LaunchedEffect(captureActive, count) {
        if (!captureActive) {
            reactiveActive = false
            return@LaunchedEffect
        }
        while (true) {
            reactiveActive = lastCaptureUptimeMs != 0L &&
                (SystemClock.uptimeMillis() - lastCaptureUptimeMs) < STALE_SIGNAL_TIMEOUT_MS
            kotlinx.coroutines.delay(120L)
        }
    }

    val ribbonPath = remember { Path() }
    Canvas(modifier.padding(start = startPadding).size(width = slotWidth, height = slotHeight)) {
        // Keep the entire indicator, including its halo, within the measured slot.
        val halo = if (glow) 1.5.dp.toPx() else 0f
        val margin = halo + 0.5.dp.toPx()
        // Scale artwork, never the measured footprint. Reserve halo space before shifting.
        val visualScale = drawingScale.coerceIn(0.5f, 1.5f)
        val w = minOf(drawingWidth.toPx() * visualScale, size.width - margin * 2)
        val h = minOf(maxBarHeight.toPx() * visualScale, size.height - margin * 2)
        if (w <= 0f || h <= 0f) return@Canvas
        val maxShift = ((size.width - w) / 2 - margin).coerceAtLeast(0f)
        val cx = size.width / 2 + horizontalOffset.toPx().coerceIn(-maxShift, maxShift)
        val cy = size.height / 2
        val left = cx - w / 2
        val bottom = cy + h / 2
        val t = phase?.value ?: 0f
        val tau = (2 * PI).toFloat()
        fun level(n: Int): Float = when {
            !captureActive -> rest[n]
            reactiveActive -> animatedLevels[n].value
            else -> 0.24f + 0.42f * (0.5f + 0.5f * sin(t * 5 + n * 1.2f))
        }.coerceIn(0.08f, 1f)
        var sum = 0f
        for (n in 0 until count) sum += level(n)
        val energy = sum / count
        fun tint(n: Int): Color = when (colorMode) {
            3 -> Color.hsv((n * 300f / (count - 1) + t / tau * 360f) % 360f, 0.78f, 1f)
            2 -> lerp(accentColor, Color.White, n * 0.36f / (count - 1))
            else -> accentColor
        }
        fun rounded(x: Float, y: Float, bw: Float, bh: Float, c: Color, r: Float, a: Float = 1f) {
            if (bw <= 0f || bh <= 0f) return
            if (glow && a > 0.35f) {
                for (step in 2 downTo 1) {
                    val spread = halo * step / 2f
                    drawRoundRect(c, Offset(x - spread, y - spread),
                        Size(bw + spread * 2, bh + spread * 2), CornerRadius(r + spread),
                        alpha = a * 0.10f)
                }
            }
            drawRoundRect(c, Offset(x, y), Size(bw, bh), CornerRadius(r), alpha = a)
        }
        fun dot(x: Float, y: Float, r: Float, c: Color, a: Float = 1f) {
            if (r <= 0f) return
            if (glow && a > 0.35f) {
                drawCircle(c, r + halo, Offset(x, y), alpha = a * 0.10f)
                drawCircle(c, r + halo / 2, Offset(x, y), alpha = a * 0.14f)
            }
            drawCircle(c, r, Offset(x, y), alpha = a)
        }
        fun segment(a: Offset, b: Offset, sw: Float, c: Color, alpha: Float = 1f) {
            if (glow && alpha > 0.35f) drawLine(c, a, b, sw + halo * 2,
                StrokeCap.Round, alpha = alpha * 0.12f)
            drawLine(c, a, b, sw, StrokeCap.Round, alpha = alpha)
        }
        when (style) {
            6 -> { // Orbit Pulse
                val r = minOf(w, h) * 0.34f
                val rx = r * 1.12f
                val ry = r * 0.70f
                drawOval(tint(0), Offset(cx - rx, cy - ry), Size(rx * 2, ry * 2),
                    alpha = 0.40f, style = Stroke(r * 0.10f))
                dot(cx, cy, r * (0.23f + energy * 0.28f), tint(0))
                for (n in 0 until count) {
                    val a = t * 3 + n * tau / count
                    dot(cx + cos(a) * rx, cy + sin(a) * ry,
                        r * (0.10f + level(n) * 0.09f), tint(n))
                }
            }
            7 -> { // Aurora Ribbon
                for (n in 0 until count) {
                    ribbonPath.reset()
                    val amplitude = h * (0.13f + energy * 0.22f) * (1f - n * 0.045f)
                    fun y(u: Float): Float = cy + sin(u * tau * 1.35f - t * 4 + n * 0.9f) *
                        amplitude * sin(u * PI.toFloat())
                    for (i in 0..24) {
                        val u = i / 24f
                        val x = left + w * u
                        if (i == 0) ribbonPath.moveTo(x, y(u)) else ribbonPath.lineTo(x, y(u))
                    }
                    for (i in 24 downTo 0) {
                        val u = i / 24f
                        ribbonPath.lineTo(left + w * u, y(u) + h * 0.12f * sin(u * PI.toFloat()))
                    }
                    ribbonPath.close()
                    val a = (0.64f - n * 0.055f).coerceAtLeast(0.24f)
                    if (glow) drawPath(ribbonPath, tint(n), alpha = a * 0.18f,
                        style = Stroke(halo * 1.5f))
                    drawPath(ribbonPath, Brush.horizontalGradient(listOf(tint(n), tint((n + 1) % count)),
                        left, left + w), alpha = a)
                }
            }
            8, 13 -> { // Equalizer Dots / Lumen Grid
                val rows = if (style == 8) 5 else 4
                val cell = minOf(w / count, h / rows)
                val r = cell * 0.33f
                for (n in 0 until count) {
                    val x = left + w * (n + 0.5f) / count
                    val lit = level(n) * rows
                    for (row in 0 until rows) {
                        val y = bottom - cell * (row + 0.5f)
                        val a = (lit - row).coerceIn(0.10f, 1f)
                        if (style == 8) dot(x, y, r, tint(n), a)
                        else rounded(x - r, y - r, r * 2, r * 2, tint(n), r * 0.35f, a)
                    }
                }
            }
            9 -> { // Arc Meter
                val r = minOf(w / 2f, h * 0.65f) * 0.84f
                val sw = (r * 0.18f).coerceAtMost(w / count * 0.65f)
                val y = cy + r * 0.45f
                for (n in 0 until count) {
                    val a = PI.toFloat() + n * PI.toFloat() / (count - 1)
                    val inner = r * 0.67f
                    segment(Offset(cx + cos(a) * inner, y + sin(a) * inner),
                        Offset(cx + cos(a) * r, y + sin(a) * r), sw, tint(n),
                        (energy * count * 1.7f - n).coerceIn(0.16f, 1f))
                }
            }
            10 -> { // Pulse Ring
                val r = minOf(w, h) * (0.30f + energy * 0.12f)
                val sw = r * 0.19f
                val sweep = 360f / count * 0.69f
                dot(cx, cy, r * (0.21f + energy * 0.23f), tint(0))
                for (n in 0 until count) {
                    val a = t / tau * 720f + n * 360f / count
                    val tl = Offset(cx - r, cy - r)
                    val sz = Size(r * 2, r * 2)
                    if (glow) drawArc(tint(n), a, sweep, false, tl, sz,
                        alpha = 0.15f, style = Stroke(sw + halo * 1.3f, cap = StrokeCap.Round))
                    drawArc(tint(n), a, sweep, false, tl, sz,
                        style = Stroke(sw, cap = StrokeCap.Round))
                }
            }
            11 -> { // Comet Trail
                val lane = h / count
                for (n in 0 until count) {
                    val f = (t / tau * 5f + n.toFloat() / count) % 1f
                    val r = minOf(lane * 0.31f, w * 0.075f)
                    val x = left + r + (w - 2 * r) * f
                    val y = cy - h / 2 + lane * (n + 0.5f)
                    val tail = minOf(x - left - r * 0.65f, w * (0.20f + 0.32f * level(n)))
                    val a = sin(f * PI.toFloat()).coerceAtLeast(0.12f)
                    if (tail > 0.1f) drawLine(
                        Brush.horizontalGradient(listOf(Color.Transparent, tint(n)), x - tail, x),
                        Offset(x - tail, y), Offset(x, y), strokeWidth = r * 1.25f,
                        cap = StrokeCap.Round, alpha = a)
                    dot(x, y, r, tint(n), a)
                }
            }
            else -> { // Rounded, Spectrum, Dots and Stacked Capsules
                val cell = w / count
                val bar = cell * if (style == 12) 0.72f else 0.56f
                for (n in 0 until count) {
                    val l = level(n)
                    val x = left + cell * (n + 0.5f)
                    if (style == 5) {
                        dot(x, cy, minOf(bar / 2, h / 2) * (0.65f + l * 0.35f), tint(n))
                    } else {
                        val bh = h * (0.17f + 0.83f * l)
                        val y = if (style == 4 || style == 12) bottom - bh else cy - bh / 2
                        rounded(x - bar / 2, y, bar, bh, tint(n),
                            if (style == 4) bar * 0.16f else bar / 2)
                    }
                }
            }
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
