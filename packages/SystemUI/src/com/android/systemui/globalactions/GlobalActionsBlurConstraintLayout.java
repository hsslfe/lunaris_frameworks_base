/*
 * Copyright (C) 2025-2026 AxionOS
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
package com.android.systemui.globalactions;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.view.View;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.util.AttributeSet;

import com.android.axion.blur.AxBlurBackgroundRenderer;
import com.android.axion.blur.AxBlurColors;
import com.android.axion.blur.model.AxBackdropBlurSettingsSpec;
import com.android.systemui.common.ui.view.LaunchableConstraintLayout;

public class GlobalActionsBlurConstraintLayout extends LaunchableConstraintLayout {
    private final AxBlurBackgroundRenderer mBackdropBlur;

    public GlobalActionsBlurConstraintLayout(Context context, AttributeSet attrs) {
        super(context, attrs);
        mBackdropBlur = new AxBlurBackgroundRenderer(this, AxBackdropBlurSettingsSpec.powerMenu());
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        mBackdropBlur.onAttachedToWindow();
    }

    @Override
    protected void onDetachedFromWindow() {
        stopMenuMotion();
        mBackdropBlur.onDetachedFromWindow();
        super.onDetachedFromWindow();
    }

    @Override
    public void onVisibilityAggregated(boolean isVisible) {
        super.onVisibilityAggregated(isVisible);
        mBackdropBlur.onVisibilityAggregated(isVisible);
    }

    @Override
    protected boolean verifyDrawable(Drawable who) {
        return mBackdropBlur.verifyDrawable(who) || super.verifyDrawable(who);
    }

    private ValueAnimator mMenuMotion;
    private int mFromHeight;
    private float mProgress = 1f;
    private float mOriginX = .5f;
    private float mOriginY = .5f;
    private final Paint mRing = new Paint(Paint.ANTI_ALIAS_FLAG);

    void setRestartOrigin(View button) {
        if (getWidth() == 0 || getHeight() == 0) return;
        mOriginX = (button.getX() + button.getWidth() / 2f) / getWidth();
        mOriginY = (button.getY() + button.getHeight() / 2f) / getHeight();
    }

    void changeMenu(boolean animate) {
        stopMenuMotion();
        if (!animate || !isLaidOut() || getHeight() == 0) return;
        mFromHeight = getHeight();
        mRing.setShader(new RadialGradient(0, 0, 1f,
                new int[]{0x304d83ce, 0x304d83ce, 0x665990db, 0x005990db},
                new float[]{0f, .82f, .93f, 1f}, Shader.TileMode.CLAMP));
        mMenuMotion = ValueAnimator.ofFloat(0f, 1f);
        mMenuMotion.setDuration(360);
        mMenuMotion.setInterpolator(new android.view.animation.AccelerateDecelerateInterpolator());
        mMenuMotion.addUpdateListener(animation -> {
            mProgress = animation.getAnimatedFraction();
            requestLayout();
            invalidate();
        });
        mMenuMotion.start();
    }

    private void stopMenuMotion() {
        if (mMenuMotion == null) return;
        mMenuMotion.cancel();
        mMenuMotion.removeAllUpdateListeners();
        mMenuMotion = null;
        mRing.setShader(null);
        mProgress = 1f;
        requestLayout();
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        super.onMeasure(widthSpec, heightSpec);
        if (mProgress >= 1f || MeasureSpec.getMode(heightSpec) == MeasureSpec.EXACTLY) return;
        // Keep the real background and blur at the same radius, including on reversal.
        int height = Math.round(mFromHeight + (getMeasuredHeight() - mFromHeight) * mProgress);
        setMeasuredDimension(getMeasuredWidth(), resolveSize(height, heightSpec));
    }

    @Override
    protected void dispatchDraw(Canvas canvas) {
        if (mProgress >= 1f) {
            super.dispatchDraw(canvas);
            return;
        }
        int save = canvas.save();
        float radius = getResources().getDimension(
                com.android.systemui.res.R.dimen.global_actions_corner_radius);
        mClip.reset();
        mClip.addRoundRect(0, 0, getWidth(), getHeight(), radius, radius,
                android.graphics.Path.Direction.CW);
        canvas.clipPath(mClip);
        int ring = canvas.save();
        canvas.translate(getWidth() * mOriginX, getHeight() * mOriginY);
        float size = getWidth() * (.2f + 1.5f * mProgress);
        canvas.scale(size, size);
        mRing.setAlpha(Math.round(255 * (float) Math.sin(Math.PI * mProgress)));
        canvas.drawCircle(0, 0, 1f, mRing);
        canvas.restoreToCount(ring);
        super.dispatchDraw(canvas);
        canvas.restoreToCount(save);
    }

    private final android.graphics.Path mClip = new android.graphics.Path();

    @Override
    public void draw(Canvas canvas) {
        if (!isDrawingWithoutBackground() && mBackdropBlur.isTintOverrideEnabled()
                && mBackdropBlur.drawBackground(
                canvas,
                getBackground(),
                AxBlurColors.surfaceContainerTint(getContext()))) {
            drawWithoutBackground(canvas);
        } else {
            if (!mBackdropBlur.isTintOverrideEnabled()) {
                mBackdropBlur.drawBackground(canvas, getBackground(),
                        AxBlurColors.surfaceContainerTint(getContext()));
            }
            super.draw(canvas);
        }
    }
}
