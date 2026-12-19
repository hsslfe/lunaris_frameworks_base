/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.volume

import android.animation.ValueAnimator
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.animation.LinearInterpolator
import com.android.systemui.statusbar.CommandQueue
import kotlinx.coroutines.awaitCancellation

/** CommandQueue and panel attachment callbacks both run on the main thread. */
internal object VolumeKeyMotion : CommandQueue.Callbacks {
    private const val ATTACH_WINDOW_MS = 500L
    private const val LOST_UP_MS = 2200L

    private data class Press(
        val direction: Int,
        val downTime: Long,
        var lastEvent: Long,
        var released: Boolean = false,
    )

    private val panels = mutableSetOf<Panel>()
    private var current: Press? = null

    override fun handleSystemKey(event: KeyEvent) {
        val direction = when (event.keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> -1
            KeyEvent.KEYCODE_VOLUME_DOWN -> 1
            else -> return
        }
        val key = current
        when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                if (event.repeatCount > 0) {
                    // Repeats extend the hold without restarting the lift.
                    if (key == null || key.released || key.direction != direction ||
                        key.downTime != event.downTime) return
                    key.lastEvent = event.eventTime
                    panels.forEach { it.extendHold() }
                    return
                }
                current = Press(direction, event.downTime, event.eventTime)
                panels.forEach { it.press(direction) }
            }
            KeyEvent.ACTION_UP -> {
                // A late release must not interrupt a newer press or a direction change.
                if (key == null || key.released || key.direction != direction ||
                    key.downTime != event.downTime) return
                key.released = true
                key.lastEvent = event.eventTime
                if (event.isCanceled) current = null
                panels.forEach { it.release(event.isCanceled) }
            }
        }
    }

    suspend fun follow(view: View, applyOffset: (Float) -> Unit) {
        if (!view.context.volumeMotionEnabled()) return
        val panel = Panel(view, applyOffset)
        panels.add(panel)
        try {
            // The hardware event can arrive before the first frame of the dialog.
            val key = current
            if (key != null && SystemClock.uptimeMillis() - key.lastEvent <= ATTACH_WINDOW_MS) {
                panel.press(key.direction)
                if (key.released) panel.release()
            }
            awaitCancellation()
        } finally {
            panels.remove(panel)
            panel.dispose()
        }
    }

    private class Panel(private val view: View, private val applyOffset: (Float) -> Unit) {
        private val density = view.resources.displayMetrics.density
        private val timeout = Runnable { release() }
        private val path = LightSpring()
        private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            interpolator = LinearInterpolator()
            addUpdateListener {
                applyOffset(density * path.sample(it.animatedFraction * it.duration))
            }
        }

        fun press(direction: Int) {
            animator.cancel()
            animator.duration = path.press(direction)
            animator.start()
            extendHold()
        }

        fun extendHold() {
            view.removeCallbacks(timeout)
            view.postDelayed(timeout, LOST_UP_MS)
        }

        fun release(canceled: Boolean = false) {
            view.removeCallbacks(timeout)
            animator.cancel()
            animator.duration = path.release(canceled)
            animator.start()
        }

        fun dispose() {
            view.removeCallbacks(timeout)
            animator.cancel()
            applyOffset(0f)
        }
    }
}

/** Option 04. Distances are in dp and times in milliseconds. */
internal class LightSpring {
    private var offset = 0f
    private var start = 0f
    private var target = 0f
    private var returning = false
    private var finishTap = false

    fun press(direction: Int): Long {
        start = offset
        // Give a fresh tap a little room even when the previous lift is near its peak.
        target = direction * (start * direction + 1.5f).coerceIn(7.3f, 10.5f)
        returning = false
        return 1780L
    }

    fun release(canceled: Boolean = false): Long {
        start = offset
        returning = true
        // Very short taps may have no rendered lift yet. Complete a short pulse
        // instead of returning from zero or holding the panel in place.
        finishTap = !canceled && start * target < 2f * kotlin.math.abs(target)
        return if (finishTap) 960L else 800L
    }

    fun sample(ms: Float): Float {
        offset = when {
            !returning -> {
                val held = if (target < 0f) -9.5f else 9.5f
                start + (target - start) * ease(ms / 350f) + (held - target) * ease(ms / 1780f)
            }
            finishTap && ms < 160f -> start + (target - start) * ease(ms / 160f)
            else -> {
                val elapsed = if (finishTap) ms - 160f else ms
                val peak = if (finishTap) target else start
                if (elapsed < 440f) peak * (1f - 1.115f * ease(elapsed / 440f))
                else -0.115f * peak * (1f - ease((elapsed - 440f) / 360f))
            }
        }
        return offset
    }

    private fun ease(fraction: Float): Float {
        val t = fraction.coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}
