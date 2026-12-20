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
    private const val LOST_UP_MS = 2200L

    private data class Press(
        val direction: Int,
        val downTime: Long,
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
                    panels.forEach { it.repeatPress(direction) }
                    return
                }
                current = Press(direction, event.downTime)
                panels.forEach { panel ->
                    if (event.downTime > panel.attachedAt) panel.press(direction)
                }
            }
            KeyEvent.ACTION_UP -> {
                // A late release must not interrupt a newer press or a direction change.
                if (key == null || key.released || key.direction != direction ||
                    key.downTime != event.downTime) return
                key.released = true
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
            // The key that opened the dialog is not a step. Its first repeat can
            // still start a hold once the panel is on screen.
            awaitCancellation()
        } finally {
            panels.remove(panel)
            panel.dispose()
        }
    }

    private class Panel(private val view: View, private val applyOffset: (Float) -> Unit) {
        val attachedAt = SystemClock.uptimeMillis()
        private val density = view.resources.displayMetrics.density
        private val timeout = Runnable { release() }
        private val path = VolumeKeyPath()
        private var pressed = false
        private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            interpolator = LinearInterpolator()
            addUpdateListener {
                val time = if (pressed) it.currentPlayTime.toFloat()
                    else it.animatedFraction * it.duration
                applyOffset(density * path.sample(time))
            }
        }

        fun press(direction: Int) {
            animator.cancel()
            pressed = true
            path.press(direction)
            animator.repeatCount = ValueAnimator.INFINITE
            animator.duration = 460L
            animator.start()
            extendHold()
        }

        fun repeatPress(direction: Int) {
            if (pressed) extendHold() else press(direction)
        }

        private fun extendHold() {
            view.removeCallbacks(timeout)
            view.postDelayed(timeout, LOST_UP_MS)
        }

        fun release(canceled: Boolean = false) {
            if (!pressed) return
            pressed = false
            view.removeCallbacks(timeout)
            animator.cancel()
            animator.repeatCount = 0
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

/** Rigid panel translation in dp. Key repeats keep a single continuous time base. */
internal class VolumeKeyPath {
    private var offset = 0f
    private var start = 0f
    private var direction = 0
    private var peak = 0f
    private var returning = false
    private var shortTap = false
    private var returnTime = 0f
    private var elapsed = 0f

    fun press(sign: Int) {
        start = offset
        direction = sign
        peak = sign * (sign * start + 1.5f).coerceIn(7f, 13f)
        returning = false
        elapsed = 0f
    }

    fun release(canceled: Boolean): Long {
        returning = true
        shortTap = !canceled && elapsed < 100f && offset * direction < 2f
        start = offset
        returnTime = if (elapsed < 240f) 296f else 390f
        return (returnTime * 1.65f).toLong() + if (shortTap) 101L else 1L
    }

    fun sample(ms: Float): Float {
        elapsed = ms
        offset = when {
            !returning -> {
                val pulse = kotlin.math.sin(Math.PI * (ms - 200f) / 460.0).toFloat()
                start + (peak - start) * ease(ms / 200f) +
                    (12f * direction - peak) * ease((ms - 120f) / 520f) +
                    direction * 3.4f * ease((ms - 200f) / 200f) * pulse * pulse
            }
            shortTap && ms < 100f -> start + (peak - start) * ease(ms / 100f)
            else -> {
                val q = (ms - if (shortTap) 100f else 0f) / returnTime
                val from = if (shortTap) peak else start
                if (q < 1f) from * (1f - 1.06f * ease(q))
                else -0.06f * from * (1f - ease((q - 1f) / .65f))
            }
        }
        return offset
    }

    private fun ease(fraction: Float): Float {
        val t = fraction.coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}
