/*
 * Copyright (C) 2026 Lunaris AOSP
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.media.controls.ui.view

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
import android.widget.SeekBar
import com.android.internal.graphics.ColorUtils
import com.android.systemui.media.controls.shared.MediaSeekBarStyle
import java.util.WeakHashMap
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.sin

/** Artwork-tinted tracks; native SeekBar owns progress, accessibility and scrubbing. */
class ArtworkStyleSeekBar(
    context: Context,
    val style: MediaSeekBarStyle,
) : SeekBar(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val wave = Path()
    private val density = resources.displayMetrics.density
    private var artwork: Drawable? = null
    private var palette: Pair<Int, Int>? = null
    private var fallback = context.getColor(android.R.color.system_accent1_400)
    @Volatile private var generation = 0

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
        super.onDetachedFromWindow()
    }

    private fun solid(color: Int) {
        paint.shader = null
        paint.color = color
    }

    private fun gradient(x1: Float, y1: Float, x2: Float, y2: Float, a: Int, b: Int) {
        paint.color = Color.WHITE
        paint.shader = LinearGradient(x1, y1, x2, y2, a, b, Shader.TileMode.CLAMP)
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
        val fraction = if (max > min) ((progress - min).toFloat() / (max - min)).coerceIn(0f, 1f) else 0f
        val head = left + length * fraction
        val fallbackColor = progressTintList?.defaultColor ?: fallback
        val primary = palette?.first ?: vibrant(fallbackColor)
        val secondary = palette?.second ?: ColorUtils.blendARGB(primary, Color.WHITE, 0.32f)
        val bright = ColorUtils.blendARGB(primary, Color.WHITE, 0.30f)
        val track = ColorUtils.setAlphaComponent(secondary, 65)
        when (style) {
            MediaSeekBarStyle.DUAL_TONE_GLASS -> {
                val half = minOf(4f * density, available * 0.25f)
                gradient(left, y - half, right, y + half,
                    ColorUtils.setAlphaComponent(secondary, 105), ColorUtils.setAlphaComponent(primary, 48))
                rounded(canvas, left, y - half, right, y + half)
                if (head > left) {
                    gradient(left, y - half, head, y + half, bright, secondary)
                    rounded(canvas, left, y - half, head, y + half)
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
                        val rise = sin(PI * f).toFloat() * amplitude
                        wave.lineTo(left + span * f, y - rise)
                    }
                    wave.lineTo(head, y)
                    wave.close()
                    gradient(left, y - amplitude, head, y, bright, primary)
                    canvas.drawPath(wave, paint)
                    rounded(canvas, left, y - half, head, y + half)
                }
            }
            MediaSeekBarStyle.SEGMENTED_BARS -> {
                val count = (length / (12f * density)).toInt().coerceIn(6, 24)
                val step = length / count
                val gap = minOf(2.5f * density, step * 0.25f)
                val half = minOf(3.5f * density, available * 0.25f)
                for (i in 0 until count) {
                    val l = left + i * step
                    val r = l + step - gap
                    solid(track)
                    rounded(canvas, l, y - half, r, y + half)
                    if (head > l) {
                        gradient(l, y - half, l, y + half, bright, primary)
                        rounded(canvas, l, y - half, minOf(r, head), y + half)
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
    }

    companion object {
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
