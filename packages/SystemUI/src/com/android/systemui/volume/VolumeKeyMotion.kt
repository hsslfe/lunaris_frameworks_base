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
    private data class Press(val direction: Int, val device: Int, val downTime: Long)

    private val panels = mutableSetOf<Panel>()
    private var current: Press? = null
    private var holding = false

    override fun handleSystemKey(event: KeyEvent) {
        val direction = when (event.keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> -1
            KeyEvent.KEYCODE_VOLUME_DOWN -> 1
            else -> return
        }
        val key = Press(direction, event.deviceId, event.downTime)
        when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                if (event.repeatCount > 0) {
                    if (key != current || holding) return
                    holding = true
                    panels.forEach { it.hold(direction) }
                } else if (key != current) {
                    current = key
                    holding = false
                    panels.forEach { if (key.downTime > it.attachedAt) it.tap(direction) }
                }
            }
            KeyEvent.ACTION_UP -> {
                if (key != current) return
                current = null
                holding = false
                panels.forEach { it.release(event.isCanceled) }
            }
        }
    }

    suspend fun follow(view: View, applyOffset: (Float) -> Unit) {
        if (!view.context.volumeMotionEnabled()) return
        val panel = Panel(view, applyOffset)
        panels.add(panel)
        try {
            // Skip the opening tap. A hold may already have been confirmed while inflating.
            if (holding) current?.let { panel.hold(it.direction) }
            awaitCancellation()
        } finally {
            panels.remove(panel)
            panel.dispose()
            if (panels.isEmpty() && holding) {
                holding = false
                current = null
            }
        }
    }

    private class Panel(private val view: View, private val applyOffset: (Float) -> Unit) {
        val attachedAt = SystemClock.uptimeMillis()
        private val density = view.resources.displayMetrics.density
        private val path = VolumeKeyPath()
        private var pressed = false
        private var holding = false
        private val fallback = Runnable { release(false) }
        private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            interpolator = LinearInterpolator()
            addUpdateListener {
                val time = if (holding) it.currentPlayTime.toFloat()
                    else it.animatedFraction * it.duration
                applyOffset(density * path.sample(time))
            }
        }

        fun tap(direction: Int) {
            view.removeCallbacks(fallback)
            animator.cancel()
            pressed = true
            holding = false
            path.press(direction)
            animator.repeatCount = 0
            animator.duration = 200L
            animator.start()
            // A missing key-up can only produce a single tap, never a periodic pulse.
            view.postDelayed(fallback, android.view.ViewConfiguration.getKeyRepeatTimeout() + 100L)
        }

        fun hold(direction: Int) {
            view.removeCallbacks(fallback)
            animator.cancel()
            pressed = true
            holding = true
            path.hold(direction)
            animator.repeatCount = ValueAnimator.INFINITE
            animator.duration = 460L
            animator.start()
        }

        fun release(canceled: Boolean) {
            if (!pressed) return
            view.removeCallbacks(fallback)
            animator.cancel()
            holding = false
            pressed = false
            animator.repeatCount = 0
            animator.duration = path.release(canceled)
            animator.start()
        }

        fun dispose() {
            view.removeCallbacks(fallback)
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
    private var holding = false
    private var returning = false
    private var shortTap = false
    private var returnTime = 0f
    private var elapsed = 0f

    fun press(sign: Int) {
        start = offset
        direction = sign
        peak = sign * (sign * start + 1.5f).coerceIn(7f, 13f)
        holding = false
        returning = false
        elapsed = 0f
    }

    fun hold(sign: Int) {
        press(sign)
        holding = true
    }

    fun release(canceled: Boolean): Long {
        returning = true
        shortTap = !holding && !canceled && elapsed < 100f && offset * direction < 2f
        start = offset
        returnTime = if (!holding) 296f else 390f
        return (returnTime * 1.65f).toLong() + if (shortTap) 101L else 1L
    }

    fun sample(ms: Float): Float {
        elapsed = ms
        offset = when {
            !returning && !holding -> start + (peak - start) * ease(ms / 200f)
            !returning -> {
                val pulse = kotlin.math.sin(Math.PI * ms / 460.0).toFloat()
                start + (12f * direction - start) * ease(ms / 320f) +
                    direction * 3.4f * ease(ms / 320f) * pulse * pulse
            }
            shortTap && ms < 100f -> start + (peak - start) * ease(ms / 100f)
            else -> {
                val q = (ms - if (shortTap) 100f else 0f) / returnTime
                val from = if (shortTap) peak else start
                if (q < 1f) from * (1f - (if (holding) 1.06f else 1f) * ease(q))
                else if (!holding) 0f else -0.06f * from * (1f - ease((q - 1f) / .65f))
            }
        }
        return offset
    }

    private fun ease(fraction: Float): Float {
        val t = fraction.coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}
