/*
 * Copyright (C) 2019 The Android Open Source Project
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

package com.android.systemui.statusbar.window;

import static android.app.StatusBarManager.DISABLE_LAUNCHER_STATUS_BAR;
import static android.view.WindowInsets.Type.systemBars;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Insets;
import android.util.AttributeSet;
import android.view.Display;
import android.view.DisplayCutout;
import android.view.View;
import android.view.WindowInsets;
import android.view.animation.LinearInterpolator;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.android.systemui.Dependency;
import com.android.systemui.compose.ComposeInitializer;
import com.android.systemui.res.R;
import com.android.systemui.statusbar.CommandQueue;
import com.android.systemui.statusbar.core.StatusBarRootModernization;
import com.android.systemui.statusbar.data.repository.StatusBarConfigurationController;
import com.android.systemui.statusbar.notification.stack.MistDropStatusBar;

/**
 * Status bar view
 * We now extend WindowRootView so that we can host Compose views
 */
public class StatusBarWindowView extends FrameLayout implements CommandQueue.Callbacks {

    public static final String TAG = "PhoneStatusBarWindowView";
    public static final boolean DEBUG = false;

    private static final long LAUNCHER_FADE_DURATION_MS = 80;
    private final LinearInterpolator mLauncherFadeInterpolator = new LinearInterpolator();
    private boolean mLauncherContentHidden;
    private int mLauncherFadeGeneration;

    private int mLeftInset = 0;
    private int mRightInset = 0;
    private int mTopInset = 0;

    private float mTouchDownY = 0;

    @Nullable private StatusBarConfigurationController mConfigurationController;

    public StatusBarWindowView(Context context, AttributeSet attrs) {
        super(context, attrs);
        setClipChildren(false);
    }

    @Override
    public void onAttachedToWindow() {
        super.onAttachedToWindow();

        Dependency.get(CommandQueue.class).addCallback(this);
        if (StatusBarRootModernization.isEnabled()) {
            ComposeInitializer.INSTANCE.onAttachedToWindow(this);
        }
        if (getContext().getDisplayId() == Display.DEFAULT_DISPLAY) {
            MistDropStatusBar.attach(this);
        }
    }

    @Override
    public void onDetachedFromWindow() {
        Dependency.get(CommandQueue.class).removeCallback(this);
        ++mLauncherFadeGeneration;
        View content = requireViewById(R.id.status_bar_container);
        content.animate().cancel();
        content.setAlpha(1f);
        content.setVisibility(VISIBLE);
        mLauncherContentHidden = false;
        super.onDetachedFromWindow();

        if (StatusBarRootModernization.isEnabled()) {
            ComposeInitializer.INSTANCE.onDetachedFromWindow(this);
        }
        MistDropStatusBar.detach(this);
    }

    @Override
    public void disable(int displayId, int state1, int state2, boolean animate) {
        if (displayId != getContext().getDisplayId()) return;
        boolean hidden = (state1 & DISABLE_LAUNCHER_STATUS_BAR) != 0;
        if (hidden == mLauncherContentHidden) return;
        mLauncherContentHidden = hidden;
        final int generation = ++mLauncherFadeGeneration;

        // Only fade the bar contents. The window continues to provide its normal insets.
        View content = requireViewById(R.id.status_bar_container);
        content.animate().cancel();
        float alpha = hidden ? 0f : 1f;
        if (!animate || !isLaidOut()) {
            content.setAlpha(alpha);
            content.setVisibility(hidden ? INVISIBLE : VISIBLE);
            return;
        }
        content.setVisibility(VISIBLE);
        long duration = Math.round(LAUNCHER_FADE_DURATION_MS * Math.abs(alpha - content.getAlpha()));
        content.animate().alpha(alpha).setStartDelay(0).setDuration(duration)
                .setInterpolator(mLauncherFadeInterpolator)
                .withEndAction(() -> {
                    if (generation == mLauncherFadeGeneration && hidden) {
                        content.setVisibility(INVISIBLE);
                    }
                }).start();
    }

    /**
     * Sets the {@link StatusBarConfigurationController} that is associated with the display that
     * this view is attached to.
     */
    public void setStatusBarConfigurationController(
            @NonNull StatusBarConfigurationController configurationController) {
        mConfigurationController = configurationController;
    }

    @Override
    protected void onConfigurationChanged(Configuration newConfig) {
        StatusBarConfigurationController configurationController = mConfigurationController;
        if (configurationController != null) {
            configurationController.onConfigurationChanged(newConfig);
        }
    }

    @Override
    public WindowInsets onApplyWindowInsets(WindowInsets windowInsets) {
        final Insets insets = windowInsets.getInsetsIgnoringVisibility(systemBars());
        mLeftInset = insets.left;
        mRightInset = insets.right;
        mTopInset = 0;
        DisplayCutout displayCutout = getRootWindowInsets().getDisplayCutout();
        if (displayCutout != null) {
            mTopInset = displayCutout.getWaterfallInsets().top;
        }
        applyMargins();
        return windowInsets;
    }

    private void applyMargins() {
        final int count = getChildCount();
        for (int i = 0; i < count; i++) {
            View child = getChildAt(i);
            if (child.getLayoutParams() instanceof FrameLayout.LayoutParams) {
                FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) child.getLayoutParams();
                if (lp.rightMargin != mRightInset || lp.leftMargin != mLeftInset
                        || lp.topMargin != mTopInset) {
                    lp.rightMargin = mRightInset;
                    lp.leftMargin = mLeftInset;
                    lp.topMargin = mTopInset;
                    child.requestLayout();
                }
            }
        }
    }
}
