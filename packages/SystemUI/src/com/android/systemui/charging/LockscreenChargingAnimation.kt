/*
 * Copyright (C) 2026 Lunaris AOSP
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.charging

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.view.View
import android.widget.FrameLayout
import com.android.settingslib.charging.BlissChargingAnimationView
import com.android.settingslib.charging.ChargingSketchView
import com.android.settingslib.charging.RrChargingStyles
import com.android.settingslib.charging.RrChargingView
import java.util.concurrent.Executor

/** Non-interactive child of the existing keyguard overlay. Never wakes the display. */
internal class LockscreenChargingAnimation(context: Context, private val loader: Executor) :
    FrameLayout(context) {
    private var style = ""
    private var level = 0
    private var content: View? = null
    private val replay = Runnable { play() }
    private val finished = Runnable {
        if (content != null && isAttachedToWindow) postDelayed(replay, 700L)
    }

    init {
        visibility = GONE
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    fun show(key: String, dim: Int, percent: Int, battery: Intent?) {
        level = percent
        setBackgroundColor(Color.argb(dim * 255 / 100, 0, 0, 0))
        if (key != style || content == null) {
            stop()
            style = key
            val child = when (key) {
                RrChargingStyles.MOTO -> sketch(ChargingSketchView.MOTO)
                RrChargingStyles.NOTHING -> sketch(ChargingSketchView.NOTHING)
                RrChargingStyles.ONEPLUS -> sketch(ChargingSketchView.ONEPLUS)
                else -> if (RrChargingStyles.blissStyle(key) != 0) {
                    BlissChargingAnimationView(context)
                } else {
                    RrChargingStyles.drawn(context, key)?.apply { useExternalDim = true }
                        ?: sketch(ChargingSketchView.PIXEL)
                }
            }
            content = child
            addView(child, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            visibility = VISIBLE
            if (child !is ChargingSketchView) post(replay)
        }
        when (val child = content) {
            is RrChargingView -> {
                child.level = level
                if (battery != null) RrChargingStyles.describe(child, battery)
            }
            is ChargingSketchView -> child.setBatteryLevel(level)
        }
    }

    private fun sketch(kind: Int) = ChargingSketchView(context, kind, level, loader).apply {
        setUseExternalDim(true)
    }

    private fun play() {
        when (val child = content) {
            is RrChargingView -> child.play(finished)
            is BlissChargingAnimationView -> {
                child.alpha = 1f
                child.configure(RrChargingStyles.blissStyle(style), level, finished)
                child.startAnimation()
            }
        }
    }

    fun stop() {
        if (content == null) return
        // Detaching an RR view invokes its completion callback synchronously.
        content = null
        removeCallbacks(replay)
        removeAllViews()
        visibility = GONE
    }
}
