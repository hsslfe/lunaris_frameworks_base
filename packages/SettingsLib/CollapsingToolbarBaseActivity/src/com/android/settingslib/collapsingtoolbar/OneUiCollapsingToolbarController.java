/*
 * Copyright (C) 2026 Lunaris OS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.settingslib.collapsingtoolbar;

import android.animation.StateListAnimator;
import android.content.ContentResolver;
import android.content.res.Resources;
import android.content.res.Configuration;
import android.content.res.TypedArray;
import android.database.ContentObserver;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;

import com.google.android.material.appbar.AppBarLayout;
import com.google.android.material.appbar.CollapsingToolbarLayout;

final class OneUiCollapsingToolbarController implements View.OnAttachStateChangeListener,
        View.OnLayoutChangeListener, AppBarLayout.OnOffsetChangedListener {
    private static final String SETTING = "oneui_collapsing_toolbar";
    private static final String HEIGHT_SETTING = "oneui_collapsing_toolbar_height_percent";
    private static final int DEFAULT_HEIGHT_PERCENT = 100;
    private static final int MIN_HEIGHT_PERCENT = 60;
    private static final int MAX_HEIGHT_PERCENT = 125;

    private final CollapsingToolbarLayout mToolbar;
    private final AppBarLayout mAppBar;
    private final ContentResolver mResolver;
    private final ContentObserver mObserver;
    private final int mOriginalHeight;
    private final int mOriginalExpandedGravity;
    private final int mOriginalCollapsedGravity;
    private final int mOriginalMarginStart;
    private final int mOriginalMarginTop;
    private final int mOriginalMarginEnd;
    private final int mOriginalMarginBottom;
    private final float mOriginalExpandedSize;
    private final float mOriginalCollapsedSize;
    private final int mOriginalMaxLines;
    private final int mOriginalCollapseMode;
    private final int mOriginalScrimTrigger;
    private final long mOriginalScrimDuration;
    private final Drawable mOriginalContentScrim;
    private final Drawable mOriginalAppBarBackground;
    private final float mOriginalElevation;
    private final StateListAnimator mOriginalStateListAnimator;
    private final boolean mOriginalLiftOnScroll;
    private final float mMaxElevation;

    private boolean mEnabled;
    private boolean mObserving;
    private int mHeightPercent = DEFAULT_HEIGHT_PERCENT;

    static void attach(CollapsingToolbarLayout toolbar, AppBarLayout appBar) {
        if (toolbar.getTag(R.id.settingslib_oneui_toolbar_controller) != null) {
            return;
        }
        OneUiCollapsingToolbarController controller =
                new OneUiCollapsingToolbarController(toolbar, appBar);
        toolbar.setTag(R.id.settingslib_oneui_toolbar_controller, controller);
        toolbar.addOnAttachStateChangeListener(controller);
        toolbar.addOnLayoutChangeListener(controller);
        if (toolbar.isAttachedToWindow()) {
            controller.onViewAttachedToWindow(toolbar);
        }
    }

    private OneUiCollapsingToolbarController(CollapsingToolbarLayout toolbar, AppBarLayout appBar) {
        mToolbar = toolbar;
        mAppBar = appBar;
        mResolver = toolbar.getContext().getContentResolver();
        mOriginalHeight = toolbar.getLayoutParams().height;
        mOriginalExpandedGravity = toolbar.getExpandedTitleGravity();
        mOriginalCollapsedGravity = toolbar.getCollapsedTitleGravity();
        mOriginalMarginStart = toolbar.getExpandedTitleMarginStart();
        mOriginalMarginTop = toolbar.getExpandedTitleMarginTop();
        mOriginalMarginEnd = toolbar.getExpandedTitleMarginEnd();
        mOriginalMarginBottom = toolbar.getExpandedTitleMarginBottom();
        mOriginalExpandedSize = toolbar.getExpandedTitleTextSize();
        mOriginalCollapsedSize = toolbar.getCollapsedTitleTextSize();
        mOriginalMaxLines = toolbar.getMaxLines();
        mOriginalCollapseMode = toolbar.getTitleCollapseMode();
        mOriginalScrimTrigger = toolbar.getScrimVisibleHeightTrigger();
        mOriginalScrimDuration = toolbar.getScrimAnimationDuration();
        mOriginalContentScrim = toolbar.getContentScrim();
        mOriginalAppBarBackground = appBar.getBackground();
        mOriginalElevation = appBar.getElevation();
        mOriginalStateListAnimator = appBar.getStateListAnimator();
        mOriginalLiftOnScroll = appBar.isLiftOnScroll();
        mMaxElevation = toolbar.getResources().getDimension(
                R.dimen.settingslib_oneui_max_elevation);
        mObserver = new ContentObserver(new Handler(Looper.getMainLooper())) {
            @Override
            public void onChange(boolean selfChange) {
                if (mObserving) {
                    updateStyle();
                }
            }
        };
    }

    @Override
    public void onViewAttachedToWindow(View view) {
        if (mObserving) {
            return;
        }
        mResolver.registerContentObserver(Settings.System.getUriFor(SETTING), false, mObserver);
        mResolver.registerContentObserver(Settings.System.getUriFor(HEIGHT_SETTING), false,
                mObserver);
        mObserving = true;
        updateStyle();
        if (mEnabled) {
            mAppBar.addOnOffsetChangedListener(this);
        }
    }

    @Override
    public void onViewDetachedFromWindow(View view) {
        if (mObserving) {
            mResolver.unregisterContentObserver(mObserver);
            mObserving = false;
        }
        mAppBar.removeOnOffsetChangedListener(this);
    }

    @Override
    public void onLayoutChange(View view, int left, int top, int right, int bottom,
            int oldLeft, int oldTop, int oldRight, int oldBottom) {
        if (!mEnabled) {
            return;
        }
        applyHeaderHeight();
    }

    private int getHeaderHeight() {
        final Resources resources = mToolbar.getResources();
        final int baseHeight = resources.getDimensionPixelSize(
                R.dimen.settingslib_oneui_toolbar_height);
        // Keep room for the pinned toolbar and at least one expanded title line.
        // The percentage scales the landscape resource as well as portrait.
        final float density = resources.getDisplayMetrics().density;
        final int minHeight = mToolbar.getMinimumHeight()
                + Math.round(Math.max(24f * density, resources.getDimension(
                        R.dimen.settingslib_oneui_expanded_title_size)));
        return Math.max(minHeight, Math.round(baseHeight * mHeightPercent / 100f));
    }

    private void applyHeaderHeight() {
        final int height = getHeaderHeight();
        final ViewGroup.LayoutParams params = mToolbar.getLayoutParams();
        if (mToolbar.getScrimVisibleHeightTrigger() != height) {
            mToolbar.setScrimVisibleHeightTrigger(height);
        }
        if (params.height != height) {
            params.height = height;
            mToolbar.setLayoutParams(params);
        }
    }

    private int resolveHeaderColor() {
        // Preserve the existing header/scrim color where available. An opaque
        // backing must remain behind the pinned title throughout a fling.
        if (mOriginalContentScrim instanceof ColorDrawable) {
            return ((ColorDrawable) mOriginalContentScrim).getColor() | 0xff000000;
        }
        final boolean night = (mToolbar.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        final TypedArray colors = mToolbar.getContext().obtainStyledAttributes(
                new int[] {android.R.attr.colorBackground});
        try {
            return colors.getColor(0, night ? Color.BLACK : Color.WHITE) | 0xff000000;
        } finally {
            colors.recycle();
        }
    }

    private void updateStyle() {
        final boolean enabled = Settings.System.getInt(mResolver, SETTING, 0) == 1;
        mHeightPercent = Math.max(MIN_HEIGHT_PERCENT, Math.min(MAX_HEIGHT_PERCENT,
                Settings.System.getInt(mResolver, HEIGHT_SETTING, DEFAULT_HEIGHT_PERCENT)));
        if (mEnabled == enabled) {
            if (enabled) applyHeaderHeight();
            return;
        }
        mEnabled = enabled;
        final Resources resources = mToolbar.getResources();
        final ViewGroup.LayoutParams params = mToolbar.getLayoutParams();
        if (enabled) {
            params.height = getHeaderHeight();
            final int margin = resources.getDimensionPixelSize(R.dimen.settingslib_oneui_title_margin);
            mToolbar.setExpandedTitleMargin(margin, margin, margin, margin);
            mToolbar.setExpandedTitleGravity(Gravity.CENTER);
            mToolbar.setCollapsedTitleGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            mToolbar.setExpandedTitleTextSize(
                    resources.getDimension(R.dimen.settingslib_oneui_expanded_title_size));
            mToolbar.setCollapsedTitleTextSize(
                    resources.getDimension(R.dimen.settingslib_oneui_collapsed_title_size));
            mToolbar.setMaxLines(3);
            mToolbar.setTitleCollapseMode(CollapsingToolbarLayout.TITLE_COLLAPSE_MODE_FADE);
            mToolbar.setScrimVisibleHeightTrigger(params.height);
            // The list can fling under the pinned toolbar in a single frame.
            // Never wait for an alpha animator to cover that region. Keep the
            // title's offset-driven fade independent of the opaque backing.
            final int headerColor = resolveHeaderColor();
            mAppBar.setBackground(new ColorDrawable(headerColor));
            mToolbar.setContentScrim(new ColorDrawable(headerColor));
            mToolbar.setScrimAnimationDuration(0L);
            mAppBar.setLiftOnScroll(false);
            mAppBar.setStateListAnimator(null);
            mAppBar.setElevation(0f);
            mAppBar.addOnOffsetChangedListener(this);
        } else {
            mAppBar.removeOnOffsetChangedListener(this);
            params.height = mOriginalHeight;
            mToolbar.setExpandedTitleMargin(mOriginalMarginStart, mOriginalMarginTop,
                    mOriginalMarginEnd, mOriginalMarginBottom);
            mToolbar.setExpandedTitleGravity(mOriginalExpandedGravity);
            mToolbar.setCollapsedTitleGravity(mOriginalCollapsedGravity);
            mToolbar.setExpandedTitleTextSize(mOriginalExpandedSize);
            mToolbar.setCollapsedTitleTextSize(mOriginalCollapsedSize);
            mToolbar.setMaxLines(mOriginalMaxLines);
            mToolbar.setTitleCollapseMode(mOriginalCollapseMode);
            mToolbar.setScrimVisibleHeightTrigger(mOriginalScrimTrigger);
            mToolbar.setScrimAnimationDuration(mOriginalScrimDuration);
            mToolbar.setContentScrim(mOriginalContentScrim);
            mAppBar.setBackground(mOriginalAppBarBackground);
            mAppBar.setLiftOnScroll(mOriginalLiftOnScroll);
            mAppBar.setElevation(mOriginalElevation);
            mAppBar.setStateListAnimator(mOriginalStateListAnimator);
        }
        mToolbar.setLayoutParams(params);
        mAppBar.setExpanded(enabled, false);
    }

    @Override
    public void onOffsetChanged(AppBarLayout appBar, int verticalOffset) {
        if (!mEnabled) {
            return;
        }
        final int scrollRange = appBar.getTotalScrollRange();
        final float fraction = scrollRange > 0
                ? Math.min(1f, Math.abs((float) verticalOffset) / scrollRange) : 0f;
        // The opaque header must be above its scrolling sibling as soon as
        // collapse begins, even when the configured shadow elevation is zero.
        final float elevation = fraction > 0f
                ? Math.max(1f, mMaxElevation * fraction) : 0f;
        if (appBar.getElevation() != elevation) appBar.setElevation(elevation);
    }
}
