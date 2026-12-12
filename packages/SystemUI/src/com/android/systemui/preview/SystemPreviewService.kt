// SPDX-License-Identifier: Apache-2.0
package com.android.systemui.preview

import android.app.Notification
import android.content.Context
import android.graphics.Canvas
import android.graphics.Point
import android.graphics.drawable.GradientDrawable
import android.hardware.fingerprint.FingerprintManager
import android.os.Bundle
import android.provider.Settings
import android.view.*
import android.widget.*
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import com.android.systemui.biometrics.AuthRippleView
import com.android.systemui.globalactions.showPowerMenu
import com.android.systemui.haptics.slider.compose.ui.SliderHapticsViewModel
import com.android.systemui.media.controls.shared.MediaSeekBarStyle
import com.android.systemui.media.controls.ui.composable.StyledMediaSeekBar
import com.android.systemui.pulse.PulseRenderer
import com.android.systemui.pulse.PulseSettingsRepository
import com.android.systemui.res.R
import com.android.systemui.statusbar.notification.liquidisland.*
import com.android.systemui.statusbar.notification.stack.MistDropHeadsUpAnimator
import javax.inject.Inject
import kotlin.math.sin

class SystemPreviewService @Inject constructor(
    private val haptics: SliderHapticsViewModel.Factory
) : RendererService() {
    override fun render(root: FrameLayout, args: Bundle) {
        val style = args.getInt("style")
        val message = args.getString("message").orEmpty()
        when (args.getString("key")) {
            "lockscreen_unlock_animation" -> unlock(root, style)
            "pulse_renderer" -> root.addView(Spectrum(root.context))
            "lunaris_heads_up_drop_style" -> drop(root, message)
            "heads_up_liquid_island_style" -> island(root, style, message)
            "power_menu_compose_style" -> showPowerMenu(root, args)
            "volume_dialog_type" -> showVolume(root, args, haptics)
            "media_waveform_seekbar" -> root.compose {
                var position by remember { mutableLongStateOf(72000L) }
                LaunchedEffect(Unit) {
                    while (true) {
                        kotlinx.coroutines.delay(250)
                        position = (position + 250L) % 180000L
                    }
                }
                StyledMediaSeekBar(MediaSeekBarStyle.fromValue(style), null, position, 180000L,
                    true, false, Modifier.fillMaxWidth().padding(horizontal = 38.dp),
                    contentColor = root.context.getColor(android.R.color.system_accent1_200))
            }
        }
    }

    private fun unlock(root: FrameLayout, style: Int) {
        val context = root.context
        val sensor = context.getSystemService(FingerprintManager::class.java)
            ?.sensorPropertiesInternal?.firstOrNull { it.isAnyUdfpsType || it.isAnySidefpsType }
        val d = context.resources.displayMetrics.density
        root.setBackgroundColor(context.getColor(android.R.color.system_neutral1_900))
        root.addView(TextClock(context).apply {
            gravity = Gravity.CENTER
            textSize = 54f
            setTextColor(android.graphics.Color.WHITE)
        }, FrameLayout.LayoutParams(-1, -2).apply { topMargin = (125 * d).toInt() })
        val ripple = AuthRippleView(context, null)
        root.addView(ripple)
        ripple.visibility = View.VISIBLE
        root.post {
            if (!root.isAttachedToWindow) return@post
            val side = sensor?.isAnySidefpsType == true
            val loc = sensor?.location
            val metrics = context.resources.displayMetrics
            val x = when {
                side -> if ((loc?.sensorLocationX ?: 0) in 1 until metrics.widthPixels / 2)
                    0 else root.width - 1
                else -> root.width / 2
            }
            val y = loc?.sensorLocationY?.takeIf { y -> y in 1 until metrics.heightPixels }
                ?.let { y -> root.height * y / metrics.heightPixels }
                ?: (root.height * if (side) .42f else .81f).toInt()
            val radius = loc?.sensorRadius?.takeIf { r -> r > 0 }?.toFloat() ?: 26 * d
            val accent = context.getColor(android.R.color.system_accent1_200)
            root.addView(View(context).apply {
                background = GradientDrawable().apply {
                    cornerRadius = radius
                    setStroke((3 * d).toInt(), accent)
                }
            }, 1, FrameLayout.LayoutParams(if (side) (10 * d).toInt() else (2 * radius).toInt(),
                (2 * radius).toInt()).apply {
                leftMargin = x - width / 2
                topMargin = y - height / 2
            })
            ripple.setFingerprintSensorLocation(Point(x, y), radius)
            ripple.setLockScreenColor(accent)
            when (style) {
                1, 2 -> ripple.startWaterUnlockedRipple(null, style, fullscreen =
                    Settings.System.getInt(context.contentResolver, "lockscreen_water_ripple_fullscreen", 0) == 1)
                3, 4 -> ripple.startGlowUnlockedRipple(null, rainbow = style == 4)
                else -> ripple.startUnlockedRipple(null)
            }
        }
    }

    private fun drop(root: FrameLayout, text: String) {
        val context = root.context
        val d = context.resources.displayMetrics.density
        val row = Notification.Builder(context, "preview")
            .setSmallIcon(android.R.drawable.ic_dialog_email).setContentTitle("Lunaris")
            .setContentText(text).createContentView().apply(context, root)
        row.background = GradientDrawable().apply {
            cornerRadius = 24 * d
            setColor(context.getColor(android.R.color.system_neutral1_800))
        }
        root.addView(row, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER).apply {
            marginStart = (28 * d).toInt()
            marginEnd = marginStart
        })
        row.post { if (row.isAttachedToWindow) MistDropHeadsUpAnimator.preview(root, row) }
    }

    private fun island(root: FrameLayout, style: Int, text: String) {
        val c = root.context
        val res = c.resources
        val island = LayoutInflater.from(c).inflate(R.layout.liquid_island, root, false) as LiquidIslandView
        val offset = Settings.System.getInt(c.contentResolver, LiquidIslandConfig.VERTICAL_OFFSET, 0)
        root.addView(island, FrameLayout.LayoutParams(-1, -1))
        root.post {
            if (!root.isAttachedToWindow) return@post
            val d = res.displayMetrics.density
            val margin = res.getDimension(R.dimen.liquid_island_side_margin)
            val available = root.width - 2 * margin
            island.setGeometry(LiquidIslandGeometry(root.width, root.width / 2f, 18*d, 6*d, true,
                (38 + offset.coerceIn(0, 96))*d, res.getDimension(R.dimen.liquid_island_pill_height),
                res.getDimension(R.dimen.liquid_island_pill_min_width),
                minOf(available, res.getDimension(R.dimen.liquid_island_pill_max_width)),
                available, root.height * .8f, res.getDimension(R.dimen.liquid_island_card_radius),
                margin, res.getDimension(R.dimen.liquid_island_window_padding)))
            island.setStyle(LiquidIslandStyle.fromSetting(style))
            island.bind(LiquidIslandContent("preview", 0L, "Lunaris", "Lunaris", text, text, null,
                false, emptyList(), c.getDrawable(android.R.drawable.ic_dialog_email), null,
                c.getColor(android.R.color.system_accent1_200), false), false)
            island.playEnter()
        }
        root.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {}
            override fun onViewDetachedFromWindow(v: View) { island.reset() }
        })
    }
}

private class Spectrum(context: Context) : View(context) {
    private val settings = PulseSettingsRepository(context)
    private val renderer = PulseRenderer(context, settings, preview = true)
    private val bars = FloatArray(settings.getBarCount())
    override fun onDraw(canvas: Canvas) {
        val time = drawingTime % 60000 / 350f
        val gain = height * .42f * settings.getHeightMultiplier()
        for (i in bars.indices) {
            bars[i] = gain * (.85f + .45f * sin(i * .32f + time) + .35f * sin(i * .73f - time))
        }
        renderer.updateHeights(bars)
        renderer.onDraw(canvas, width, height)
        postInvalidateDelayed(32)
    }
    override fun onDetachedFromWindow() {
        renderer.cleanup()
        super.onDetachedFromWindow()
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
internal fun FrameLayout.compose(content: @Composable () -> Unit) {
    addView(ComposeView(context).apply {
        setContent {
            MaterialExpressiveTheme(
                colorScheme = if (isSystemInDarkTheme()) dynamicDarkColorScheme(context)
                    else dynamicLightColorScheme(context),
                motionScheme = MotionScheme.expressive()
            ) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { content() }
            }
        }
    })
}
