/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.volume

import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import androidx.dynamicanimation.animation.FloatValueHolder
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.android.systemui.statusbar.CommandQueue
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest

/** One direction for the entire overlay, independent of slider, ringer and haptic state. */
internal object VolumeKeyMotion : CommandQueue.Callbacks {
    private const val TRAVEL_DP = 8f
    private const val TAP_MS = 140L
    private const val RELEASE_GRACE_MS = 70L
    private const val LOST_UP_MS = 1500L

    private data class Stroke(val direction: Int, val downTime: Long, val endTime: Long)

    // A short tap can finish before the dialog attaches. Retain only its unexpired motion.
    private val stroke = MutableStateFlow<Stroke?>(null)

    override fun handleSystemKey(event: KeyEvent) {
        val direction = when (event.keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> -1
            KeyEvent.KEYCODE_VOLUME_DOWN -> 1
            else -> return
        }
        val current = stroke.value
        when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                if (event.repeatCount > 0 && current != null &&
                    current.downTime > event.downTime) return
                stroke.value = Stroke(direction, event.downTime, event.eventTime + LOST_UP_MS)
            }
            KeyEvent.ACTION_UP -> {
                if (current == null || current.direction != direction ||
                    current.downTime != event.downTime) return
                val end = maxOf(current.downTime + TAP_MS, event.eventTime + RELEASE_GRACE_MS)
                stroke.value = if (event.isCanceled) null else current.copy(endTime = end)
            }
        }
    }

    suspend fun follow(view: View, applyOffset: (Float) -> Unit) {
        if (!view.context.volumeMotionEnabled()) return
        val travel = TRAVEL_DP * view.resources.displayMetrics.density
        val animation = SpringAnimation(FloatValueHolder(0f)).apply {
            // Light spring with a little extra rebound and the same travel.
            spring = SpringForce(0f).setStiffness(150f).setDampingRatio(0.46f)
            setMinimumVisibleChange(0.1f)
            addUpdateListener { _, value, _ -> applyOffset(value) }
        }
        var target = 0f
        fun moveTo(offset: Float) {
            if (target == offset) return
            target = offset
            animation.animateToFinalPosition(offset)
        }
        try {
            stroke.collectLatest { key ->
                val remaining = (key?.endTime ?: 0L) - SystemClock.uptimeMillis()
                if (key != null && remaining > 0L) {
                    moveTo(key.direction * travel)
                    delay(remaining)
                }
                moveTo(0f)
            }
        } finally {
            animation.cancel()
            applyOffset(0f)
        }
    }
}
