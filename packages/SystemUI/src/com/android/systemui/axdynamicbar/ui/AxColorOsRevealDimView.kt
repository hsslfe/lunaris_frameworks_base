/*
 * Copyright (C) 2026 Lunaris AOSP
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.axdynamicbar.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Color
import android.util.AttributeSet
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import com.android.systemui.util.WallpaperDepthUtils

/**
 * A dedicated, non-interactive background layer for ColorOS lockscreen reveals.
 * Never changes the normal keyguard scrims or the notification stack's alpha.
 */
class AxColorOsRevealDimView(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    private var revealed = false
    private var targetAlpha = 0f

    private val listener = AxDynamicBarColorOsController.DimListener { eligible, show, amount ->
        updateDim(eligible, show, amount)
    }

    init {
        setBackgroundColor(Color.BLACK)
        alpha = 0f
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        AxDynamicBarColorOsController.registerDimListener(listener)
    }

    override fun onDetachedFromWindow() {
        AxDynamicBarColorOsController.unregisterDimListener(listener)
        clearDim()
        super.onDetachedFromWindow()
    }

    private fun clearDim() {
        animate().cancel()
        revealed = false
        targetAlpha = 0f
        applyDim(0f)
    }

    private fun applyDim(amount: Float) {
        alpha = amount
        syncDepthSubject()
    }

    private fun syncDepthSubject() {
        WallpaperDepthUtils.get()?.setColorOsRevealDim(alpha)
    }

    private fun updateDim(eligible: Boolean, show: Boolean, amount: Float) {
        if (!isAttachedToWindow) return
        if (!eligible) {
            clearDim()
            return
        }
        val wasRevealed = revealed
        revealed = show
        val nextAlpha = if (show) amount.coerceIn(0f, 1f) else 0f
        if (nextAlpha == targetAlpha) return
        targetAlpha = nextAlpha
        animate().cancel()
        if ((wasRevealed && show) || !ValueAnimator.areAnimatorsEnabled()) {
            // Apply live intensity changes immediately, rather than restarting a fade.
            applyDim(nextAlpha)
        } else {
            animate()
                .alpha(nextAlpha)
                .setDuration(if (show) 280L else 240L)
                .setInterpolator(AccelerateDecelerateInterpolator())
                .setUpdateListener { syncDepthSubject() }
                .withEndAction { syncDepthSubject() }
                .start()
        }
    }
}
