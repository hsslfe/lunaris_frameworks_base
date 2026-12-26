/*
 * Copyright (C) 2014 The Android Open Source Project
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
 * limitations under the License
 */

package com.android.systemui.statusbar.phone;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.AnimatorSet;
import android.animation.ObjectAnimator;
import android.content.Context;
import android.graphics.drawable.AnimatedVectorDrawable;
import android.graphics.drawable.Drawable;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.view.View;

import androidx.annotation.StyleRes;
import androidx.core.graphics.ColorUtils;

import com.android.app.animation.Interpolators;
import com.android.internal.annotations.VisibleForTesting;
import com.android.systemui.Flags;
import com.android.systemui.keyguard.KeyguardIndication;
import com.android.systemui.res.R;
import com.android.systemui.shared.shadow.DoubleShadowTextView;

/**
 * A view to show hints on Keyguard ("Swipe up to unlock", "Tap again to open").
 */
public class KeyguardIndicationTextView extends DoubleShadowTextView {
    private boolean mNowBarPill;
    private com.android.axion.blur.AxBlurBackgroundRenderer mPillBlur;
    private final android.graphics.drawable.GradientDrawable mPillSurface =
            new android.graphics.drawable.GradientDrawable();

    private void updatePillRenderer() {
        if (mNowBarPill && isAttachedToWindow() && getVisibility() == VISIBLE && length() > 0) {
            if (mPillBlur == null) {
                mPillBlur = new com.android.axion.blur.AxBlurBackgroundRenderer(this);
                mPillBlur.onAttachedToWindow();
            }
        } else {
            releasePillRenderer();
        }
    }

    private void releasePillRenderer() {
        if (mPillBlur != null) {
            mPillBlur.onDetachedFromWindow();
            mPillBlur = null;
        }
    }

    @Override protected void onDetachedFromWindow() {
        releasePillRenderer();
        super.onDetachedFromWindow();
    }

    @Override public void onVisibilityAggregated(boolean visible) {
        super.onVisibilityAggregated(visible);
        if (!visible) releasePillRenderer();
        else updatePillRenderer();
    }

    @Override protected boolean verifyDrawable(android.graphics.drawable.Drawable who) {
        return (mPillBlur != null && mPillBlur.verifyDrawable(who)) || super.verifyDrawable(who);
    }

    private final android.graphics.Paint mPillPaint =
            new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);

    public void setNowBarPill(boolean enabled) {
        if (mNowBarPill == enabled) return;
        mNowBarPill = enabled;
        updatePillRenderer();
        invalidate();
    }

    @Override
    protected void onTextChanged(CharSequence text, int start, int before, int count) {
        super.onTextChanged(text, start, before, count);
        if (mNowBarPill) updatePillRenderer();
    }

    @Override
    public void draw(android.graphics.Canvas canvas) {
        // Keep the native indication queue, accessibility and biometric actions intact.
        final android.text.Layout layout = getLayout();
        if (mNowBarPill && getBackground() == null && layout != null && length() > 0) {
            final float dp = getResources().getDisplayMetrics().density;
            float width = 0;
            for (int line = 0; line < layout.getLineCount(); line++) {
                width = Math.max(width, layout.getLineWidth(line));
            }
            float x = getWidth() * .5f;
            float y = getHeight() * .5f;
            float w = Math.min(x - dp, Math.max(36 * dp, width * .5f + 16 * dp));
            float h = Math.min(y - dp, Math.max(18 * dp, layout.getHeight() * .5f + 4 * dp));
            boolean lightText = android.graphics.Color.luminance(getCurrentTextColor()) > .5f;
            int tint = com.android.axion.blur.AxBlurColors.surfaceLightTint(getContext());
            mPillSurface.setBounds(Math.round(x - w), Math.round(y - h),
                    Math.round(x + w), Math.round(y + h));
            mPillSurface.setCornerRadius(h);
            if (mPillBlur == null
                    || !mPillBlur.drawBackgroundWithOverlayColor(canvas, mPillSurface, tint)) {
                mPillPaint.setStyle(android.graphics.Paint.Style.FILL);
                mPillPaint.setColor((tint & 0x00ffffff) | 0xcc000000);
                canvas.drawRoundRect(x - w, y - h, x + w, y + h, h, h, mPillPaint);
            }
            mPillPaint.setStyle(android.graphics.Paint.Style.STROKE);
            mPillPaint.setStrokeWidth(.3f * dp);
            mPillPaint.setColor(lightText ? 0x4DFFFFFF : 0x4D000000);
            canvas.drawRoundRect(x - w, y - h, x + w, y + h, h, h, mPillPaint);
        }
        super.draw(canvas);
    }

    // Minimum luminance for texts to receive shadows.
    private static final float MIN_TEXT_SHADOW_LUMINANCE = 0.5f;
    public static final long Y_IN_DURATION = 600L;

    @StyleRes
    private static int sStyleId = R.style.TextAppearance_Keyguard_BottomArea;
    @StyleRes
    private static int sStyleWithDoubleShadowTextId =
            R.style.TextAppearance_Keyguard_BottomArea_DoubleShadow;
    @StyleRes
    private static int sButtonStyleId = R.style.TextAppearance_Keyguard_BottomArea_Button;

    private boolean mAnimationsEnabled = true;
    private boolean mSuppressVisibility = false;
    private CharSequence mMessage;
    private KeyguardIndication mKeyguardIndicationInfo;

    private Animator mLastAnimator;
    private Runnable mIndicationChangeListener;

    /** Observe a selected indication before its first animated text frame. */
    public void setIndicationChangeListener(Runnable listener) {
        mIndicationChangeListener = listener;
    }

    private void notifyIndicationChange() {
        if (mIndicationChangeListener != null) mIndicationChangeListener.run();
    }

    public void setSuppressVisibility(boolean suppress) {
        mSuppressVisibility = suppress;
        if (suppress) {
            super.setVisibility(View.INVISIBLE);
        }
    }

    @Override
    public void setVisibility(int visibility) {
        int previous = getVisibility();
        super.setVisibility(mSuppressVisibility && visibility == View.VISIBLE
                ? View.INVISIBLE : visibility);
        if (previous != getVisibility()) notifyIndicationChange();
    }
    public KeyguardIndicationTextView(Context context) {
        super(context);
    }

    public KeyguardIndicationTextView(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    public KeyguardIndicationTextView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
    }

    public KeyguardIndicationTextView(Context context, AttributeSet attrs, int defStyleAttr,
            int defStyleRes) {
        super(context, attrs, defStyleAttr, defStyleRes);
    }

    /**
     * Clears message queue and currently shown message.
     */
    public void clearMessages() {
        if (mLastAnimator != null) {
            mLastAnimator.cancel();
        }
        mMessage = "";
        setText("");
        clearBackgroundAndIcon();
        notifyIndicationChange();
    }

    /**
     * Changes the text with an animation.
     */
    public void switchIndication(int textResId) {
        switchIndication(getResources().getText(textResId), null);
    }

    /**
     * Changes the text with an animation.
     *
     * @param indication The text to show.
     */
    public void switchIndication(KeyguardIndication indication) {
        switchIndication(indication == null ? null : indication.getMessage(), indication);
    }

    public void switchIndication(KeyguardIndication indication, boolean animate) {
        switchIndication(indication == null ? null : indication.getMessage(), indication,
            animate, null);
    }

    /**
     * Changes the text with an animation.
     */
    public void switchIndication(CharSequence text, KeyguardIndication indication) {
        switchIndication(text, indication, true, null);
    }

    /**
     * Updates the text with an optional animation.
     *
     * @param text The text to show.
     * @param indication optional display information for the text
     * @param animate whether to animate this indication in - we may not want this on AOD
     * @param onAnimationEndCallback runnable called after this indication is animated in
     */
    public void switchIndication(CharSequence text, KeyguardIndication indication,
            boolean animate, Runnable onAnimationEndCallback) {
        mMessage = text;
        mKeyguardIndicationInfo = indication;
        notifyIndicationChange();

        if (animate) {
            final boolean hasIcon = indication != null && indication.getIcon() != null;
            AnimatorSet animator = new AnimatorSet();
            // Make sure each animation is visible for a minimum amount of time, while not worrying
            // about fading in blank text
            if (!TextUtils.isEmpty(mMessage) || hasIcon) {
                Animator inAnimator = getInAnimator();
                inAnimator.addListener(new AnimatorListenerAdapter() {
                    @Override
                    public void onAnimationEnd(Animator animation) {
                        super.onAnimationEnd(animation);
                        if (onAnimationEndCallback != null) {
                            onAnimationEndCallback.run();
                        }
                    }
                });
                animator.playSequentially(getOutAnimator(), inAnimator);
            } else {
                Animator outAnimator = getOutAnimator();
                outAnimator.addListener(new AnimatorListenerAdapter() {
                    @Override
                    public void onAnimationEnd(Animator animation) {
                        super.onAnimationEnd(animation);
                        if (onAnimationEndCallback != null) {
                            onAnimationEndCallback.run();
                        }
                    }
                });
                animator.play(outAnimator);
            }

            if (mLastAnimator != null) {
                mLastAnimator.cancel();
            }
            mLastAnimator = animator;
            animator.start();
        } else {
            if (mLastAnimator != null) {
                mLastAnimator.cancel();
                mLastAnimator = null;
            }
            setAlpha(1f);
            setTranslationY(0f);
            setNextIndication();
            if (onAnimationEndCallback != null) {
                onAnimationEndCallback.run();
            }
        }
    }

    /**
     * Get the message that should be shown after the previous text animates out.
     */
    public CharSequence getMessage() {
        return mMessage;
    }

    private AnimatorSet getOutAnimator() {
        AnimatorSet animatorSet = new AnimatorSet();
        Animator fadeOut = ObjectAnimator.ofFloat(this, View.ALPHA, 0f);
        fadeOut.setDuration(getFadeOutDuration());
        fadeOut.setInterpolator(Interpolators.FAST_OUT_LINEAR_IN);
        fadeOut.addListener(new AnimatorListenerAdapter() {
            private boolean mCancelled = false;
            @Override
            public void onAnimationEnd(Animator animator) {
                super.onAnimationEnd(animator);
                if (!mCancelled) {
                    setNextIndication();
                }
            }

            @Override
            public void onAnimationCancel(Animator animator) {
                super.onAnimationCancel(animator);
                mCancelled = true;
                setAlpha(0);
            }
        });

        Animator yTranslate =
                ObjectAnimator.ofFloat(this, View.TRANSLATION_Y, 0, -getYTranslationPixels());
        yTranslate.setDuration(getFadeOutDuration());
        animatorSet.playTogether(fadeOut, yTranslate);

        return animatorSet;
    }

    private void setNextIndication() {
        boolean forceAssertiveAccessibilityLiveRegion = false;
        if (mKeyguardIndicationInfo != null) {
            // First, update the style.
            // If a background is set on the text, we don't want shadow on the text
            if (mKeyguardIndicationInfo.getBackground() != null) {
                setTextAppearance(sButtonStyleId);
            } else {
                // If text is transparent or dark color, don't draw any shadow
                if (Flags.indicationTextA11yFix() && ColorUtils.calculateLuminance(
                        mKeyguardIndicationInfo.getTextColor().getDefaultColor())
                        > MIN_TEXT_SHADOW_LUMINANCE) {
                    setTextAppearance(sStyleWithDoubleShadowTextId);
                } else {
                    setTextAppearance(sStyleId);
                }
            }
            setBackground(mKeyguardIndicationInfo.getBackground());
            setTextColor(mKeyguardIndicationInfo.getTextColor());
            setOnClickListener(mKeyguardIndicationInfo.getClickListener());
            setClickable(mKeyguardIndicationInfo.getClickListener() != null);
            final Drawable icon = mKeyguardIndicationInfo.getIcon();
            if (icon != null) {
                icon.setTint(getCurrentTextColor());
                if (icon instanceof AnimatedVectorDrawable) {
                    ((AnimatedVectorDrawable) icon).start();
                }
            }
            setCompoundDrawablesRelativeWithIntrinsicBounds(icon, null, null, null);
            forceAssertiveAccessibilityLiveRegion =
                mKeyguardIndicationInfo.getForceAssertiveAccessibilityLiveRegion();
        } else {
            // null mKeyguardIndicationInfo indicates a hideIndication call or INDICATION_TYPE_NONE
            // being used. When this happens, upstream currently only removes the text via the
            // setText(mMessage) call below (mMessage will be null whenever mKeyguardIndicationInfo
            // is null), but they don't remove the background.
            clearBackgroundAndIcon();
        }
        if (!forceAssertiveAccessibilityLiveRegion) {
            setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_NONE);
        }
        setText(mMessage);
        if (forceAssertiveAccessibilityLiveRegion) {
            setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_ASSERTIVE);
        }
    }

    private void clearBackgroundAndIcon() {
        // setNextIndication will set everything again on a new mKeyguardIndicationInfo, so it
        // should be fine to do this. Note that AOSP doesn't use an icon anywhere yet
        setBackground(null);
        setOnClickListener(null);
        setClickable(false);
        setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, null, null);
    }

    private AnimatorSet getInAnimator() {
        AnimatorSet animatorSet = new AnimatorSet();
        ObjectAnimator fadeIn = ObjectAnimator.ofFloat(this, View.ALPHA, 1f);
        fadeIn.setStartDelay(getFadeInDelay());
        fadeIn.setDuration(getFadeInDuration());
        fadeIn.setInterpolator(Interpolators.LINEAR_OUT_SLOW_IN);

        Animator yTranslate =
                ObjectAnimator.ofFloat(this, View.TRANSLATION_Y, getYTranslationPixels(), 0);
        yTranslate.setDuration(getYInDuration());
        yTranslate.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationCancel(Animator animation) {
                super.onAnimationCancel(animation);
                setTranslationY(0);
                setAlpha(1f);
            }
        });
        animatorSet.playTogether(yTranslate, fadeIn);

        return animatorSet;
    }

    @VisibleForTesting
    public void setAnimationsEnabled(boolean enabled) {
        mAnimationsEnabled = enabled;
    }

    private long getFadeInDelay() {
        if (!mAnimationsEnabled) return 0L;
        return 150L;
    }

    private long getFadeInDuration() {
        if (!mAnimationsEnabled) return 0L;
        return 317L;
    }

    private long getYInDuration() {
        if (!mAnimationsEnabled) return 0L;
        return Y_IN_DURATION;
    }

    private long getFadeOutDuration() {
        if (!mAnimationsEnabled) return 0L;
        return 167L;
    }

    private int getYTranslationPixels() {
        return mContext.getResources().getDimensionPixelSize(
                com.android.systemui.res.R.dimen.keyguard_indication_y_translation);
    }
}
