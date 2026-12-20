/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.volume

import android.animation.ValueAnimator
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.ViewConfiguration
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
                    panels.forEach { if (it.wasVisible(key.downTime)) it.tap(direction) }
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
            // A replacement panel can attach during a hold. Only the key-up or
            // a new key-down ends ownership of that press.
        }
    }

    private class Panel(private val view: View, private val applyOffset: (Float) -> Unit) {
        private val attachedAt = SystemClock.uptimeMillis()
        private val density = view.resources.displayMetrics.density
        private val path = VolumeKeyPath()
        private val settle = Runnable { returnToRest() }
        private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            interpolator = LinearInterpolator()
            addUpdateListener {
                val ms = if (path.held) it.currentPlayTime.toFloat()
                    else it.animatedFraction * it.duration
                applyOffset(density * path.sample(ms))
            }
        }

        fun wasVisible(downTime: Long) = downTime > attachedAt && view.isShown

        private fun animate(durationMs: Long) {
            animator.repeatCount = if (path.held) ValueAnimator.INFINITE else 0
            animator.duration = durationMs
            animator.start()
        }

        fun tap(direction: Int) {
            view.removeCallbacks(settle)
            animator.cancel()
            animate(path.press(direction, SystemClock.uptimeMillis()))
            // Guard only an unconfirmed down with no matching up. A confirmed
            // hold removes this callback and stays active until key-up.
            view.postDelayed(settle, ViewConfiguration.getKeyRepeatTimeout() + 100L)
        }

        fun hold(direction: Int) {
            view.removeCallbacks(settle)
            animator.cancel()
            animate(path.hold(direction))
        }

        fun release(canceled: Boolean) {
            view.removeCallbacks(settle)
            if (!path.active) return
            if (canceled || path.held) {
                returnToRest()
            } else {
                // Give the next tap a chance to cancel the return. This overlaps
                // the lift on short taps and never defers a long-press release.
                view.postDelayed(settle, path.settleDelay(SystemClock.uptimeMillis()))
            }
        }

        private fun returnToRest() {
            if (!path.active) return
            animator.cancel()
            animate(path.release())
        }

        fun dispose() {
            view.removeCallbacks(settle)
            animator.cancel()
            applyOffset(0f)
        }
    }
}

/** Translation in dp, independent of the panel's entrance, expansion and slider. */
internal class VolumeKeyPath {
    private companion object {
        const val FIRST_LIFT_MS = 140L
        const val RETURN_MS = 165L
        const val HOLD_PERIOD_MS = 650L
        const val LIMIT = 12f
        const val REST_LIFT = 10.5f
    }

    private var direction = 0
    private var lastTap = 0L
    private var step = 0
    private var offset = 0f
    private var velocity = 0f
    private var start = 0f
    private var control = 0f
    private var peak = 0f
    private var target = 0f
    private var rise = 0L
    private var fall = 0L
    var held = false
        private set
    val active: Boolean get() = direction != 0

    fun press(sign: Int, now: Long): Long {
        val interval = now - lastTap
        val continuing = sign == direction || (!active && sign * offset > 4.5f && interval < 300L)
        lastTap = now
        step = if (continuing) (step + 1).coerceAtMost(4) else 1
        direction = sign
        held = false
        if (step == 1) return move(6f * sign, FIRST_LIFT_MS)

        // Reserve the top 1.5 dp for feedback even after reaching the last step.
        val lift = when (step) {
            2 -> 7.9f
            3 -> 9.5f
            else -> REST_LIFT
        }
        val beat = interval.coerceIn(100L, 180L)
        val crest = if (offset * sign > 11.2f) {
            // An early tap caught the crest. Rebound on the same side instead
            // of restarting a nearly flat path at the travel limit.
            REST_LIFT - .5f
        } else {
            lift + if (step == 4) 1.5f else .8f
        }
        return move(sign * crest, beat * 3 / 5, sign * lift, beat * 2 / 5)
    }

    fun settleDelay(now: Long): Long =
        if (step > 1) 150L else (FIRST_LIFT_MS - (now - lastTap)).coerceAtLeast(95L)

    fun hold(sign: Int): Long {
        direction = sign
        held = true
        move(sign * REST_LIFT, 240L)
        return HOLD_PERIOD_MS
    }

    fun release(): Long {
        direction = 0
        held = false
        return move(0f, RETURN_MS)
    }

    private fun move(to: Float, up: Long, rest: Float = to, down: Long = 0L): Long {
        start = offset
        // Carry the rendered velocity into the next cubic. A bounded control
        // point keeps interrupted transitions within the same travel limits.
        val lead = (velocity * up / 3f).coerceIn(-1.5f, 1.5f)
        control = (start + lead).coerceIn(-LIMIT, LIMIT)
        peak = to
        target = rest
        rise = up
        fall = down
        return up + down
    }

    fun sample(ms: Float): Float {
        if (ms < rise) {
            cubic(start, control, peak, ms, rise)
        } else if (held) {
            // A slow, shallow pulse around the lifted position, never through zero.
            val phase = 2.0 * Math.PI * (ms - rise) / HOLD_PERIOD_MS
            offset = direction * (REST_LIFT + .7f * (1f - kotlin.math.cos(phase).toFloat()))
            velocity = direction * .7f * (2.0 * Math.PI / HOLD_PERIOD_MS * kotlin.math.sin(phase)).toFloat()
        } else if (ms < rise + fall) {
            cubic(peak, peak, target, ms - rise, fall)
        } else {
            offset = target
            velocity = 0f
        }
        return offset
    }

    private fun cubic(from: Float, handle: Float, to: Float, ms: Float, duration: Long) {
        val t = ms / duration
        val u = 1f - t
        offset = u * u * (u * from + 3f * t * handle) + t * t * (3f - 2f * t) * to
        velocity = 3f * u * (u * (handle - from) + 2f * t * (to - handle)) / duration
    }
}
