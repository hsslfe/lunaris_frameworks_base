/*
 * Copyright (C) 2024-2025 Lunaris AOSP
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.android.systemui.nowplaying

import com.android.systemui.statusbar.phone.LyricsFetcher

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.view.animation.DecelerateInterpolator
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.text.TextPaint
import android.text.TextUtils
import android.util.Log
import android.util.LruCache
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import androidx.core.view.isVisible
import com.android.systemui.res.R

class NowPlayingView(context: Context) : FrameLayout(context) {

    companion object {
        private const val TAG = "NowPlayingView"
        const val ICON_STYLE_DISABLED = 0
        const val ICON_STYLE_APP = 1
        const val ICON_STYLE_MUSIC = 2
        private const val MARQUEE_SPEED_PX_PER_SEC = 30f
        private const val MARQUEE_DELAY_MS = 1500L
        private const val MARQUEE_GAP_MULTIPLIER = 3f
        private const val MAX_WIDTH_RATIO = 0.55f
    }

    private val trackPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
    }

    private val artistPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
    }

    private val compactPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.LEFT
    }

    // A transition has at most four visible lines. Keep a spare for the next advance.
    private class LyricMask(val bitmap: Bitmap, val baseline: Float)
    private val lyricMasks = LruCache<String, LyricMask>(5)
    private val lyricMaskPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val lyricTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        textAlign = Paint.Align.CENTER
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var marqueeStartRunnable: Runnable? = null

    var trackTitle: String = ""
        set(value) {
            field = value
            resetMarquee()
            if (value.isNotEmpty() && visible) {
                post {
                    if (!suppressed && visible) {
                        isVisible = true
                        alpha = currentAlpha
                    }
                }
            }
            invalidate()
        }

    var artistName: String = ""
        set(value) {
            field = value
            resetMarquee()
            invalidate()
        }

    var textColor: Int = 0xFFFFFFFF.toInt()
        set(value) {
            field = value
            trackPaint.color = value
            artistPaint.color = value and 0x00FFFFFF or 0xB3000000.toInt()
            compactPaint.color = value
            lyricMaskPaint.color = value and 0x00FFFFFF or 0x66000000.toInt()
            updateIconTint()
            invalidate()
        }

    var verticalPosition: Float = 0.98f
        set(value) {
            field = value.coerceIn(0.1f, 1.0f)
            invalidate()
        }

    var iconStyle: Int = ICON_STYLE_DISABLED
        set(value) {
            field = value.coerceIn(ICON_STYLE_DISABLED, ICON_STYLE_MUSIC)
            invalidate()
        }

    var iconSizeDp: Int = 24
        set(value) {
            field = value.coerceIn(5, 40)
            updateIconSize()
            invalidate()
        }

    var useCompactStyle: Boolean = false
        set(value) {
            field = value
            resetMarquee()
            invalidate()
        }

    var lyricsMode: Boolean = false
        set(value) {
            field = value
            resetMarquee()
            invalidate()
        }

    private var lyricLines: List<LyricsFetcher.LyricLine> = emptyList()
    private var lyricIndex = -1
    private val currentLyric get() = lyricLines.getOrNull(lyricIndex)?.text.orEmpty()
    private var lyricPosition = -1f
    private val lyricLineAnimator = ValueAnimator().apply {
        duration = 260
        interpolator = DecelerateInterpolator()
        addUpdateListener {
            lyricPosition = it.animatedValue as Float
            invalidate()
        }
    }

    fun setLyricPosition(lines: List<LyricsFetcher.LyricLine>, index: Int, advance: Boolean) {
        if (lines === lyricLines && index == lyricIndex) return
        val animate = advance && lines === lyricLines && index == lyricIndex + 1 &&
            currentLyric.isNotEmpty() && lyricsMode && isShown
        // A second advance can arrive before the previous line has settled. Cancel without
        // snapping to its target and continue from the fractional row currently on screen.
        lyricLineAnimator.cancel()
        if (lines !== lyricLines) lyricMasks.evictAll()
        if (index >= 0 && currentLyric.isEmpty()) resetMarquee()
        lyricLines = lines
        lyricIndex = index
        if (animate && currentLyric.isNotEmpty() && ValueAnimator.areAnimatorsEnabled()) {
            // Prepare the arriving row before the first moving frame.
            prepareLyricMasks(index)
            lyricLineAnimator.setFloatValues(lyricPosition, index.toFloat())
            lyricLineAnimator.start()
        } else {
            lyricPosition = index.toFloat()
            invalidate()
        }
    }

    var appPackageName: String = ""
        set(value) {
            field = value
            updateAppIcon()
        }

    private var appIconBitmap: Bitmap? = null
    private var defaultIconBitmap: Bitmap? = null
    private var defaultIconTintedBitmap: Bitmap? = null
    private var iconSize: Int = 0
    private val iconPaddingCompact: Float by lazy { 
        resources.getDimensionPixelSize(R.dimen.nowplaying_icon_padding_compact).toFloat()
    }
    private val iconPaddingNormal: Float by lazy { 
        resources.getDimensionPixelSize(R.dimen.nowplaying_icon_padding_normal).toFloat()
    }
    private val titleArtistGap: Float by lazy {
        resources.getDimensionPixelSize(R.dimen.nowplaying_title_artist_gap).toFloat()
    }

    private var fadeAnimator: ValueAnimator? = null
    private var marqueeAnimator: ValueAnimator? = null
    private var currentAlpha: Float = 0f
    private var marqueeOffset: Float = 0f
    private var needsMarquee: Boolean = false
    private var cachedMaxWidth: Float = 0f
    private var cachedWidth: Int = 0
    private var contentLeft: Float = 0f
    private var contentTop: Float = 0f
    private var contentRight: Float = 0f
    private var contentBottom: Float = 0f
    private val hitSlop: Float by lazy {
        24f * resources.displayMetrics.density
    }

    var suppressed: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            if (value) {
                fadeAnimator?.removeAllListeners()
                fadeAnimator?.cancel()
                fadeAnimator = null
                showing = false
                stopMarquee()
                visible = false
            }
        }

    var visible: Boolean
        get() = isVisible
        set(value) {
            isVisible = value && !suppressed
            if (!isVisible) {
                currentAlpha = 0f
                alpha = 0f
            }
        }

    init {
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        isClickable = true
        isFocusable = true
        setWillNotDraw(false)
        visible = false
        val density = resources.displayMetrics.density
        trackPaint.textSize = 14f * density
        artistPaint.textSize = 12f * density
        compactPaint.textSize = 14f * density
        lyricTextPaint.textSize = trackPaint.textSize
        textColor = 0xFFFFFFFF.toInt()
        updateFontFamily()
        updateIconSize()
    }

    private fun updateFontFamily() {
        try {
            val fontFamily = context.resources.getString(
                com.android.internal.R.string.config_bodyFontFamily
            )
            val typeface = Typeface.create(fontFamily, Typeface.NORMAL)
            trackPaint.typeface = typeface
            artistPaint.typeface = typeface
            compactPaint.typeface = typeface
            lyricTextPaint.typeface = typeface
        } catch (e: Exception) {
            Log.e(TAG, "Error loading system font, using default", e)
            val typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            trackPaint.typeface = typeface
            artistPaint.typeface = typeface
            compactPaint.typeface = typeface
            lyricTextPaint.typeface = typeface
        }
    }

    private fun updateIconSize() {
        iconSize = (iconSizeDp * resources.displayMetrics.density).toInt()
        
        loadDefaultIcon()
        if (appPackageName.isNotEmpty()) {
            updateAppIcon()
        }
    }

    private fun loadDefaultIcon() {
        try {
            val drawable = ContextCompat.getDrawable(context, R.drawable.ic_music_note_24dp)
            drawable?.let {
                defaultIconBitmap?.recycle()
                defaultIconBitmap = it.toBitmap(iconSize, iconSize)
                updateIconTint()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error loading default icon", e)
        }
    }

    private fun updateIconTint() {
        defaultIconBitmap?.let { original ->
            try {
                defaultIconTintedBitmap?.recycle()
                defaultIconTintedBitmap = null
                
                val tintedBitmap = Bitmap.createBitmap(iconSize, iconSize, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(tintedBitmap)
                
                val paint = Paint().apply {
                    colorFilter = android.graphics.PorterDuffColorFilter(
                        textColor,
                        android.graphics.PorterDuff.Mode.SRC_IN
                    )
                }
                
                canvas.drawBitmap(original, 0f, 0f, paint)
                defaultIconTintedBitmap = tintedBitmap
            } catch (e: Exception) {
                Log.e(TAG, "Error tinting icon", e)
            }
        }
    }

    private fun updateAppIcon() {
        if (appPackageName.isEmpty()) {
            appIconBitmap?.recycle()
            appIconBitmap = null
            invalidate()
            return
        }

        try {
            val pm = context.packageManager
            val appIcon = pm.getApplicationIcon(appPackageName)
            appIconBitmap?.recycle()
            appIconBitmap = appIcon.toBitmap(iconSize, iconSize)
            invalidate()
        } catch (e: PackageManager.NameNotFoundException) {
            appIconBitmap?.recycle()
            appIconBitmap = null
            invalidate()
        } catch (e: Exception) {
            Log.e(TAG, "Error loading app icon", e)
        }
    }

    var showing = false
        private set

    fun show() {
        if (showing || suppressed || !hasDisplayContent()) return
        showing = true
        visible = true
        fadeTo(1f)
    }

    fun hide() {
        if (!showing && !visible) return
        if (!showing && fadeAnimator?.isRunning == true) return
        showing = false
        stopMarquee()
        fadeTo(0f)
    }

    private fun fadeTo(target: Float) {
        fadeAnimator?.removeAllListeners()
        fadeAnimator?.cancel()
        fadeAnimator = ValueAnimator.ofFloat(currentAlpha, target).apply {
            duration = (300 * kotlin.math.abs(target - currentAlpha)).toLong()
            addUpdateListener {
                currentAlpha = it.animatedValue as Float
                alpha = currentAlpha
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (!showing) visible = false
                }
            })
            start()
        }
    }

    private fun resetMarquee() {
        stopMarquee()
        marqueeOffset = 0f
        needsMarquee = false
    }

    private fun stopMarquee() {
        marqueeAnimator?.cancel()
        marqueeAnimator = null
        marqueeStartRunnable?.let { mainHandler.removeCallbacks(it) }
        marqueeStartRunnable = null
    }

    private fun scheduleMarquee(distance: Float) {
        if (!showing || !isAttachedToWindow || marqueeStartRunnable != null ||
            marqueeAnimator?.isRunning == true) return
        marqueeStartRunnable = Runnable {
            marqueeStartRunnable = null
            if (showing && needsMarquee && isAttachedToWindow) startMarqueeAnimation(distance)
        }.also { mainHandler.postDelayed(it, MARQUEE_DELAY_MS) }
    }

    private fun startMarqueeAnimation(totalDistance: Float) {
        val duration = ((totalDistance / MARQUEE_SPEED_PX_PER_SEC) * 1000).toLong()
        
        marqueeAnimator = ValueAnimator.ofFloat(0f, totalDistance).apply {
            this.duration = duration
            interpolator = LinearInterpolator()
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.RESTART
            
            addUpdateListener { animator ->
                marqueeOffset = animator.animatedValue as Float
                invalidate()
            }
            
            start()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        resetMarquee()
        if (cachedWidth != w) lyricMasks.evictAll()
        cachedWidth = w
        cachedMaxWidth = w * MAX_WIDTH_RATIO
    }

    fun contentCenterOnScreen(): android.graphics.PointF {
        val location = IntArray(2)
        getLocationOnScreen(location)
        return android.graphics.PointF(
            location[0] + (contentLeft + contentRight) / 2f,
            location[1] + (contentTop + contentBottom) / 2f,
        )
    }

    private var coverageFade: android.animation.ValueAnimator? = null
    private var coveredByRows = false
    private val coverageLocation = IntArray(2)

    fun updateRowCoverage(rowBottom: Float, lockTop: Float) {
        getLocationOnScreen(coverageLocation)
        val top = coverageLocation[1] + contentTop
        val covered = showing && contentBottom > contentTop && top < lockTop &&
            rowBottom >= top
        if (covered == coveredByRows) return
        coveredByRows = covered
        // Keep the track visibility animator and user-selected position independent.
        coverageFade?.cancel()
        coverageFade = android.animation.ValueAnimator.ofFloat(
            transitionAlpha, if (covered) 0f else 1f
        ).apply {
            duration = if (covered) 75L else 150L
            addUpdateListener { transitionAlpha = it.animatedValue as Float }
            start()
        }
    }

    override fun onTouchEvent(event: android.view.MotionEvent): Boolean {
        if (coveredByRows) return false
        if (event.action == android.view.MotionEvent.ACTION_DOWN) {
            val x = event.x
            val y = event.y
            val inBounds = x >= (contentLeft - hitSlop)
                    && x <= (contentRight + hitSlop)
                    && y >= (contentTop - hitSlop)
                    && y <= (contentBottom + hitSlop)
            if (!inBounds) return false
        }
        return super.onTouchEvent(event)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (defaultIconBitmap == null) updateIconSize()
        if (showing) {
            currentAlpha = 1f
            alpha = 1f
        }
    }

    override fun onDetachedFromWindow() {
        coverageFade?.cancel()
        coverageFade = null
        coveredByRows = false
        transitionAlpha = 1f
        super.onDetachedFromWindow()
        
        fadeAnimator?.cancel()
        fadeAnimator = null
        stopMarquee()

        lyricLineAnimator.cancel()
        lyricPosition = lyricIndex.toFloat()
        lyricMasks.evictAll()
        
        mainHandler.removeCallbacksAndMessages(null)
        
        appIconBitmap?.recycle()
        appIconBitmap = null
        defaultIconBitmap?.recycle()
        defaultIconBitmap = null
        defaultIconTintedBitmap?.recycle()
        defaultIconTintedBitmap = null
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        if (!hasDisplayContent()) return

        val centerX = width / 2f
        val yPosition = height * verticalPosition

        if (cachedWidth != width) {
            resetMarquee()
            lyricMasks.evictAll()
            cachedWidth = width
            cachedMaxWidth = width * MAX_WIDTH_RATIO
        }

        if (lyricsMode && currentLyric.isNotEmpty()) {
            val gap = trackPaint.textSize * 1.12f
            val top = gap - trackPaint.ascent()
            val bottom = height - gap - trackPaint.descent()
            val baseline = if (bottom >= top) yPosition.coerceIn(top, bottom) else height / 2f
            drawLyricsStyle(canvas, centerX, baseline, cachedMaxWidth)
        } else if (useCompactStyle) {
            drawCompactStyleWithMarquee(canvas, centerX, yPosition, cachedMaxWidth)
        } else {
            drawNormalStyle(canvas, centerX, yPosition, cachedMaxWidth)
        }
    }

    private fun hasDisplayContent(): Boolean =
        if (lyricsMode) currentLyric.isNotEmpty() || trackTitle.isNotEmpty() else trackTitle.isNotEmpty()

    // Shape and truncate each line once at its largest size. Scaling the same glyph mask
    // keeps hinting, kerning and the ellipsis fixed throughout the move. Tint stays live.
    private fun prepareLyricMasks(center: Int) {
        if (cachedMaxWidth <= 0f) return
        for (index in center - 1..center + 1) {
            val line = lyricLines.getOrNull(index)?.text ?: continue
            if (line.isNotEmpty()) lyricMask(line, cachedMaxWidth)
        }
    }

    private fun lyricMask(line: String, maxWidth: Float): LyricMask {
        lyricMasks.get(line)?.let { return it }
        val paint = lyricTextPaint
        val text = TextUtils.ellipsize(line, paint, maxWidth, TextUtils.TruncateAt.END)
        val metrics = paint.fontMetricsInt
        val mask = Bitmap.createBitmap(
            kotlin.math.ceil(maxWidth).toInt().coerceAtLeast(1) + 2,
            (metrics.bottom - metrics.top).coerceAtLeast(1) + 2,
            Bitmap.Config.ALPHA_8,
        )
        mask.density = Bitmap.DENSITY_NONE
        Canvas(mask).drawText(text, 0, text.length, mask.width / 2f, 1f - metrics.top, paint)
        mask.prepareToDraw()
        return LyricMask(mask, 1f - metrics.top).also { lyricMasks.put(line, it) }
    }

    private fun drawLyricsStyle(canvas: Canvas, centerX: Float, yPosition: Float, maxWidth: Float) {
        val mainSize = trackPaint.textSize
        val gap = mainSize * 1.12f
        val paint = lyricMaskPaint
        val originalAlpha = paint.alpha
        val first = lyricPosition.toInt() - 1
        for (index in first..first + 3) {
            val row = index - lyricPosition
            val distance = kotlin.math.abs(row)
            if (distance >= 2f) continue
            val line = lyricLines.getOrNull(index)?.text ?: continue
            if (line.isEmpty()) continue
            val mask = lyricMask(line, maxWidth)
            val emphasis = (1f - distance).coerceIn(0f, 1f)
            val opacity = (2f - distance).coerceIn(0f, 1f)
            val scale = 0.72f + 0.28f * emphasis
            val alpha = originalAlpha + (trackPaint.alpha - originalAlpha) * emphasis
            paint.alpha = (alpha * opacity).toInt()
            val save = canvas.save()
            canvas.translate(centerX, yPosition + row * gap)
            canvas.scale(scale, scale)
            canvas.drawBitmap(mask.bitmap, -mask.bitmap.width / 2f, -mask.baseline, paint)
            canvas.restoreToCount(save)
        }
        paint.alpha = originalAlpha
        contentLeft = centerX - maxWidth / 2f
        contentRight = centerX + maxWidth / 2f
        contentTop = yPosition - gap - mainSize
        contentBottom = yPosition + gap + mainSize * 0.3f
    }

    private fun drawCompactStyleWithMarquee(canvas: Canvas, centerX: Float, yPosition: Float, maxWidth: Float) {
        val separator = if (artistName.isNotEmpty()) " ~ " else ""
        val fullText = "$trackTitle$separator$artistName"
        
        compactPaint.textSize = trackPaint.textSize
        compactPaint.color = trackPaint.color
        compactPaint.typeface = trackPaint.typeface
        
        val iconToDraw = when (iconStyle) {
            ICON_STYLE_APP -> appIconBitmap
            ICON_STYLE_MUSIC -> defaultIconTintedBitmap
            else -> null
        }
        
        val iconWidth = if (iconToDraw != null) iconSize + iconPaddingCompact else 0f
        val availableTextWidth = maxWidth - iconWidth
        val textWidth = compactPaint.measureText(fullText)
        
        needsMarquee = textWidth > availableTextWidth
        
        canvas.save()
        try {
            if (needsMarquee) {
                val gapWidth = compactPaint.measureText(" ") * MARQUEE_GAP_MULTIPLIER
                val totalWidth = textWidth + gapWidth
                
                val startX = centerX - (maxWidth / 2f)
                
                if (iconToDraw != null) {
                    val iconX = startX
                    val iconY = yPosition - (iconSize / 2f) - (compactPaint.textSize / 4f)
                    canvas.drawBitmap(iconToDraw, iconX, iconY, null)
                }
                
                val textStartX = startX + iconWidth
                canvas.clipRect(textStartX, 0f, startX + maxWidth, height.toFloat())
                
                val offset1 = -marqueeOffset
                val offset2 = offset1 + totalWidth
                
                canvas.drawText(fullText, textStartX + offset1, yPosition, compactPaint)
                canvas.drawText(fullText, textStartX + offset2, yPosition, compactPaint)

                scheduleMarquee(totalWidth)
            } else {
                stopMarquee()
                val totalContentWidth = iconWidth + textWidth
                val startX = centerX - (totalContentWidth / 2f)
                
                if (iconToDraw != null) {
                    val iconX = startX
                    val iconY = yPosition - (iconSize / 2f) - (compactPaint.textSize / 4f)
                    canvas.drawBitmap(iconToDraw, iconX, iconY, null)
                }
                
                val textX = startX + iconWidth
                canvas.drawText(fullText, textX, yPosition, compactPaint)
            }
        } finally {
            canvas.restore()
        }

        val halfW = maxWidth / 2f
        val textH = compactPaint.textSize
        contentLeft = centerX - halfW
        contentRight = centerX + halfW
        contentTop = yPosition - textH
        contentBottom = yPosition + (textH * 0.3f)
    }

    private fun drawNormalStyle(canvas: Canvas, centerX: Float, yPosition: Float, maxWidth: Float) {
        var currentY = yPosition
        
        val iconToDraw = when (iconStyle) {
            ICON_STYLE_APP -> appIconBitmap
            ICON_STYLE_MUSIC -> defaultIconTintedBitmap
            else -> null
        }
        
        if (iconToDraw != null) {
            val iconX = centerX - (iconSize / 2f)
            val iconY = currentY - iconSize - iconPaddingNormal
            canvas.drawBitmap(iconToDraw, iconX, iconY, null)
        }
        
        val trackWidth = trackPaint.measureText(trackTitle)
        needsMarquee = trackWidth > maxWidth
        
        canvas.save()
        try {
            if (needsMarquee) {
                val gapWidth = trackPaint.measureText(" ") * MARQUEE_GAP_MULTIPLIER
                val totalWidth = trackWidth + gapWidth
                
                canvas.clipRect(centerX - maxWidth/2f, 0f, centerX + maxWidth/2f, height.toFloat())
                
                val offset1 = centerX - maxWidth/2f - marqueeOffset
                val offset2 = offset1 + totalWidth
                
                compactPaint.textSize = trackPaint.textSize
                compactPaint.color = trackPaint.color
                compactPaint.typeface = trackPaint.typeface
                
                canvas.drawText(trackTitle, offset1, currentY, compactPaint)
                canvas.drawText(trackTitle, offset2, currentY, compactPaint)
                
                scheduleMarquee(totalWidth)
            } else {
                stopMarquee()
                val truncatedTrack = TextUtils.ellipsize(
                    trackTitle,
                    trackPaint,
                    maxWidth,
                    TextUtils.TruncateAt.END
                ).toString()
                
                canvas.drawText(truncatedTrack, centerX, currentY, trackPaint)
            }
        } finally {
            canvas.restore()
        }

        if (artistName.isNotEmpty()) {
            val truncatedArtist = TextUtils.ellipsize(
                artistName,
                artistPaint,
                maxWidth,
                TextUtils.TruncateAt.END
            ).toString()
            
            val artistY = currentY + trackPaint.textSize + titleArtistGap
            canvas.drawText(truncatedArtist, centerX, artistY, artistPaint)
        }

        val halfW = (maxWidth / 2f).coerceAtLeast(trackPaint.measureText(trackTitle) / 2f)
        val bottomY = if (artistName.isNotEmpty())
            currentY + trackPaint.textSize + titleArtistGap + artistPaint.textSize
        else
            currentY + trackPaint.textSize
        contentLeft = centerX - halfW
        contentRight = centerX + halfW
        contentTop = yPosition - (if (iconStyle != ICON_STYLE_DISABLED) iconSize + iconPaddingNormal else 0f)
        contentBottom = bottomY
    }

    fun updateTextSize(trackSize: Float, artistSize: Float) {
        val density = resources.displayMetrics.density
        trackPaint.textSize = trackSize * density
        artistPaint.textSize = artistSize * density
        compactPaint.textSize = trackSize * density
        if (lyricTextPaint.textSize != trackPaint.textSize) {
            lyricTextPaint.textSize = trackPaint.textSize
            lyricMasks.evictAll()
        }
        resetMarquee()
        invalidate()
    }
}
