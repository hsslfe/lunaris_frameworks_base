/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.settingslib.charging

import android.content.Context
import android.content.Intent
import com.android.settingslib.fuelgauge.BatteryStatus
import com.android.settingslib.R
import kotlin.math.roundToInt

object RrChargingStyles {
    const val ALWAYS_ON_LOCKSCREEN = "rr_charging_always_on_lockscreen"
    const val LOCKSCREEN_DIM = "rr_charging_lockscreen_dim"
    const val DEFAULT_DIM = 50
    const val SETTING = "rr_charging_animation"
    private const val MIN_WATTS = 5
    const val PREVIEW = "rr_charging_animation_preview"

    const val NONE = "none"
    const val PIXEL = "pixel"
    const val ONEPLUS = "oneplus"
    const val NEON = "rr_neon"
    const val DEFIB = "rr_defib"
    const val PULSE = "rr_pulse"
    const val BLISS_FLASH = "bliss_flash"
    const val BLISS_GLOW = "bliss_glow"
    const val BLISS_BATTERY = "bliss_battery"
    const val MOTO = "moto"
    const val NOTHING = "nothing"
    const val ONEUI = "oneui"
    const val HYPEROS = "hyperos"
    const val ORIGINOS = "originos"
    const val SUPERCHARGE = "supercharge"
    const val LIGHTNING = "rr_lightning"

    val OVERLAYS =
        mapOf(
            MOTO to "com.android.systemui.charging_animation.moto",
            NOTHING to "com.android.systemui.charging_animation.nothing",
        )

    @JvmStatic
    fun drawn(context: Context, style: String): RrChargingView? =
        when (style) {
            NEON -> NeonRevivalView(context)
            DEFIB -> DefibrillatorView(context)
            PULSE -> PulseRingView(context)
            ONEUI -> OneUiCapsuleView(context)
            HYPEROS -> HyperBubblesView(context)
            ORIGINOS -> OriginOrbView(context)
            SUPERCHARGE -> SuperChargeView(context)
            LIGHTNING -> LightningView(context)
            else -> null
        }

    fun blissStyle(style: String) =
        when (style) {
            BLISS_FLASH -> BlissChargingAnimationView.STYLE_FLASH
            BLISS_GLOW -> BlissChargingAnimationView.STYLE_GLOW_PULSE
            BLISS_BATTERY -> BlissChargingAnimationView.STYLE_BATTERY_FILL
            else -> 0
        }

    fun describe(view: RrChargingView, battery: Intent) {
        val status = BatteryStatus(battery)
        view.speed = when (status.getChargingSpeed(view.context)) {
            BatteryStatus.CHARGING_OEM -> RrChargingView.SPEED_SUPER
            BatteryStatus.CHARGING_FAST -> RrChargingView.SPEED_FAST
            else -> RrChargingView.SPEED_NORMAL
        }
        val watts = (status.maxChargingWattage / 1_000_000f).roundToInt()
        val state = view.context.getString(when (view.speed) {
            RrChargingView.SPEED_SUPER -> R.string.rr_charging_anim_super
            RrChargingView.SPEED_FAST -> R.string.rr_charging_anim_fast
            else -> R.string.rr_charging_anim_normal
        })
        view.label = if (watts >= MIN_WATTS) {
            view.context.getString(R.string.rr_charging_anim_watts, state, watts)
        } else state
    }
}
