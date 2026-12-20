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
            // A new tap within the same run keeps the current lift in flight.
            if (!path.continuing(direction)) {
                animator.cancel()
                animate(path.press(direction))
            }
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
                view.postDelayed(settle, VolumeKeyPath.TAP_GAP_MS)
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

/** A single bounded vertical translation, independent of the entrance and level animations. */
internal class VolumeKeyPath {
    companion object {
        const val TAP_GAP_MS = 150L
        private const val LIFT_MS = 150L
        private const val RETURN_MS = 165L
        private const val HOLD_PERIOD_MS = 650L
    }

    private var offset = 0f
    private var start = 0f
    private var direction = 0
    private var duration = LIFT_MS
    var held = false
        private set
    val active: Boolean get() = direction != 0

    fun continuing(sign: Int) = direction == sign && !held

    fun press(sign: Int): Long {
        start = offset
        direction = sign
        held = false
        duration = LIFT_MS
        return duration
    }

    fun hold(sign: Int): Long {
        start = offset
        direction = sign
        held = true
        return HOLD_PERIOD_MS
    }

    fun release(): Long {
        start = offset
        direction = 0
        held = false
        duration = RETURN_MS
        return duration
    }

    fun sample(ms: Float): Float {
        if (held) {
            // Keep the entire pulse on the pressed side, even at its trough.
            val wave = kotlin.math.sin(Math.PI * ms / HOLD_PERIOD_MS).toFloat()
            val target = direction * (10f + 1.4f * wave * wave)
            offset = start + (target - start) * ease(ms / 260f)
        } else {
            val target = direction * 7f
            offset = start + (target - start) * ease(ms / duration)
        }
        return offset
    }

    private fun ease(fraction: Float): Float {
        val t = fraction.coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}
