/*
 * Copyright (C) 2026 Lunaris AOSP
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.media.controls.ui.view

import android.animation.ValueAnimator
import android.app.WallpaperColors
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.widget.SeekBar
import com.android.internal.graphics.ColorUtils
import com.android.systemui.media.controls.shared.MediaSeekBarStyle
import java.util.WeakHashMap
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ceil
import kotlin.math.sin

/** Artwork-tinted tracks; native SeekBar owns progress, accessibility and scrubbing. */
class ArtworkStyleSeekBar(
    context: Context,
    val style: MediaSeekBarStyle,
) : SeekBar(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val wave = Path()
    private val trackGradient = GradientCache()
    private val fillGradient = GradientCache()
    private val density = resources.displayMetrics.density
    private var artwork: Drawable? = null
    private var palette: Pair<Int, Int>? = null
    private var fallback = context.getColor(android.R.color.system_accent1_400)
    @Volatile private var generation = 0
    private var playing = false
    private var animationsAllowed = true
    private var aggregatedVisible = false
    private var lastFrame = 0L
    private var phase = 0f
    private var motion = 0f
    private var displayedProgress = Float.NaN
    private var lastMaximum = -1
    private var lastMinimum = -1
    private var lastFallback = 0
    private var cachedFallback = 0
    private var hasCachedFallback = false

    private val supportsMotion: Boolean
        get() = style == MediaSeekBarStyle.DUAL_TONE_GLASS ||
            style == MediaSeekBarStyle.SOFT_GRADIENT ||
            style == MediaSeekBarStyle.SEGMENTED_BARS

    var isScrubbing = false
        set(value) {
            if (field == value) return
            field = value
            if (supportsMotion) invalidate()
        }

    fun setPlaybackState(isPlaying: Boolean, animate: Boolean = true) {
        if (playing == isPlaying && animationsAllowed == animate) return
        playing = isPlaying
        animationsAllowed = animate
        if (supportsMotion) invalidate()
    }

    private fun resetMotion() {
        lastFrame = 0L
        motion = 0f
        phase = 0f
        displayedProgress = Float.NaN
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        aggregatedVisible = isVisible
        if (!isVisible) resetMotion() else if (supportsMotion) invalidate()
    }

    init {
        thumb = ColorDrawable(Color.WHITE)
        progressDrawable = ColorDrawable(Color.TRANSPARENT)
        background = null
        splitTrack = false
        thumbOffset = 0
        setPadding(0, 0, 0, 0)
    }

    override fun setPadding(left: Int, top: Int, right: Int, bottom: Int) {
        val inset = ceil(6f * resources.displayMetrics.density).toInt()
        super.setPadding(maxOf(left, inset), top, maxOf(right, inset), bottom)
    }

    fun setBarColor(color: Int) {
        if (fallback == color) return
        fallback = color
        invalidate()
    }

    fun setArtwork(value: Drawable?) {
        if (artwork === value) return
        artwork = value
        palette = null
        generation++
        invalidate()
        if (isAttachedToWindow) loadArtwork()
    }

    private fun loadArtwork() {
        val source = artwork ?: return
        val request = ++generation
        executor.execute {
            if (generation != request) return@execute
            val result = artworkPalette(source)
            post {
                if (isAttachedToWindow && generation == request) {
                    palette = result
                    invalidate()
                }
            }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        loadArtwork()
    }

    override fun onDetachedFromWindow() {
        generation++
        aggregatedVisible = false
        resetMotion()
        super.onDetachedFromWindow()
    }

    private fun solid(color: Int) {
        paint.shader = null
        paint.color = color
    }

    // Each track has at most one stationary gradient and one played gradient.
    // Keep separate slots so advancing the thumb doesn't evict the background.
    private class GradientCache {
        private var shader: LinearGradient? = null
        private var left = 0f
        private var top = 0f
        private var right = 0f
        private var bottom = 0f
        private var start = 0
        private var end = 0

        fun get(x1: Float, y1: Float, x2: Float, y2: Float, a: Int, b: Int): LinearGradient {
            val cached = shader
            if (cached != null && left == x1 && top == y1 && right == x2 && bottom == y2 &&
                start == a && end == b) return cached
            left = x1
            top = y1
            right = x2
            bottom = y2
            start = a
            end = b
            return LinearGradient(x1, y1, x2, y2, a, b, Shader.TileMode.CLAMP).also { shader = it }
        }
    }

    private fun rounded(canvas: Canvas, l: Float, t: Float, r: Float, b: Float) {
        if (r <= l || b <= t) return
        val radius = minOf((b - t) / 2f, (r - l) / 2f)
        canvas.drawRoundRect(l, t, r, b, radius, radius, paint)
    }

    override fun onDraw(canvas: Canvas) {
        val left = paddingLeft.toFloat()
        val right = (width - paddingRight).toFloat()
        val length = right - left
        val available = (height - paddingTop - paddingBottom).toFloat()
        if (length <= 0f || available <= 0f) return
        val y = paddingTop + available / 2f
        val now = SystemClock.uptimeMillis()
        val animate = supportsMotion && isAttachedToWindow && aggregatedVisible &&
            animationsAllowed && ValueAnimator.areAnimatorsEnabled()
        val dragging = isScrubbing || isPressed
        val active = animate && max > min && (playing || (dragging && isEnabled))
        val dt = if (lastFrame == 0L) 0f else ((now - lastFrame) / 1000f).coerceIn(0f, 0.05f)
        lastFrame = now
        val target = progress.toFloat()
        // Never lag behind a finger, a track change or a large seek. Only smooth
        // small playback position updates from the model between frames.
        if (!animate || !playing || dragging || !displayedProgress.isFinite() ||
            max != lastMaximum || min != lastMinimum || abs(target - displayedProgress) >= 2000f) {
            displayedProgress = target
        } else {
            displayedProgress += (target - displayedProgress) * (1f - exp(-dt / 0.09f))
            if (abs(target - displayedProgress) < 1f) displayedProgress = target
        }
        lastMaximum = max
        lastMinimum = min
        if (animate) {
            val targetMotion = if (active) 1f else 0f
            motion += (targetMotion - motion) * (1f - exp(-dt / 0.14f))
            if (abs(motion - targetMotion) < 0.005f) motion = targetMotion
            if (active || motion > 0f) {
                phase = (phase + dt * 2f * PI.toFloat() / 2.4f) % (2f * PI.toFloat())
            }
        } else {
            motion = 0f
            phase = 0f
        }
        val fraction = if (max > min) ((displayedProgress - min) / (max - min)).coerceIn(0f, 1f) else 0f
        val head = left + length * fraction
        val fallbackColor = progressTintList?.defaultColor ?: fallback
        if (!hasCachedFallback || lastFallback != fallbackColor) {
            lastFallback = fallbackColor
            cachedFallback = vibrant(fallbackColor)
            hasCachedFallback = true
        }
        val primary = palette?.first ?: cachedFallback
        val secondary = palette?.second ?: ColorUtils.blendARGB(primary, Color.WHITE, 0.32f)
        val bright = ColorUtils.blendARGB(primary, Color.WHITE, 0.30f)
        val track = ColorUtils.setAlphaComponent(secondary, 65)
        when (style) {
            MediaSeekBarStyle.DUAL_TONE_GLASS -> {
                val half = minOf(4f * density, available * 0.25f)
                paint.color = Color.WHITE
                paint.shader = trackGradient.get(left, y - half, right, y + half,
                    ColorUtils.setAlphaComponent(secondary, 105), ColorUtils.setAlphaComponent(primary, 48))
                rounded(canvas, left, y - half, right, y + half)
                if (head > left) {
                    paint.shader = fillGradient.get(left, y - half, head, y + half, bright, secondary)
                    rounded(canvas, left, y - half, head, y + half)
                    if (motion > 0f) {
                        // Reflect only inside the played fill; fade at the cycle boundary.
                        val travel = (phase / (2f * PI.toFloat())).coerceIn(0f, 1f)
                        val span = head - left
                        val band = minOf(28f * density, span * 0.45f)
                        val center = left - band + (span + 2f * band) * travel
                        if (band > 0f) {
                            val sheen = (motion * 105f * sin(PI * travel).toFloat())
                                .toInt().coerceIn(0, 255)
                            paint.color = Color.WHITE
                            paint.shader = LinearGradient(center - band, y, center + band, y,
                                intArrayOf(Color.TRANSPARENT,
                                    ColorUtils.setAlphaComponent(Color.WHITE, sheen),
                                    Color.TRANSPARENT),
                                floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
                            rounded(canvas, left, y - half, head, y + half)
                        }
                    }
                }
                solid(ColorUtils.setAlphaComponent(Color.WHITE, 68))
                rounded(canvas, left + density, y - half, right - density, y - half + density)
            }
            MediaSeekBarStyle.SOFT_GRADIENT -> {
                val half = minOf(1.5f * density, available * 0.12f)
                solid(track)
                rounded(canvas, left, y - half, right, y + half)
                if (head > left) {
                    val amplitude = minOf(6f * density, available * 0.30f)
                    wave.rewind()
                    wave.moveTo(left, y)
                    val span = head - left
                    for (i in 0..48) {
                        val f = i / 48f
                        val envelope = WAVE_ENVELOPE[i]
                        val ripple = sin(phase - f * 4f * PI.toFloat())
                        val rise = envelope * amplitude * (1f - 0.18f * motion + 0.18f * motion * ripple)
                        wave.lineTo(left + span * f, y - rise)
                    }
                    wave.lineTo(head, y)
                    wave.close()
                    paint.color = Color.WHITE
                    paint.shader = fillGradient.get(left, y - amplitude, head, y, bright, primary)
                    canvas.drawPath(wave, paint)
                    rounded(canvas, left, y - half, head, y + half)
                }
            }
            MediaSeekBarStyle.SEGMENTED_BARS -> {
                val count = (length / (12f * density)).toInt().coerceIn(6, 24)
                val step = length / count
                val gap = minOf(2.5f * density, step * 0.25f)
                val half = minOf(3.5f * density, available * 0.25f)
                val activeGradient = fillGradient.get(0f, y - half, 0f, y + half, bright, primary)
                for (i in 0 until count) {
                    val l = left + i * step
                    val r = l + step - gap
                    solid(track)
                    rounded(canvas, l, y - half, r, y + half)
                    if (head > l) {
                        val pulse = 0.5f + 0.5f * sin(phase - i * 0.72f)
                        val barHalf = half * (1f - motion * 0.32f * (1f - pulse))
                        val end = minOf(r, head)
                        paint.color = Color.WHITE
                        paint.shader = activeGradient
                        rounded(canvas, l, y - barHalf, end, y + barHalf)
                        // A traveling highlight stays inside the played portion.
                        val highlight = (motion * pulse * 38f).toInt()
                        if (highlight > 0) {
                            solid(ColorUtils.setAlphaComponent(Color.WHITE, highlight))
                            rounded(canvas, l, y - barHalf, end, y + barHalf)
                        }
                    }
                }
            }
            else -> Unit
        }
        if (style != MediaSeekBarStyle.SEGMENTED_BARS && isEnabled && (thumb?.alpha ?: 0) > 0) {
            solid(ColorUtils.blendARGB(bright, Color.WHITE, 0.55f))
            canvas.drawCircle(head, y, minOf(if (isPressed) 5.5f * density else 4.5f * density, available / 2f), paint)
        }
        paint.shader = null
        // No perpetual animator or callbacks when paused, hidden or detached.
        val visibleMotion = head > left && (active || motion > 0f)
        if (animate && (visibleMotion || (playing && abs(displayedProgress - target) >= 1f))) {
            postInvalidateOnAnimation()
        } else {
            lastFrame = 0L
        }
    }

    companion object {
        private val WAVE_ENVELOPE = FloatArray(49) { sin(PI * (it / 48f)).toFloat() }
        private val executor = Executors.newSingleThreadExecutor()
        private val cache = WeakHashMap<Drawable, Pair<Int, Int>?>()

        private fun vibrant(color: Int): Int {
            val hsl = FloatArray(3)
            ColorUtils.colorToHSL(color, hsl)
            hsl[2] = hsl[2].coerceIn(0.40f, 0.72f)
            return ColorUtils.HSLToColor(hsl)
        }

        // All cache access is on this shared worker. Never sample artwork in onDraw.
        private fun artworkPalette(source: Drawable): Pair<Int, Int>? {
            if (cache.containsKey(source)) return cache[source]
            val result = runCatching {
                val copy = source.constantState?.newDrawable()?.mutate() ?: return@runCatching null
                val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
                try {
                    copy.setBounds(0, 0, bitmap.width, bitmap.height)
                    copy.draw(Canvas(bitmap))
                    val colors = WallpaperColors.fromBitmap(bitmap)
                    val first = vibrant(colors.primaryColor.toArgb())
                    val second = colors.secondaryColor?.toArgb()?.let(::vibrant)
                        ?: ColorUtils.blendARGB(first, Color.WHITE, 0.32f)
                    first to second
                } finally {
                    bitmap.recycle()
                }
            }.getOrNull()
            cache[source] = result
            return result
        }
    }
}
