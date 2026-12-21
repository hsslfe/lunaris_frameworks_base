/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.statusbar.pipeline.battery.ui.composable

import android.os.SystemClock
import android.view.View
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.Density
import com.android.systemui.statusbar.pipeline.battery.data.repository.NeonRingOptions
import com.android.systemui.statusbar.pipeline.battery.shared.ui.BatteryColors
import com.android.systemui.statusbar.pipeline.battery.shared.ui.BatteryGlyph

internal const val NEON_RING_SCALE = 1.35f

/**
 * RR neon ring: the level as a glowing arc, with a spark circling while charging. By level it's the
 * accent, red at 20% and under (pulsing under 10%) and amber in Battery Saver; it can also stay in
 * the accent or follow the status bar like the stock icon.
 */
@Composable
internal fun NeonRingBattery(
    prefs: NeonRingOptions,
    attr: BatteryGlyph?,
    levelProvider: () -> Int?,
    showLevelProvider: () -> Boolean,
    colorsProvider: () -> BatteryColors,
    modifier: Modifier = Modifier,
    contentDescription: String = "",
) {
    val context = LocalContext.current
    val accentDark = Color(context.getColor(android.R.color.system_accent1_300))
    val accentLight = Color(context.getColor(android.R.color.system_accent1_600))
    val low = Color(0xFFFF3030)
    val saver = Color(0xFFFFB02E)
    val textMeasurer = rememberTextMeasurer()
    val charging = attr is BatteryGlyph.Bolt || attr is BatteryGlyph.Defend
    val spin = if (prefs.alwaysShowSpark || (charging && prefs.chargingSpark)) ringClock(33L) else null
    val pulse = if (!charging && (levelProvider() ?: 100) in 1..9) ringClock(1000L) else null
    Spacer(modifier.semantics { this.contentDescription = contentDescription }.drawWithCache {
        val level = levelProvider()
        val colors = colorsProvider()
        // Dark icons mean a light status bar: a deeper accent and a darker track.
        val lightBar = colors is BatteryColors.LightTheme
        val accent = if (lightBar) accentLight else accentDark
        // Thin enough that the glow leaves room for the level inside.
        val stroke = size.height / 9f
        val radius = size.height / 2f - stroke * 1.1f
        val center = Offset(size.width / 2, size.height / 2)
        val color = when (prefs.colorMode) {
            3 -> Color(prefs.customRingColor)
            2 -> colors.attribution
            1 -> accent
            else -> when {
                attr is BatteryGlyph.Plus -> saver
                level != null && level <= 20 -> low
                else -> accent
            }
        }
        val track = if (lightBar) colors.attribution.copy(alpha = 0.28f) else colors.backgroundOnly
        val topLeft = Offset(center.x - radius, center.y - radius)
        val arc = Size(radius * 2, radius * 2)
        val trackStyle = Stroke(stroke)
        val glowStyle = Stroke(stroke * 2f, cap = StrokeCap.Round)
        val arcStyle = Stroke(stroke, cap = StrokeCap.Round)
        val label = if (showLevelProvider() && level != null) {
            measureRingLevel(textMeasurer, level, colors.attribution, size.height - stroke * 4.4f)
        } else null
        val sparkColor = when {
            prefs.sparkColor != 0 -> Color(prefs.sparkColor)
            lightBar -> colors.attribution
            else -> Color.White
        }
        onDrawBehind {
            drawCircle(track, radius, center, style = trackStyle)
            if (level != null && level > 0) {
                val alpha = if (pulse != null && pulse.tick() % 2L != 0L) 0.4f else 1f
                drawArc(color.copy(alpha = (if (lightBar) 0.2f else 0.35f) * alpha), 270f,
                    3.6f * level, false, topLeft, arc, style = glowStyle)
                drawArc(color.copy(alpha = alpha), 270f, 3.6f * level, false, topLeft, arc,
                    style = arcStyle)
            }
            if (label != null) {
                drawText(label, topLeft = Offset(center.x - label.size.width / 2f,
                    center.y - label.size.height / 2f))
            }
            if (spin != null) {
                val a = Math.toRadians((spin.tick() % 48L) * 7.5 - 90.0)
                drawCircle(sparkColor, stroke * 0.75f,
                    Offset(center.x + radius * kotlin.math.cos(a).toFloat(),
                        center.y + radius * kotlin.math.sin(a).toFloat()))
            }
        }
    })
}

// Arm one tick per draw. When a hidden host stops drawing, no repeating job remains.
// Anchor to uptime so time spent waiting for vsync doesn't slow the 48-step rotation.
private class RingClock(private val view: View, private val interval: Long) : Runnable {
    private val start = SystemClock.uptimeMillis()
    private val frame = mutableLongStateOf(0L)
    private var pending = false

    fun tick(): Long {
        if (!pending) {
            val elapsed = SystemClock.uptimeMillis() - start
            pending = view.postDelayed(this, interval - elapsed % interval)
        }
        return frame.longValue
    }

    override fun run() {
        pending = false
        frame.longValue = (SystemClock.uptimeMillis() - start) / interval
    }

    fun dispose() {
        view.removeCallbacks(this)
        pending = false
    }
}

@Composable
private fun ringClock(interval: Long): RingClock {
    val view = LocalView.current
    val clock = remember(view, interval) { RingClock(view, interval) }
    DisposableEffect(clock) { onDispose { clock.dispose() } }
    return clock
}

/** The level centered in a ring whose inside is [inner] px across, shrunk to fit "100". */
private fun Density.measureRingLevel(
    measurer: TextMeasurer,
    level: Int,
    color: Color,
    inner: Float,
): TextLayoutResult {
    val text = level.toString()
    fun measure(px: Float) =
        measurer.measure(
            text = text,
            style =
                TextStyle(
                    color = color,
                    fontSize = px.toSp(),
                    fontWeight = FontWeight.Bold,
                    platformStyle = PlatformTextStyle(includeFontPadding = false),
                    lineHeightStyle =
                        LineHeightStyle(
                            alignment = LineHeightStyle.Alignment.Center,
                            trim = LineHeightStyle.Trim.Both,
                        ),
                ),
        )
    val px = inner * 0.6f
    var layout = measure(px)
    val maxWidth = inner * 0.9f
    if (layout.size.width > maxWidth) {
        layout = measure(px * maxWidth / layout.size.width)
    }
    return layout
}
