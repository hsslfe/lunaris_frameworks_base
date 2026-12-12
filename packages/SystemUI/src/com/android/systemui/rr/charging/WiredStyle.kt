// SPDX-License-Identifier: Apache-2.0
package com.android.systemui.rr.charging

import android.content.Context
import android.view.View
import com.android.systemui.bliss.charging.BlissChargingAnimationView

/** Stable persisted IDs. Zero leaves the ROM's overlay and wireless policy alone. */
object WiredStyle {
    const val KEY = "lunaris_wired_charging_style"
    const val PIXEL = 11
    const val LAST = PIXEL

    fun create(context: Context, id: Int): View = when (id) {
        1 -> NeonRevivalView(context)
        2 -> DefibrillatorView(context)
        3 -> PulseRingView(context)
        4 -> OneUiCapsuleView(context)
        5 -> HyperBubblesView(context)
        6 -> OriginOrbView(context)
        7 -> SuperChargeView(context)
        8, 9, 10 -> BlissChargingAnimationView(context)
        else -> error("Unsupported charging view $id")
    }

    fun play(view: View, id: Int, level: Int, speed: Int, label: String, end: Runnable) {
        when (view) {
            is RrChargingView -> {
                view.level = level
                view.speed = speed
                view.label = label
                view.play(end)
            }
            is BlissChargingAnimationView -> {
                view.configure(id - 6, level, end)
                view.startAnimation()
            }
            else -> error("Unknown charging view")
        }
    }
}
