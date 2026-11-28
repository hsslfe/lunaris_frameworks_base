/*
 * Copyright (C) 2026 Lunaris AOSP
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.statusbar.featurepods.popups.ui.compose

import android.graphics.PathMeasure
import android.os.BatteryManager
import android.os.SystemClock
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import com.android.internal.util.lunaris.LunarisBarSettings
import com.android.systemui.statusbar.featurepods.popups.ui.model.PopupContentModel
import com.android.systemui.statusbar.featurepods.popups.ui.model.SystemEventKind
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

internal val LocalBarEffectsArtwork = staticCompositionLocalOf<Pair<Color, Color>?> { null }
internal val LocalBarEffectsActivity = staticCompositionLocalOf<PopupContentModel> { PopupContentModel.None }

internal fun barEffectKey(mini: Boolean, dark: Boolean, key: String): String =
    (if (mini) "mini" else "capsule") + "_fx_" + key + if (dark) "_night" else "_day"

internal data class BarEffects(
    val backgroundStyle: Int,
    val backgroundStart: Color,
    val backgroundEnd: Color,
    val backgroundAngle: Int,
    val gradientStrength: Float,
    val reflection: Float,
    val frostStrength: Float,
    val outlineStyle: Int,
    val outlineStart: Color,
    val outlineEnd: Color,
    val outlineWidth: Float,
    val outlineOpacity: Float,
    val outlineAngle: Int,
    val innerGlow: Boolean,
    val outerGlow: Boolean,
    val glowColor: Color,
    val glowStrength: Float,
    val glowRadius: Int,
    val progressColor: Color,
    val trackColor: Color,
    val reverseProgress: Boolean,
    val animateProgress: Boolean,
    val callPulse: Boolean,
    val reducedMotion: Boolean,
)

@Composable
internal fun rememberBarEffects(
    settings: LunarisBarSettings,
    mini: Boolean,
    colors: LunarisBarColors,
): BarEffects {
    val artwork = LocalBarEffectsArtwork.current
    val dark = colors.dark
    fun key(name: String) = barEffectKey(mini, dark, name)
    fun number(name: String, default: Int, max: Int) =
        settings.integer(key(name), default, 0, max)
    fun flag(name: String, default: Boolean = false) = settings.enabled(key(name), default)
    fun tint(name: String, fallback: Color): Color {
        val value = settings.integer(key(name), 0, Int.MIN_VALUE, Int.MAX_VALUE)
        return if (value == 0) fallback else Color(value)
    }
    val primary = artwork?.first ?: colors.accent
    val secondary = artwork?.second ?: lerp(primary, Color(0xFF646478), 0.40f)
    val automaticOutline = flag("outline_auto")
    val automaticGlow = flag("glow_auto")
    val inheritedOutline = if (settings.outlineColor != 0) Color(settings.outlineColor) else colors.outline
    return BarEffects(
        backgroundStyle = number("background_style", 0, 6),
        backgroundStart = tint("background_start", Color(0xFF375C73)),
        backgroundEnd = tint("background_end", Color(0xFF43335F)),
        backgroundAngle = number("background_angle", 135, 360),
        gradientStrength = number("gradient_strength", 65, 100) / 100f,
        reflection = number("reflection", 50, 100) / 100f,
        frostStrength = number("frost_strength", 65, 100) / 100f,
        outlineStyle = number("outline_style", 0, 6),
        outlineStart = if (automaticOutline) primary else tint("outline_start", inheritedOutline),
        outlineEnd = if (automaticOutline) secondary else tint("outline_end", Color(0xFF8A83C7)),
        outlineWidth = number("outline_width", (settings.outlineWidth * 10).toInt(), 30) / 10f,
        outlineOpacity = number("outline_opacity", 100, 100) / 100f,
        outlineAngle = number("outline_angle", 135, 360),
        innerGlow = flag("inner_glow"),
        outerGlow = flag("outer_glow"),
        glowColor = if (automaticGlow) primary else tint("glow_color", colors.accent),
        glowStrength = number("glow_strength", 45, 100) / 100f,
        glowRadius = number("glow_radius", 8, 24),
        progressColor = if (automaticOutline) primary else tint("progress_color", colors.accent),
        trackColor = tint("track_color", Color(0xFF404040)),
        reverseProgress = flag("progress_reverse"),
        animateProgress = flag("progress_animate", true),
        callPulse = flag("call_pulse", true),
        reducedMotion = settings.isReducedMotion,
    ).let { effects ->
        if (effects.backgroundStyle == 3)
            effects.copy(backgroundStart = primary, backgroundEnd = secondary)
        else effects
    }
}

private fun gradientEnds(width: Float, height: Float, angle: Int): Pair<Offset, Offset> {
    val radians = Math.toRadians(angle.toDouble())
    val x = cos(radians).toFloat()
    val y = sin(radians).toFloat()
    val span = (abs(x) * width + abs(y) * height) / 2f
    val center = Offset(width / 2f, height / 2f)
    val delta = Offset(x * span, y * span)
    return center - delta to center + delta
}

@Composable
internal fun BarEffectBackground(
    effects: BarEffects,
    surface: Color,
    opacity: Float,
    modifier: Modifier,
) {
    // Composite the entire effect once when the existing opacity slider is translucent.
    val layer = if (opacity < 1f) Modifier.graphicsLayer {
        alpha = opacity.coerceIn(0f, 1f)
        compositingStrategy = CompositingStrategy.Offscreen
    } else Modifier
    Box(modifier.then(layer).drawWithCache {
        val (start, end) = gradientEnds(size.width, size.height, effects.backgroundAngle)
        val radius = maxOf(size.width * 0.60f, size.height * 0.90f).coerceAtLeast(1f)
        val strength = effects.gradientStrength
        val reflection = effects.reflection
        val base = when (effects.backgroundStyle) {
            1 -> Brush.verticalGradient(listOf(surface.copy(alpha = 1f), surface.copy(alpha = 1f)))
            4 -> Brush.linearGradient(
                listOf(lerp(surface.copy(alpha = 1f), effects.backgroundStart, strength),
                    surface.copy(alpha = 1f),
                    lerp(surface.copy(alpha = 1f), effects.backgroundEnd, strength)),
                start, end,
            )
            6 -> Brush.linearGradient(
                0f to Color(0xFF26262A), 0.25f to Color(0xFF141417),
                0.50f to Color(0xFF09090B), 0.80f to Color(0xFF19191D),
                1f to Color(0xFF303035), start = start, end = end,
            )
            else -> Brush.verticalGradient(listOf(Color(0xFF171719), Color(0xFF08080A), Color(0xFF111113)))
        }
        val top = if (effects.backgroundStyle == 3) effects.backgroundStart else Color(0xFF777777)
        val bottom = if (effects.backgroundStyle == 3) effects.backgroundEnd else Color(0xFF555555)
        val radians = Math.toRadians(effects.backgroundAngle.toDouble())
        val dx = cos(radians).toFloat() * size.width * 0.36f
        val dy = sin(radians).toFloat() * size.height * 0.82f
        val center = Offset(size.width / 2f, size.height / 2f)
        val topGlow = Brush.radialGradient(
            0f to top.copy(alpha = strength * 0.65f),
            0.45f to top.copy(alpha = strength * 0.20f),
            1f to top.copy(alpha = 0f),
            center = center - Offset(dx, dy),
            radius = radius,
        )
        val bottomGlow = Brush.radialGradient(
            0f to bottom.copy(alpha = strength * 0.55f),
            0.45f to bottom.copy(alpha = strength * 0.15f),
            1f to bottom.copy(alpha = 0f),
            center = center + Offset(dx, dy),
            radius = radius,
        )
        val sheen = Brush.verticalGradient(
            0f to Color.White.copy(alpha = reflection * 0.25f),
            0.20f to Color.Transparent,
            0.82f to Color.Transparent,
            1f to Color.White.copy(alpha = reflection * 0.10f),
        )
        onDrawBehind {
            drawRect(base)
            if (effects.backgroundStyle == 2 || effects.backgroundStyle == 3) {
                drawRect(topGlow)
                drawRect(bottomGlow)
            }
            if (effects.backgroundStyle != 1) drawRect(sheen)
        }
    }) {}
}

@Composable
private fun rememberBarActivityProgress(model: PopupContentModel): Float? {
    return when (model) {
        is PopupContentModel.Media -> {
            val media = model.model
            if (media.durationMs <= 0L) return null
            var value by remember(media.packageName, media.songName, media.positionMs, media.durationMs) {
                mutableFloatStateOf((media.positionMs.toFloat() / media.durationMs).coerceIn(0f, 1f))
            }
            LaunchedEffect(media.packageName, media.songName, media.positionMs, media.durationMs,
                media.isPlaying, media.playbackSpeed) {
                val start = SystemClock.elapsedRealtime()
                do {
                    val elapsed = if (media.isPlaying)
                        ((SystemClock.elapsedRealtime() - start) * media.playbackSpeed).toLong() else 0L
                    value = ((media.positionMs + elapsed).toFloat() / media.durationMs).coerceIn(0f, 1f)
                    if (!media.isPlaying || value >= 1f) break
                    delay(250L)
                } while (true)
            }
            value
        }
        is PopupContentModel.SystemEvent ->
            if (model.kind == SystemEventKind.Timer) rememberTimerProgress(model) ?: model.progress
            else model.progress?.coerceIn(0f, 1f)
        is PopupContentModel.Utility -> {
            if (model.card.type != "battery") return null
            val battery = rememberLunarisBarBattery()
            val scale = (battery?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100).coerceAtLeast(1)
            battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, 0)?.toFloat()?.div(scale)?.coerceIn(0f, 1f)
        }
        else -> null
    }
}

@Composable
internal fun BarEffectOutline(
    effects: BarEffects,
    shape: Shape,
    width: Float,
    modifier: Modifier,
) {
    val model = LocalBarEffectsActivity.current
    val live = effects.outlineStyle == 6
    val target = if (live) rememberBarActivityProgress(model) else null
    val animatedProgress = animateFloatAsState(
        target ?: 0f,
        tween(if (effects.animateProgress && !effects.reducedMotion) 220 else 0),
        label = "LunarisBarOutlineProgress",
    )
    val call = live && model is PopupContentModel.SystemEvent && model.kind == SystemEventKind.Call
    val pulse = if (call && effects.callPulse && !effects.reducedMotion) {
        val transition = rememberInfiniteTransition(label = "LunarisBarCallOutline")
        transition.animateFloat(
            initialValue = 0.35f, targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
            label = "LunarisBarCallOutlineAlpha",
        )
    } else null
    Box(modifier.drawWithCache {
        val path = Path().apply {
            when (val outline = shape.createOutline(size, layoutDirection, this@drawWithCache)) {
                is Outline.Generic -> addPath(outline.path)
                is Outline.Rounded -> addRoundRect(outline.roundRect)
                is Outline.Rectangle -> addRect(outline.rect)
            }
        }
        val px = (width.dp.toPx() * 2f).coerceAtMost(size.minDimension)
        val (start, end) = gradientEnds(size.width, size.height, effects.outlineAngle)
        val brush = when (effects.outlineStyle) {
            3 -> Brush.linearGradient(listOf(effects.outlineStart, effects.outlineEnd), start, end)
            4 -> Brush.linearGradient(
                listOf(effects.outlineStart, Color(0xFFE0E0E0), Color(0xFF535359),
                    Color(0xFFB5B5BC), effects.outlineEnd), start, end)
            5 -> Brush.linearGradient(
                listOf(effects.outlineStart, Color.White.copy(alpha = 0.15f),
                    effects.outlineEnd.copy(alpha = 0.65f)), start, end)
            else -> Brush.linearGradient(listOf(effects.outlineStart, effects.outlineStart), start, end)
        }
        val measure = PathMeasure(path.asAndroidPath(), true)
        val segment = android.graphics.Path()
        val glowWidth = effects.glowRadius.dp.toPx().coerceAtMost(size.minDimension / 2f)
        onDrawBehind {
            if (effects.innerGlow && glowWidth > 0f) {
                for (step in 4 downTo 1) {
                    drawPath(path, effects.glowColor,
                        alpha = effects.glowStrength * 0.12f,
                        style = Stroke(glowWidth * step / 2f))
                }
            }
            if (px > 0f && effects.outlineStyle in 2..6) {
                val stroke = Stroke(px)
                if (!live) drawPath(path, brush, alpha = effects.outlineOpacity, style = stroke)
                else {
                    drawPath(path, effects.trackColor, alpha = effects.outlineOpacity, style = stroke)
                    if (call) drawPath(path, effects.progressColor,
                        alpha = effects.outlineOpacity * (pulse?.value ?: 1f), style = stroke)
                    else if (target != null && measure.length > 0f) {
                        val distance = measure.length * animatedProgress.value.coerceIn(0f, 1f)
                        segment.reset()
                        val from = if (effects.reverseProgress) measure.length - distance else 0f
                        val to = if (effects.reverseProgress) measure.length else distance
                        if (measure.getSegment(from, to, segment, true)) {
                            drawPath(segment.asComposePath(), effects.progressColor,
                                alpha = effects.outlineOpacity, style = stroke)
                        }
                    }
                }
            }
        }
    }) {}
}
