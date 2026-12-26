/*
 * Copyright (C) 2026 Lunaris AOSP
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.axdynamicbar.ui.compose

import android.app.WallpaperColors
import android.animation.ValueAnimator
import android.media.audiofx.Visualizer
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.State
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import com.android.systemui.axdynamicbar.domain.AxLockscreenNowBarSettings
import com.android.systemui.axdynamicbar.domain.NowBarContourSettings
import com.android.systemui.statusbar.featurepods.popups.ui.compose.BarEffects
import com.android.systemui.statusbar.featurepods.popups.ui.compose.drawContourGlow
import com.android.systemui.statusbar.featurepods.popups.ui.compose.outlineBrush
import com.android.systemui.axdynamicbar.shared.rememberMediaProgress
import com.android.systemui.islandevents.model.IslandEvent
import com.android.systemui.media.controls.ui.view.GradientWaveGeometry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Reuse the Lunaris contour shaders without changing Now Bar measurement or media state. */
internal fun nowBarContourEffects(profile: NowBarContourSettings, accent: Color): BarEffects {
    fun color(value: Int, fallback: Color) = if (value == 0) fallback else Color(value)
    val secondary = lerp(accent, Color.White, 0.35f)
    return BarEffects(
        backgroundStyle = 0, backgroundStart = Color.Transparent, backgroundEnd = Color.Transparent,
        backgroundAngle = 0, backgroundMiddle = null, backgroundGradientType = 0, gradientStrength = 0f,
        outlineStyle = profile.outlineStyle,
        outlineStart = if (profile.outlineAuto) accent else color(profile.outlineStart, accent),
        outlineEnd = if (profile.outlineAuto) secondary else color(profile.outlineEnd, secondary),
        outlineWidth = profile.outlineWidth / 10f, outlineOpacity = profile.outlineOpacity / 100f,
        outlineAngle = profile.outlineAngle, outlineMiddle = null,
        outlineGradientType = profile.outlineGradientType, outlineAnimated = profile.outlineAnimated,
        outlineSpeed = profile.outlineSpeed,
        glowFollowsOutline = profile.outerGlowFollowsOutline,
        innerGlow = profile.innerGlow, outerGlow = profile.outerGlow,
        glowColor = if (profile.outerGlowAuto) accent else color(profile.outerGlowColor, accent),
        glowStrength = profile.outerGlowStrength / 100f, glowRadius = profile.outerGlowRadius,
        progressColor = accent, trackColor = Color.Transparent, reverseProgress = false,
        animateProgress = false, callPulse = false, reducedMotion = !ValueAnimator.areAnimatorsEnabled(),
        innerGlowColor = if (profile.innerGlowAuto) accent else color(profile.innerGlowColor, accent),
        innerGlowStrength = profile.innerGlowStrength / 100f, innerGlowRadius = profile.innerGlowRadius,
        innerGlowFollowsOutline = profile.innerGlowFollowsOutline,
    )
}

internal fun Modifier.nowBarContourOverlay(
    effects: BarEffects, shape: Shape, rotation: State<Float>?,
): Modifier {
    if (!effects.innerGlow && effects.outlineStyle !in 2..4) return this
    return drawWithCache {
        val path = Path().apply {
            when (val outline = shape.createOutline(size, layoutDirection, this@drawWithCache)) {
                is Outline.Generic -> addPath(outline.path)
                is Outline.Rounded -> addRoundRect(outline.roundRect)
                is Outline.Rectangle -> addRect(outline.rect)
            }
        }
        val width = (effects.outlineWidth.dp.toPx() * 2f).coerceAtMost(size.minDimension)
        val radius = effects.innerGlowRadius.dp.toPx().coerceAtMost(size.minDimension / 2f)
        val brush = outlineBrush(effects, size.width, size.height, effects.outlineAngle)
        val glowBrush = SolidColor(effects.innerGlowColor)
        onDrawWithContent {
            drawContent()
            val current = if (rotation != null)
                outlineBrush(effects, size.width, size.height,
                    (effects.outlineAngle + rotation.value.toInt()) % 360)
            else brush
            clipPath(path) {
                if (effects.innerGlow) drawContourGlow(path, effects, radius,
                    if (effects.innerGlowFollowsOutline && effects.outlineStyle in 2..4) current else glowBrush,
                    true)
                if (effects.outlineStyle in 2..4 && width > 0f)
                    drawPath(path, current, alpha = effects.outlineOpacity, style = Stroke(width))
            }
        }
    }
}

private fun vivid(color: Color): Color {
    // Keep very dark artwork colors visible without replacing their hue.
    return if (color.luminance() < 0.12f) lerp(color, Color.White, 0.32f) else color
}

@Composable
private fun rememberNowBarPalette(event: IslandEvent.Media, fallback: Color): Pair<Color, Color> {
    val art = event.albumArt
    val base = event.mediaColor.takeIf { it != 0 }?.let { Color(it) } ?: fallback
    val default = remember(base) { vivid(base) to lerp(vivid(base), Color.White, 0.32f) }
    val extracted by produceState<Pair<Color, Color>?>(null, art, event.packageName, event.track) {
        value = null
        if (art != null) {
            value = withContext(Dispatchers.Default) {
                runCatching {
                    val copy = art.constantState?.newDrawable()?.mutate() ?: return@runCatching null
                    val colors = WallpaperColors.fromDrawable(copy)
                    val first = vivid(Color(colors.primaryColor.toArgb()))
                    val second = colors.secondaryColor?.let { vivid(Color(it.toArgb())) }
                        ?: lerp(first, Color.White, 0.32f)
                    first to second
                }.getOrNull()
            }
        }
    }
    return extracted ?: default
}

/** Capture spectrum only for an actively displayed, playing spectrum indicator. */
@Composable
private fun rememberNowBarSpectrum(active: Boolean): State<FloatArray?> {
    val levels = remember { mutableStateOf<FloatArray?>(null) }
    DisposableEffect(active) {
        levels.value = null
        if (!active) {
            onDispose { }
        } else {
            val handler = Handler(Looper.getMainLooper())
            val live = java.util.concurrent.atomic.AtomicBoolean(true)
            var visualizer: Visualizer? = null
            val listener = object : Visualizer.OnDataCaptureListener {
                override fun onWaveFormDataCapture(
                    visualizer: Visualizer?, waveform: ByteArray?, samplingRate: Int,
                ) = Unit
                override fun onFftDataCapture(
                    visualizer: Visualizer?, fft: ByteArray?, samplingRate: Int,
                ) {
                    if (!live.get() || fft == null || fft.size < 8) return
                    val bins = fft.size / 2
                    val count = 16
                    val result = FloatArray(count) { band ->
                        val start = (1 + band * (bins - 1) / count).coerceAtMost(bins - 1)
                        val end = (1 + (band + 1) * (bins - 1) / count)
                            .coerceIn(start + 1, bins)
                        var energy = 0f
                        for (i in start until end) {
                            val real = fft[i * 2].toFloat()
                            val imag = fft[i * 2 + 1].toFloat()
                            energy += real * real + imag * imag
                        }
                        (sqrt(energy / (end - start)) / 85f).coerceIn(0f, 1f)
                    }
                    handler.post {
                        if (live.get()) {
                            val previous = levels.value
                            if (previous != null) {
                                for (i in result.indices) {
                                    result[i] = previous[i] * 0.45f + result[i] * 0.55f
                                }
                            }
                            levels.value = result
                        }
                    }
                }
            }
            runCatching {
                val capture = Visualizer(0)
                visualizer = capture
                val range = Visualizer.getCaptureSizeRange()
                capture.captureSize = 256.coerceIn(range[0], range[1])
                check(capture.setDataCaptureListener(listener,
                    Visualizer.getMaxCaptureRate() / 2, false, true) == Visualizer.SUCCESS)
                check(capture.setEnabled(true) == Visualizer.SUCCESS)
            }.onFailure {
                runCatching { visualizer?.release() }
                visualizer = null
            }
            onDispose {
                live.set(false)
                handler.removeCallbacksAndMessages(null)
                runCatching { visualizer?.enabled = false }
                runCatching { visualizer?.release() }
            }
        }
    }
    return levels
}

@Composable
internal fun nowBarMediaDecoration(
    event: IslandEvent.Media,
    settings: AxLockscreenNowBarSettings,
    shape: Shape,
    foreground: Color,
    accent: Color,
    rimAlpha: Float = 1f,
): Modifier {
    val drawEdge = settings.edgeGradient && settings.edgeIntensity > 0
    val drawProgress = settings.mediaProgress != 0 && settings.progressOpacity > 0 && event.duration > 0
    if (!drawEdge && !drawProgress) return Modifier
    val needPalette = (drawEdge && !settings.edgeCustom) || (drawProgress && !settings.progressCustom)
    val palette = if (needPalette) rememberNowBarPalette(event, accent) else accent to
        lerp(accent, Color.White, 0.32f)
    val motion = ValueAnimator.areAnimatorsEnabled()
    val first = if (settings.edgeCustom) Color(settings.edgeStart.takeIf { it != 0 } ?: 0xFF79C8E8.toInt())
        else palette.first
    val second = if (settings.edgeCustom) Color(settings.edgeEnd.takeIf { it != 0 } ?: 0xFFAD91E5.toInt())
        else palette.second
    val edgeStart by animateColorAsState(first,
        tween(if (settings.edgeTransition && motion) 300 else 0), label = "now_bar_edge_start")
    val edgeEnd by animateColorAsState(second,
        tween(if (settings.edgeTransition && motion) 300 else 0), label = "now_bar_edge_end")
    val progressStart = if (settings.progressCustom)
        Color(settings.progressColor.takeIf { it != 0 } ?: 0xFF79C8E8.toInt()) else palette.first
    val progressEnd = if (settings.progressCustom)
        lerp(progressStart, Color.White, 0.35f) else palette.second
    val progressFirst by animateColorAsState(progressStart,
        tween(if (settings.edgeTransition && motion) 300 else 0), label = "now_bar_progress_start")
    val progressSecond by animateColorAsState(progressEnd,
        tween(if (settings.edgeTransition && motion) 300 else 0), label = "now_bar_progress_end")
    // Reuse the expanded media player's playback position, including seeks and playback speed.
    val fraction = if (drawProgress)
        rememberMediaProgress(event).progress.coerceIn(0f, 1f) else null
    val spectrum = rememberNowBarSpectrum(fraction != null && event.isPlaying &&
        settings.progressAnimate && motion && settings.mediaProgress == 5)
    // Observe availability here, but read the samples only during drawing. The synthetic
    // spectrum needs a frame clock only until the first real FFT arrives.
    val hasBands by remember(spectrum) { derivedStateOf { spectrum.value != null } }
    val animatePhase = settings.mediaProgress == 2 || (settings.mediaProgress == 5 && !hasBands)
    val phase: State<Float>? = if (drawProgress && event.isPlaying &&
        settings.progressAnimate && motion && animatePhase) {
        rememberInfiniteTransition(label = "now_bar_edge_motion").animateFloat(
            0f, (2 * PI).toFloat(), infiniteRepeatable(tween(1100, easing = LinearEasing)),
            label = "now_bar_edge_phase",
        )
    } else null
    val gradientWave = settings.mediaProgress == 4 && fraction != null
    val gradientAmplitude = if (gradientWave) {
        animateFloatAsState(
            targetValue = if (event.isPlaying) 1f else 0f,
            animationSpec = tween(if (settings.progressAnimate && motion) 350 else 0),
            label = "now_bar_gradient_wave_amplitude",
        )
    } else null
    val gradientPhase = if (gradientWave && event.isPlaying && settings.progressAnimate && motion &&
        settings.progressOpacity > 0) {
        rememberInfiniteTransition(label = "now_bar_gradient_wave").animateFloat(
            0f, (20 * PI).toFloat(),
            infiniteRepeatable(tween(46542, easing = LinearEasing)),
            label = "now_bar_gradient_wave_phase",
        )
    } else null
    return Modifier.drawWithCache {
        val outline = shape.createOutline(size, layoutDirection, this)
        val contour = Path().apply {
            when (outline) {
                is Outline.Rounded -> addRoundRect(outline.roundRect)
                is Outline.Rectangle -> addRect(outline.rect)
                is Outline.Generic -> addPath(outline.path)
            }
        }
        val edgeStroke = settings.edgeWidth.dp.toPx() / 10f
        val progressStroke = settings.progressWidth.dp.toPx() / 10f
        val blur = settings.edgeBlurRadius.dp.toPx()
        val intensity = settings.edgeIntensity / 100f * rimAlpha
        val progressAlpha = settings.progressOpacity / 100f * rimAlpha
        val radius = (settings.height * settings.corners / 200f).dp.toPx()
            .coerceAtMost(minOf(size.width, size.height) / 2f)
        val angle = Math.toRadians(settings.edgeAngle.toDouble())
        val dx = cos(angle).toFloat()
        val dy = sin(angle).toFloat()
        val span = (abs(dx) * size.width + abs(dy) * size.height) / 2f
        val center = Offset(size.width / 2f, size.height / 2f)
        val start = center - Offset(dx * span, dy * span)
        val end = center + Offset(dx * span, dy * span)
        val left = radius * 0.30f + progressStroke
        val right = size.width - left
        val length = (right - left).coerceAtLeast(0f)
        val wavePath = Path()
        // Scale the original 20dp notification waves to the pill's lower edge.
        // Keep the tallest crest below the activity controls, even on short pills.
        val compactWaveHeight = minOf(5.5.dp.toPx(), size.height * 0.10f)
        val compactWaveScale = minOf(0.48.dp.toPx(), length / 128f)
        val gradientWaveBrushes = if (gradientWave && length > 0f) {
            val a = progressFirst
            val b = progressSecond
            val colors = listOf(a, lerp(a, b, 0.35f), b, lerp(b, Color.White, 0.25f))
            List(GradientWaveGeometry.LAYER_COUNT) { layer ->
                Brush.horizontalGradient(
                    List(colors.size) { colors[(it + layer) % colors.size] }, left, right,
                )
            }
        } else emptyList()
        fun originalBottom(x: Float): Float {
            val delta = when {
                x < radius -> radius - x
                x > size.width - radius -> x - (size.width - radius)
                else -> 0f
            }
            val rise = radius - sqrt((radius * radius - delta * delta).coerceAtLeast(0f))
            return size.height - rise - progressStroke
        }
        // Positive offset raises every progress style without moving the pill or its content.
        // Keep enough room for the tallest spectrum bars, wave and optional glow.
        val progressHeadroom = (when (settings.mediaProgress) {
            2 -> 2.3.dp.toPx()
            4 -> compactWaveHeight
            5 -> 4.5.dp.toPx()
            else -> 0f
        }) + progressStroke / 2f + (if (settings.progressGlow) 1.5.dp.toPx() else 0f)
        val maxOffset = (minOf(originalBottom(left), originalBottom(right)) -
            progressHeadroom).coerceAtLeast(0f)
        val offset = settings.progressOffset.dp.toPx().coerceAtMost(maxOffset)
        fun bottom(x: Float): Float = originalBottom(x) - offset
        val edgeBrush = if (drawEdge) Brush.linearGradient(listOf(edgeStart, edgeEnd), start, end)
            else null
        val edgeStyle = Stroke(edgeStroke * 2f)
        val edgeBlur = if (drawEdge && settings.edgeBlur) {
            List(12) { i -> Stroke(edgeStroke * 2f + blur * 2f * ((12 - i) / 12f)) }
        } else emptyList()
        val track = SolidColor(foreground.copy(alpha = progressAlpha * 0.25f))
        val active = if (fraction == null || length <= 0f) null else when (settings.mediaProgress) {
            4 -> gradientWaveBrushes.firstOrNull() ?: SolidColor(progressFirst)
            5 -> Brush.horizontalGradient(listOf(progressFirst, progressSecond), left, right)
            else -> SolidColor(progressFirst)
        }
        val lineStyle = Stroke(progressStroke, cap = StrokeCap.Round)
        val glowStyles = if (settings.progressGlow && active != null && settings.mediaProgress != 5) {
            List(3) { i -> Stroke(progressStroke + (3 - i).dp.toPx(), cap = StrokeCap.Round) }
        } else emptyList()
        onDrawWithContent {
            if (edgeBrush != null) {
                edgeBlur.forEachIndexed { index, style ->
                    val f = (12 - index) / 12f
                    drawPath(contour, edgeBrush, alpha = intensity * 0.13f * (1f - f * 0.7f),
                        style = style)
                }
            }
            drawContent()
            if (edgeBrush != null) {
                drawPath(contour, edgeBrush, alpha = intensity, style = edgeStyle)
            }
            if (fraction != null && active != null) {
                val t = phase?.value ?: 0f
                fun linePath(from: Float, to: Float, wave: Boolean): Path {
                    wavePath.reset()
                    val n = 56
                    for (i in 0..n) {
                        val f = from + (to - from) * i / n
                        val x = left + length * f
                        val lift = if (wave) (1f + sin(f * 8f * PI.toFloat() - t)) *
                            1.15.dp.toPx() else 0f
                        val y = bottom(x) - lift
                        if (i == 0) wavePath.moveTo(x, y) else wavePath.lineTo(x, y)
                    }
                    return wavePath
                }
                fun stroke(brush: Brush, from: Float, to: Float, wave: Boolean, glow: Boolean) {
                    if (to <= from) return
                    val path = linePath(from, to, wave)
                    if (glow) glowStyles.forEach { style ->
                        drawPath(path, brush, alpha = progressAlpha * 0.12f, style = style)
                    }
                    drawPath(path, brush, alpha = if (brush === track) 1f else progressAlpha,
                        style = lineStyle)
                }
                when (settings.mediaProgress) {
                    3 -> {
                        val count = (length / 10.dp.toPx()).toInt().coerceIn(6, 30)
                        for (i in 0 until count) {
                            val from = (i + 0.16f) / count
                            val to = (i + 0.84f) / count
                            stroke(track, from, to, false, false)
                            stroke(active, from, minOf(to, fraction), false, settings.progressGlow)
                        }
                    }
                    4 -> {
                        stroke(track, 0f, 1f, false, false)
                        val playedLength = length * fraction
                        val amplitude = gradientAmplitude?.value ?: 0f
                        if (playedLength > 0f && amplitude > 0f && compactWaveScale > 0f) {
                            val samples = kotlin.math.ceil(playedLength / 1.dp.toPx())
                                .toInt().coerceIn(1, 420)
                            val wavePhase = gradientPhase?.value ?: 0f
                            for (layer in gradientWaveBrushes.indices) {
                                wavePath.reset()
                                for (i in 0..samples) {
                                    val distance = playedLength * i / samples
                                    val x = left + distance
                                    val baseline = bottom(x) - progressStroke / 2f
                                    val y = baseline - GradientWaveGeometry.lift(
                                        distance, playedLength, layer, compactWaveScale,
                                        compactWaveHeight, wavePhase, amplitude,
                                    )
                                    if (i == 0) wavePath.moveTo(x, y) else wavePath.lineTo(x, y)
                                }
                                // Follow the curved pill baseline on the return path.
                                for (i in samples downTo 0) {
                                    val x = left + playedLength * i / samples
                                    wavePath.lineTo(x, bottom(x) - progressStroke / 2f)
                                }
                                wavePath.close()
                                drawPath(wavePath, gradientWaveBrushes[layer],
                                    alpha = progressAlpha * (205 + layer * 20) / 255f)
                            }
                        }
                        stroke(active, 0f, fraction, false, settings.progressGlow)
                    }
                    5 -> {
                        val bands = spectrum.value
                        val count = (length / 4.dp.toPx()).toInt().coerceIn(12, 64)
                        for (i in 0 until count) {
                            val f = (i + 0.5f) / count
                            val x = left + length * f
                            val y = bottom(x)
                            val level = if (bands != null)
                                bands[(f * bands.size).toInt().coerceIn(0, bands.lastIndex)]
                            else abs(sin(i * 1.37f + t) * cos(i * 0.29f - t * 0.5f))
                            val h = (1.5f + 3f * level).dp.toPx()
                            val played = f <= fraction
                            val brush = if (played) active else track
                            if (played && settings.progressGlow) drawLine(brush, Offset(x, y - h),
                                Offset(x, y), strokeWidth = progressStroke + 2.dp.toPx(),
                                alpha = progressAlpha * 0.18f, cap = StrokeCap.Round)
                            drawLine(brush, Offset(x, y - h), Offset(x, y),
                                strokeWidth = progressStroke.coerceAtMost(length / count * 0.55f),
                                alpha = if (played) progressAlpha else 1f, cap = StrokeCap.Round)
                        }
                    }
                    else -> {
                        stroke(track, 0f, 1f, false, false)
                        stroke(active, 0f, fraction, settings.mediaProgress == 2, settings.progressGlow)
                    }
                }
            }
        }
    }
}
