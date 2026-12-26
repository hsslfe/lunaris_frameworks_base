/*
 * Copyright (C) 2026 Lunaris AOSP
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.statusbar.featurepods.popups.ui.compose

import android.graphics.PathMeasure
import android.os.BatteryManager
import android.os.SystemClock
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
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
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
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

// Keep persisted style IDs stable across upgrades.
internal fun resolveBarBackgroundStyle(value: Int): Int = when (value) {
    0, 1, 3, 4, 6 -> value
    2, 5 -> 1
    else -> 0
}

private fun resolveBarOutlineStyle(value: Int): Int = when (value) {
    0, 1, 2, 3, 4, 6 -> value
    5 -> 3
    else -> 0
}

internal data class BarEffects(
    val backgroundStyle: Int,
    val backgroundStart: Color,
    val backgroundEnd: Color,
    val backgroundAngle: Int,
    val backgroundMiddle: Color?,
    val backgroundGradientType: Int,
    val gradientStrength: Float,
    val outlineStyle: Int,
    val outlineStart: Color,
    val outlineEnd: Color,
    val outlineWidth: Float,
    val outlineOpacity: Float,
    val outlineAngle: Int,
    val outlineMiddle: Color?,
    val outlineGradientType: Int,
    val outlineAnimated: Boolean,
    val outlineSpeed: Int,
    val glowFollowsOutline: Boolean,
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
    val outerGlowTarget: Int = 3,
    val innerGlowColor: Color = glowColor,
    val innerGlowStrength: Float = glowStrength,
    val innerGlowRadius: Int = glowRadius,
    val innerGlowFollowsOutline: Boolean = glowFollowsOutline,
)

@Composable
internal fun syncedMusicPalette(mini: Boolean): MusicPalette? {
    if (!mini || LocalBarEffectsActivity.current is PopupContentModel.Media) return null
    return LocalMusicPalette.current?.takeIf { it.colors != null }
}

@Composable
internal fun rememberBarEffects(
    settings: LunarisBarSettings,
    mini: Boolean,
    colors: LunarisBarColors,
): BarEffects {
    val artwork = LocalBarEffectsArtwork.current
    val activity = LocalBarEffectsActivity.current
    val expandedMusic = !mini && activity is PopupContentModel.Media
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
    // Substitute only the music pill's color inputs. Backgrounds stay local.
    val music = syncedMusicPalette(mini)
    val effectArtwork = music?.colors ?: artwork
    val effectPrimary = effectArtwork?.first ?: primary
    val effectAccent = music?.theme?.accent ?: colors.accent
    val owner = LocalActivityOwner.current
    val useActivity = flag("outline_activity_colors") || flag("glow_activity_colors") ||
        flag("outer_glow_activity_colors") || flag("inner_glow_activity_colors")
    val media = (activity as? PopupContentModel.Media)?.model
    val event = activity as? PopupContentModel.SystemEvent
    val icon = media?.artworkIcon ?: owner?.icons?.firstOrNull()?.icon
    val shades = if (useActivity && owner != null && (media != null ||
        event?.kind == SystemEventKind.Notification ||
        (event?.kind == SystemEventKind.Ongoing && event.live == null))) {
        rememberLunarisBarGlowShades(
            enabled = true,
            icon = (icon as? com.android.systemui.common.shared.model.Icon.Loaded)?.drawable,
            iconKey = if (media != null) owner.statusGlowKey()
                else owner.sourcePackageName?.let { it to owner.sourceUserId } ?: owner.chipId,
            fallback = colors.accent,
        )
    } else null
    val targetColor = if (useActivity && owner != null && owner.popupContent == activity)
        activityGlowColor(owner, shades?.light, colors.accent) else effectPrimary
    val activityColor by androidx.compose.animation.animateColorAsState(
        targetColor, tween(if (settings.isReducedMotion || !useActivity) 0 else 180),
        label = "LunarisActivityColor",
    )
    val activityOutline = flag("outline_activity_colors")
    val automaticOutline = flag("outline_auto") || activityOutline
    val outlinePrimary = if (activityOutline) activityColor else effectPrimary
    val outlineSecondary = if (activityOutline) activityColor else effectArtwork?.second ?: secondary
    // New per-layer keys fall back to the old shared profile, never to each other.
    fun glowFlag(layer: String, name: String) = flag("${layer}_glow_$name", flag("glow_$name"))
    fun glowNumber(layer: String, name: String, fallback: Int, max: Int) =
        number("${layer}_glow_$name", number("glow_$name", fallback, max), max)
    fun layerGlowColor(layer: String): Color = when {
        glowFlag(layer, "activity_colors") -> activityColor
        glowFlag(layer, "auto") -> effectPrimary
        else -> tint("${layer}_glow_color", tint("glow_color", effectAccent))
    }
    val inheritedOutline = if (settings.outlineColor != 0) Color(settings.outlineColor)
        else music?.theme?.outline ?: colors.outline
    return BarEffects(
        backgroundStyle = resolveBarBackgroundStyle(number("background_style", 0, 6)),
        backgroundStart = tint("background_start", Color(0xFF375C73)),
        backgroundEnd = tint("background_end", Color(0xFF43335F)),
        backgroundAngle = number("background_angle", 135, 360),
        backgroundMiddle = if (flag("background_three_colors")) tint("background_middle", Color(0xFF705080)) else null,
        backgroundGradientType = number("background_gradient_type", 0, 2),
        gradientStrength = number("gradient_strength", 65, 100) / 100f,
        outlineStyle = resolveBarOutlineStyle(number("outline_style", 0, 6)),
        outlineStart = if (automaticOutline) outlinePrimary else tint("outline_start", inheritedOutline),
        outlineEnd = if (automaticOutline) outlineSecondary else tint("outline_end", Color(0xFF8A83C7)),
        outlineWidth = number("outline_width", (settings.outlineWidth * 10).toInt(), 30) / 10f,
        outlineOpacity = number("outline_opacity", 100, 100) / 100f,
        outlineAngle = number("outline_angle", 135, 360),
        outlineMiddle = if (flag("outline_three_colors") && !automaticOutline) tint("outline_middle", Color(0xFFC4A5F5)) else null,
        outlineGradientType = number("outline_gradient_type", 0, 2),
        outlineAnimated = flag("outline_animated"),
        outlineSpeed = number("outline_speed", 5, 10).coerceAtLeast(1),
        glowFollowsOutline = glowFlag("outer", "follows_outline") && !glowFlag("outer", "activity_colors"),
        innerGlowFollowsOutline = glowFlag("inner", "follows_outline") && !glowFlag("inner", "activity_colors"),
        innerGlow = flag("inner_glow") && !(expandedMusic && flag("inner_glow_disable_music")),
        outerGlow = flag("outer_glow") && !(expandedMusic && flag("outer_glow_disable_music")),
        outerGlowTarget = if (mini) number("outer_glow_target", 3, 3) else 3,
        glowColor = layerGlowColor("outer"),
        glowStrength = glowNumber("outer", "strength", 45, 100) / 100f,
        glowRadius = glowNumber("outer", "radius", 8, 24),
        innerGlowColor = layerGlowColor("inner"),
        innerGlowStrength = glowNumber("inner", "strength", 45, 100) / 100f,
        innerGlowRadius = glowNumber("inner", "radius", 8, 24),
        progressColor = if (automaticOutline) outlinePrimary else tint("progress_color", effectAccent),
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

private fun effectGradient(
    colors: List<Color>,
    width: Float,
    height: Float,
    angle: Int,
    type: Int,
): Brush {
    val (start, end) = gradientEnds(width, height, angle)
    val center = Offset(width / 2f, height / 2f)
    return when (type) {
        1 -> {
            val radians = Math.toRadians(angle.toDouble())
            Brush.radialGradient(colors,
                center = center + Offset(cos(radians).toFloat() * width * 0.20f,
                    sin(radians).toFloat() * height * 0.20f),
                radius = maxOf(width, height).coerceAtLeast(1f) * 0.65f)
        }
        2 -> {
            val shader = android.graphics.SweepGradient(
                center.x, center.y, (colors + colors.first()).map { it.toArgb() }.toIntArray(), null,
            )
            shader.setLocalMatrix(android.graphics.Matrix().apply {
                setRotate(angle.toFloat(), center.x, center.y)
            })
            ShaderBrush(shader)
        }
        else -> Brush.linearGradient(colors, start, end)
    }
}

internal fun outlineBrush(effects: BarEffects, width: Float, height: Float, angle: Int): Brush {
    // A uniform outline doesn't need a gradient shader, even when used by a glow.
    if (effects.outlineStyle !in 3..4) {
        return androidx.compose.ui.graphics.SolidColor(
            if (effects.outlineStyle == 6) effects.progressColor else effects.outlineStart
        )
    }
    val colors = when (effects.outlineStyle) {
        3 -> listOfNotNull(effects.outlineStart, effects.outlineMiddle, effects.outlineEnd)
        else -> listOf(effects.outlineStart, Color(0xFFE0E0E0), Color(0xFF535359),
            Color(0xFFB5B5BC), effects.outlineEnd)
    }
    val type = if (effects.outlineStyle == 3) effects.outlineGradientType else 0
    return effectGradient(colors, width, height, angle, type)
}

/** Draw a soft contour rather than a platform elevation shadow (which is often black). */
internal fun DrawScope.drawContourGlow(
    path: Path, effects: BarEffects, radius: Float, brush: Brush, inner: Boolean,
) {
    val strength = if (inner) effects.innerGlowStrength else effects.glowStrength
    if (radius <= 0f || strength <= 0f) return
    for (step in 12 downTo 1) {
        val fraction = step / 12f
        val alpha = strength * (if (inner) 0.17f else 0.13f) *
            (1f - fraction * 0.70f)
        drawPath(path, brush, alpha = alpha, style = Stroke(radius * 2f * fraction))
    }
}

/** Draw the same contour around the current compact morph, outside its body clip. */
internal fun DrawScope.drawBarMorphOuterGlow(
    path: Path,
    effects: BarEffects,
    width: Float,
    height: Float,
    rotation: State<Float>?,
    opacity: Float,
) {
    if (!effects.outerGlow || effects.glowStrength <= 0f || opacity <= 0f) return
    val brush = if (effects.glowFollowsOutline && effects.outlineStyle in 2..6)
        outlineBrush(effects, width, height,
            (effects.outlineAngle + (rotation?.value?.toInt() ?: 0)) % 360)
    else androidx.compose.ui.graphics.SolidColor(effects.glowColor)
    drawContourGlow(path, effects.copy(glowStrength = effects.glowStrength * opacity),
        effects.glowRadius.dp.toPx(), brush, false)
}

internal fun Modifier.barOuterGlow(
    effects: BarEffects, shape: Shape, rotation: State<Float>?,
): Modifier =
    if (!effects.outerGlow || effects.glowStrength <= 0f) this
    else drawWithCache {
        val path = Path().apply {
            when (val outline = shape.createOutline(size, layoutDirection, this@drawWithCache)) {
                is Outline.Generic -> addPath(outline.path)
                is Outline.Rounded -> addRoundRect(outline.roundRect)
                is Outline.Rectangle -> addRect(outline.rect)
            }
        }
        val radius = effects.glowRadius.dp.toPx()
        val follows = effects.glowFollowsOutline && effects.outlineStyle in 2..6
        val brush = if (follows)
            outlineBrush(effects, size.width, size.height, effects.outlineAngle)
        else androidx.compose.ui.graphics.SolidColor(effects.glowColor)
        onDrawBehind {
            val current = if (follows && rotation != null)
                outlineBrush(effects, size.width, size.height,
                    (effects.outlineAngle + rotation.value.toInt()) % 360)
            else brush
            clipPath(path, clipOp = androidx.compose.ui.graphics.ClipOp.Difference) {
                drawContourGlow(path, effects, radius, current, false)
            }
        }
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
        val base = when (effects.backgroundStyle) {
            1 -> androidx.compose.ui.graphics.SolidColor(surface.copy(alpha = 1f))
            4 -> effectGradient(
                listOf(lerp(surface.copy(alpha = 1f), effects.backgroundStart, strength),
                    effects.backgroundMiddle?.let { lerp(surface.copy(alpha = 1f), it, strength) }
                        ?: surface.copy(alpha = 1f),
                    lerp(surface.copy(alpha = 1f), effects.backgroundEnd, strength)),
                size.width, size.height, effects.backgroundAngle, effects.backgroundGradientType,
            )
            6 -> Brush.linearGradient(
                0f to Color(0xFF26262A), 0.25f to Color(0xFF141417),
                0.50f to Color(0xFF09090B), 0.80f to Color(0xFF19191D),
                1f to Color(0xFF303035), start = start, end = end,
            )
            else -> Brush.verticalGradient(listOf(Color(0xFF171719), Color(0xFF08080A), Color(0xFF111113)))
        }
        // Artwork colors remain independent of the removed reflection layer.
        val artworkBrushes = if (effects.backgroundStyle == 3) {
            val top = effects.backgroundStart
            val bottom = effects.backgroundEnd
            val radians = Math.toRadians(effects.backgroundAngle.toDouble())
            val delta = Offset(cos(radians).toFloat() * size.width * 0.36f,
                sin(radians).toFloat() * size.height * 0.82f)
            val center = Offset(size.width / 2f, size.height / 2f)
            listOf(
                Brush.radialGradient(
                    0f to top.copy(alpha = strength * 0.65f),
                    0.45f to top.copy(alpha = strength * 0.20f),
                    1f to top.copy(alpha = 0f),
                    center = center - delta, radius = radius,
                ),
                Brush.radialGradient(
                    0f to bottom.copy(alpha = strength * 0.55f),
                    0.45f to bottom.copy(alpha = strength * 0.15f),
                    1f to bottom.copy(alpha = 0f),
                    center = center + delta, radius = radius,
                ),
            )
        } else emptyList()
        onDrawBehind {
            drawRect(base)
            for (brush in artworkBrushes) drawRect(brush)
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
internal fun rememberBarOutlineRotation(effects: BarEffects, width: Float): State<Float>? {
    val rotation = if (effects.outlineAnimated && !effects.reducedMotion && width > 0f &&
        effects.outlineStyle in 3..4) {
        val transition = rememberInfiniteTransition(label = "LunarisBarGradientOutline")
        transition.animateFloat(0f, 360f,
            infiniteRepeatable(tween(effects.outlineSpeed * 1000, easing = LinearEasing)),
            label = "LunarisBarGradientRotation")
    } else null
    return rotation
}

@Composable
internal fun BarEffectOutline(
    effects: BarEffects,
    shape: Shape,
    width: Float,
    modifier: Modifier,
    rotation: State<Float>?,
) {
    val model = LocalBarEffectsActivity.current
    val visibleStroke = width > 0f && effects.outlineStyle in 2..6 && effects.outlineOpacity > 0f
    if (!visibleStroke && !effects.innerGlow) return
    val live = visibleStroke && effects.outlineStyle == 6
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
        val brush = outlineBrush(effects, size.width, size.height, effects.outlineAngle)
        val follows = effects.innerGlowFollowsOutline && effects.outlineStyle in 2..6
        val glowBrush = if (follows) brush
            else androidx.compose.ui.graphics.SolidColor(effects.innerGlowColor)
        val measure = if (target != null) PathMeasure(path.asAndroidPath(), true) else null
        val segment = if (measure != null) android.graphics.Path() else null
        val stroke = Stroke(px)
        val glowWidth = effects.innerGlowRadius.dp.toPx().coerceAtMost(size.minDimension / 2f)
        onDrawBehind {
            val currentBrush = if (rotation != null) outlineBrush(
                effects,
                size.width, size.height, (effects.outlineAngle + rotation.value.toInt()) % 360,
            ) else brush
            if (effects.innerGlow) {
                drawContourGlow(path, effects, glowWidth,
                    if (follows) currentBrush else glowBrush, true)
            }
            if (visibleStroke && px > 0f) {
                if (!live) drawPath(path, currentBrush, alpha = effects.outlineOpacity, style = stroke)
                else {
                    drawPath(path, effects.trackColor, alpha = effects.outlineOpacity, style = stroke)
                    if (call) drawPath(path, effects.progressColor,
                        alpha = effects.outlineOpacity * (pulse?.value ?: 1f), style = stroke)
                    else if (measure != null && segment != null && measure.length > 0f) {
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
