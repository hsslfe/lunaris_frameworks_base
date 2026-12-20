/*
 * Copyright (C) 2025-2026 AxionOS Project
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

package com.android.systemui.charging

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.ValueAnimator
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.util.MathUtils
import android.view.Display
import android.view.View
import android.view.WindowManager
import android.view.animation.PathInterpolator
import com.android.app.animation.Interpolators
import com.android.systemui.res.R
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class AXRippleView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    companion object {
        private const val DECODE_BITMAP_MAX_THREAD_POOL = 2
    }

    private val animator = ValueAnimator.ofInt(0, 40).apply {
        duration = 800L
        interpolator = Interpolators.LINEAR
    }

    private val darkOverlayAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 300L
        interpolator = PathInterpolator(0.4f, 0f, 0f, 1f)
    }

    private val darkOverlayReverseAnimator = ValueAnimator.ofFloat(1f, 0f).apply {
        duration = 800L
        interpolator = PathInterpolator(0.2f, 0f, 0f, 1f)
    }

    private val frameBounds = RectF()
    private val glarePaint = Paint()
    private var currentAlpha = 0f
    private var currentIndex = 0
    private var images = emptyArray<Bitmap?>()
    private var glare: Bitmap? = null
    private var activeFrameResIds: IntArray = IntArray(0)
    private var executorService: ExecutorService? = null
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager

    override fun onConfigurationChanged(newConfig: Configuration?) {
        super.onConfigurationChanged(newConfig)
    }

    fun preloadRes() {
        val ta = resources.obtainTypedArray(R.array.config_chargingAnimFrames)
        val frameCount = ta.length()
        activeFrameResIds = IntArray(frameCount) { ta.getResourceId(it, 0) }
        ta.recycle()

        animator.setIntValues(0, (frameCount - 1).coerceAtLeast(0))

        currentIndex = 0
        currentAlpha = 0f
        images = arrayOfNulls(frameCount)
        startLoadExecutor()

        val glareTa = resources.obtainTypedArray(R.array.config_chargingAnimGlare)
        val glareResId = if (glareTa.length() > 0) glareTa.getResourceId(0, 0) else 0
        glareTa.recycle()
        glare = if (glareResId != 0) BitmapFactory.decodeResource(resources, glareResId) else null
    }

    private fun releaseRes() {
        // Late decoder callbacks retain the previous array and cannot publish
        // into another run. RenderThread may still hold the last displayed frame.
        images.fill(null)
        images = emptyArray()
        glare = null
        executorService?.shutdownNow()
        executorService = null
    }

    private val ripple = AnimatorSet().apply {
        playSequentially(
            darkOverlayAnimator,
            AnimatorSet().apply { playTogether(animator, darkOverlayReverseAnimator) }
        )
    }

    init {
        animator.addUpdateListener {
            val next = it.animatedValue as Int
            for (index in currentIndex until next.coerceAtMost(images.size)) {
                images[index] = null
            }
            currentIndex = next
            invalidate()
        }
        val updateAlpha = ValueAnimator.AnimatorUpdateListener {
            currentAlpha = it.animatedValue as Float
            invalidate()
        }
        darkOverlayAnimator.addUpdateListener(updateAlpha)
        darkOverlayReverseAnimator.addUpdateListener(updateAlpha)
    }

    fun startRipple(onAnimationEnd: Runnable? = null) {
        if (ripple.isStarted) return

        ripple.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                animation.removeListener(this)
                releaseRes()
                onAnimationEnd?.run()
            }
        })
        ripple.start()
    }

    fun rippleInProgress(): Boolean = ripple.isStarted

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val min = MathUtils.min(width, height).toFloat()
        val max = MathUtils.max(width, height).toFloat()

        if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
            val display: Display? = windowManager.defaultDisplay
            canvas.rotate(-90f, min / 2, min / 2)
            display?.rotation?.takeIf { it == 3 }?.let {
                canvas.scale(1f, -1f, height / 2f, width / 2f)
            }
        }

        canvas.drawARGB((currentAlpha * (255 * 0.2f)).toInt(), 0, 0, 0)

        if (currentIndex < images.size) {
            images.getOrNull(currentIndex)?.let { bitmap ->
                if (!bitmap.isRecycled) {
                    val scale = min / bitmap.width
                    val destH = bitmap.height * scale
                    val destTop = (max - destH) / 2f
                    frameBounds.set(0f, destTop, min, destTop + destH)
                    canvas.drawBitmap(bitmap, null, frameBounds, null)
                }
            }
        }

        glare?.let { bmp ->
            glarePaint.alpha = (currentAlpha * 255).toInt()
            canvas.drawBitmap(bmp, (min - bmp.width) / 2, max - bmp.height / 2, glarePaint)
        }
    }

    private fun startLoadExecutor() {
        if (executorService != null) return
        executorService = Executors.newFixedThreadPool(DECODE_BITMAP_MAX_THREAD_POOL)
        activeFrameResIds.indices.forEach { i ->
            executorService?.execute(DecodeBitmapTask(images, resources, i, activeFrameResIds[i]))
        }
    }

    private inner class DecodeBitmapTask(
        private val frames: Array<Bitmap?>,
        private val resources: Resources,
        private val index: Int,
        private val resId: Int
    ) : Runnable {

        override fun run() {
            try {
                if (resId != 0) {
                    val frame = resources.openRawResource(resId).use { stream ->
                        BitmapFactory.decodeStream(stream)
                    } ?: return
                    context.mainExecutor.execute {
                        if (frames === images && index >= currentIndex) {
                            frames[index] = frame
                            if (index == currentIndex) invalidate()
                        }
                    }
                }
            } catch (e: Exception) {}
        }
    }
}
