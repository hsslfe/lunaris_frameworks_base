/*
 * Copyright (C) 2026 Lunaris AOSP
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.internal.widget;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.util.AttributeSet;
import android.util.LruCache;
import android.view.View;
import android.view.animation.LinearInterpolator;

import com.android.internal.R;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.DataInputStream;
import java.io.IOException;
import java.util.zip.InflaterInputStream;

/** Shared punch-hole artwork renderer for SystemUI and its settings preview. @hide */
public final class NotchStyleView extends View {
    public static final String KEY = "lunaris_notch_style";
    public static final int FIRST = 12, LAST = 64;
    private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint mHole = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF mFrame = new RectF();
    private final int[] mBlurOffset = new int[2];
    private final float[] mHsv = {0, .7f, 1};
    // Reuse frequently selected masks and recycled picker cells within a fixed byte budget.
    private static final LruCache<Integer, Bitmap> sMasks =
            new LruCache<Integer, Bitmap>(512 * 1024) {
                @Override protected int sizeOf(Integer key, Bitmap mask) {
                    return mask.getAllocationByteCount();
                }
            };
    private boolean mScreenOn = true;
    private Bitmap mMask, mGlow;
    private int mBlurRadius;
    private int mMaskKey, mTint, mEffect, mDuration, mOpacity, mGlowAlpha;
    private float mX, mY, mScaleX, mScaleY, mPhase, mAngle, mRadius = 8;
    private boolean mVisible, mPreview, mThumbnail, mEnabled;
    private ValueAnimator mAnimator;
    private LinearGradient mGradient;
    private final Matrix mMatrix = new Matrix();

    public NotchStyleView(Context context) { this(context, null); }

    public NotchStyleView(Context context, AttributeSet attrs) {
        super(context, attrs);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        setClickable(false);
        mPreview = attrs != null;
    }

    public static JSONObject parse(String raw) {
        try {
            if (raw != null) return new JSONObject(raw);
        } catch (JSONException ignored) { }
        return new JSONObject();
    }

    private static int limit(int n, int min, int max) {
        return Math.min(max, Math.max(min, n));
    }

    // Consecutive big-endian width, height, byte count, zlib-compressed alpha bytes.
    // Decode only the selected mask. The picker recycles the same view for each cell.
    private Bitmap loadMask(int style, RectF rim) throws IOException {
        try (DataInputStream in = new DataInputStream(getResources().openRawResource(
                R.raw.lunaris_notch_masks))) {
            for (int i = FIRST; i <= LAST; i++) {
                int w = in.readInt(), h = in.readInt(), length = in.readInt();
                if (i != style) {
                    if (in.skipBytes(length) != length) throw new IOException("Short mask");
                    continue;
                }
                byte[] alpha = new byte[w * h];
                try (DataInputStream pixels = new DataInputStream(new InflaterInputStream(in))) {
                    pixels.readFully(alpha);
                }
                int[] colors = new int[alpha.length];
                for (int j = 0; j < colors.length; j++) {
                    int x = j % w, y = j / w;
                    int src = j;
                    if (x >= 140 && mirrorRight(style)) src = y * w + (w - 1 - x);
                    if (keep(style, x, y)) colors[j] = (alpha[src] << 24) | 0xffffff;
                }
                if (rim != null && w == 280 && h == 96) clearCameraRim(colors, w, rim);
                return Bitmap.createBitmap(colors, w, h, Bitmap.Config.ARGB_8888).extractAlpha();
            }
        }
        throw new IOException("Missing notch style");
    }

    // The embedded camera rim varies by mask family. Coordinates are in the original
    // 280 x 96 artwork, before user scaling. Standalone and double rings stay intact.
    private static RectF cameraRim(int style) {
        switch (style) {
            case 12: case 24: case 33:
                return new RectF(117.5f, 23f, 164.5f, 77f);
            case 13: case 14: case 16: case 17: case 25:
            case 26: case 28: case 29: case 31: case 35:
                return new RectF(117.25f, 21.5f, 164.75f, 76.5f);
            case 32: case 34:
                return new RectF(118.25f, 23.25f, 163.75f, 74.75f);
            case 49: case 50: case 52:
                return new RectF(120f, 24.75f, 162f, 73.25f);
            case 53:
                return new RectF(120.5f, 26.5f, 161.5f, 73.5f);
            case 54: case 55: case 56: case 58: case 63: case 64:
                return new RectF(120.75f, 25.5f, 161.25f, 72.5f);
            case 59: case 62:
                return new RectF(119.5f, 25.5f, 160.5f, 74.5f);
            case 60: case 61:
                return new RectF(119f, 24f, 163f, 74f);
            default: return null;
        }
    }

    // Feather only the outer pixel of the rim. This runs once on a cache miss,
    // before glow extraction, so the removed ring cannot cast a shadow.
    private static void clearCameraRim(int[] colors, int width, RectF rim) {
        float rx = rim.width() / 2f, ry = rim.height() / 2f;
        for (int y = (int) rim.top - 1; y < rim.bottom + 1; y++) {
            float dy = (y + .5f - rim.centerY()) / ry;
            for (int x = (int) rim.left - 1; x < rim.right + 1; x++) {
                float dx = (x + .5f - rim.centerX()) / rx;
                float depth = .8f + (1f - dx * dx - dy * dy) * rx * .5f;
                if (depth <= 0f) continue;
                int index = y * width + x;
                int alpha = colors[index] >>> 24;
                colors[index] = depth >= 1f ? 0
                        : (Math.round(alpha * (1f - depth)) << 24) | 0xffffff;
            }
        }
    }

    // A stray white side panel overlaps the right half of these paired designs.
    private static boolean mirrorRight(int style) {
        switch (style) {
            case 18: case 19: case 22: case 36: case 37: case 38: case 41:
            case 42: case 43: case 45: case 59: case 62: return true;
            default: return false;
        }
    }

    // Remove baked-in status labels and edge fragments from the source artwork.
    private static boolean keep(int id, int x, int y) {
        switch (id) {
            case 20: case 21: return x < 272 - (96-y)/3;
            case 22: return y < 74 || x < 96 || x > 184;
            case 33: case 56: return x < 247;
            case 39: return (x > 91 && x < 188) || y < 31 || y > 64;
            case 43: return y < 68 || x < 85 || x > 198;
            case 44: return x > 22 && x < 258;
            case 46: return x > 20 && x < 260;
            case 50: return x > 31;
            case 49: case 53: return x > 27;
            case 51: return x > 84 && x < 208;
            case 52: return x > 28 && x < 237;
            case 54: return x > 24 && x < 252;
            case 55: return x > 36;
            case 60: case 64: return (x > 112 && x < 167) || y < 30 || y > 66;
            case 63: return x > 89 && x < 190;
            default: return true;
        }
    }

    public void setAnchor(float radiusDp, float rotation) {
        float radius = Math.max(4, Math.min(24, radiusDp));
        if (mRadius == radius && mAngle == rotation) return;
        mRadius = radius;
        mAngle = rotation;
        invalidate();
    }

    public void thumbnail(int style) {
        thumbnail(style, true);
    }

    public void thumbnail(int style, boolean showCameraRing) {
        mThumbnail = true;
        apply(new JSONObject(), style, Color.WHITE, showCameraRing);
    }

    public void apply(JSONObject config, int style, int iconTint) {
        apply(config, style, iconTint, config.optBoolean("camera_ring", true));
    }

    private void apply(JSONObject config, int style, int iconTint, boolean showCameraRing) {
        mEnabled = mThumbnail || config.optBoolean("enabled");
        style = limit(style, FIRST, LAST);
        RectF rim = showCameraRing ? null : cameraRim(style);
        int key = rim == null ? style : -style;
        if (mEnabled && key != mMaskKey) {
            try {
                mMask = sMasks.get(key);
                if (mMask == null) {
                    mMask = loadMask(style, rim);
                    mMask.setDensity(Bitmap.DENSITY_NONE);
                    sMasks.put(key, mMask);
                }
                mGlow = null;
                mMaskKey = key;
            } catch (IOException e) {
                mMask = null;
                mGlow = null;
                mMaskKey = 0;
            }
        }
        mX = limit(config.optInt("x"), -100, 100);
        mY = limit(config.optInt("y"), -30, 30);
        float scale = limit(config.optInt("size", 100), 25, 200) / 100f;
        boolean locked = config.optBoolean("lock", true);
        mScaleX = scale * (locked ? 1 : limit(config.optInt("width", 100), 50, 200) / 100f);
        mScaleY = scale * (locked ? 1 : limit(config.optInt("height", 100), 50, 200) / 100f);
        mOpacity = limit(config.optInt("opacity", 100), 0, 100) * 255 / 100;
        int mode = config.optInt("color");
        boolean night = getResources().getConfiguration().isNightModeActive();
        int accent = getContext().getColor(night ? android.R.color.system_accent1_200
                : android.R.color.system_accent1_600);
        mTint = mode == 1 ? iconTint : mode == 2 || mode == 3
                ? config.optInt(night && config.optBoolean("separate") ? "night" : "custom",
                        0xff65daca) : accent;
        mGradient = null;
        if (mMask != null) {
            int w = mMask.getWidth(), h = mMask.getHeight();
            if (mode == 3) {
                int dir = config.optInt("direction");
                mGradient = new LinearGradient(0, 0, dir == 1 ? 0 : w, dir == 0 ? 0 : h,
                        mTint, config.optInt("end", 0xff7faaff), Shader.TileMode.CLAMP);
            }
            if (config.optBoolean("glow")) {
                int radius = limit(config.optInt("radius", 8), 1, 24);
                if (mGlow == null || mBlurRadius != radius) {
                    mBlurRadius = radius;
                    Paint blur = new Paint();
                    blur.setMaskFilter(new BlurMaskFilter(radius, BlurMaskFilter.Blur.NORMAL));
                    mGlow = mMask.extractAlpha(blur, mBlurOffset);
                }
                mGlowAlpha = limit(config.optInt("intensity", 55), 0, 100);
            } else {
                mGlow = null;
            }
        }
        mEffect = limit(config.optInt("animation"), 0, 4);
        mDuration = 240000 / limit(config.optInt("speed", 100), 25, 300);
        if (mEffect == 3) {
            mGradient = new LinearGradient(0, 0, 80, 0, new int[]{mTint, Color.WHITE, mTint},
                    null, Shader.TileMode.CLAMP);
        }
        updateMotion();
        invalidate();
    }

    public int getArtworkWidth() {
        return surfaceSize(true);
    }

    public int getArtworkHeight() {
        return surfaceSize(false);
    }

    private int surfaceSize(boolean horizontal) {
        if (mMask == null) return 1;
        int extent = horizontal ? mMask.getWidth() : mMask.getHeight();
        if (mGlow != null) {
            int start = mBlurOffset[horizontal ? 0 : 1];
            int end = start + (horizontal ? mGlow.getWidth() : mGlow.getHeight());
            extent += 2 * Math.max(-start, end - extent);
        }
        float scale = horizontal ? mScaleX : mScaleY;
        float offset = Math.abs(horizontal ? mX : mY);
        float motion = mEffect == 4 ? 1.1f : 1f;
        float dp = extent * mRadius / 23f * scale * motion + 2 * offset;
        return 2 * (2 + (int) Math.ceil(dp * getResources().getDisplayMetrics().density / 2));
    }

    @Override public void onScreenStateChanged(int screenState) {
        super.onScreenStateChanged(screenState);
        mScreenOn = screenState == SCREEN_STATE_ON;
        updateMotion();
    }

    @Override public void onVisibilityAggregated(boolean visible) {
        super.onVisibilityAggregated(visible);
        mVisible = visible;
        updateMotion();
    }

    @Override protected void onDetachedFromWindow() {
        stopMotion();
        mVisible = false;
        mScreenOn = true;
        super.onDetachedFromWindow();
    }

    private void stopMotion() {
        if (mAnimator != null) mAnimator.cancel();
        mAnimator = null;
        mPhase = 0;
    }

    private static float heartbeatScale(float phase) {
        float peak = Math.min(Math.abs(phase - .15f), Math.abs(phase - .35f));
        return 1 + .1f * Math.max(0, 1 - peak * 11);
    }

    private void onMotionFrame(ValueAnimator animator) {
        float previous = mPhase;
        mPhase = animator.getAnimatedFraction();
        // Both beats have a long, completely still tail. Keep the animator's clock
        // (including duration scale), but only redraw when the artwork changes.
        if (mEffect == 4 && heartbeatScale(previous) == heartbeatScale(mPhase)) return;
        invalidate();
    }

    private void updateMotion() {
        if (!mEnabled || !mScreenOn || mMask == null || !isAttachedToWindow() || !mVisible || mEffect == 0
                || mOpacity == 0 || (mEffect == 3 && mTint == Color.WHITE)
                || !ValueAnimator.areAnimatorsEnabled()) {
            stopMotion();
            return;
        }
        if (mAnimator == null) {
            mAnimator = ValueAnimator.ofFloat(0, 1);
            mAnimator.setRepeatCount(ValueAnimator.INFINITE);
            mAnimator.setInterpolator(new LinearInterpolator());
            mAnimator.addUpdateListener(this::onMotionFrame);
            mAnimator.setDuration(mDuration);
            mAnimator.start();
        } else {
            mAnimator.setDuration(mDuration);
        }
    }

    @Override protected void onDraw(Canvas c) {
        float d = getResources().getDisplayMetrics().density;
        float cx = getWidth() / 2f, cy = getHeight() / 2f;
        float previewZoom = 1f;
        if (mPreview) {
            mFrame.set(d, d, getWidth() - d, getHeight() - d);
            mHole.setStyle(Paint.Style.FILL);
            mHole.setColor(0xff101114);
            c.drawRoundRect(mFrame, 26*d, 26*d, mHole);
            mHole.setStyle(Paint.Style.STROKE);
            mHole.setStrokeWidth(1.5f*d);
            mHole.setColor(0xff64676b);
            c.drawRoundRect(mFrame, 26*d, 26*d, mHole);
            // Fit decoration, glow and offsets as one unit around the simulated camera.
            previewZoom = Math.min(1.8f, Math.min(getWidth() * .92f / getArtworkWidth(),
                    getHeight() * .84f / getArtworkHeight()));
            c.save();
            c.scale(previewZoom, previewZoom, cx, cy);
        }
        if (mEnabled && mMask != null) {
            c.save();
            c.translate(cx, cy);
            c.rotate(mAngle);
            c.translate(mX*d, mY*d);
            float unit = mThumbnail ? Math.min(getWidth()*.86f / mMask.getWidth(),
                    getHeight()*.75f / mMask.getHeight()) : d * mRadius / 23f;
            float opacity = mOpacity;
            int tint = mTint;
            if (mEffect == 1) opacity *= .72f + .28f * (float)Math.cos(mPhase*2*Math.PI);
            if (mEffect == 2) {
                mHsv[0] = mPhase * 360;
                tint = Color.HSVToColor(mHsv);
            }
            if (mEffect == 3 && mGradient != null) {
                mMatrix.setTranslate((mMask.getWidth()+80)*mPhase-80, 0);
                mGradient.setLocalMatrix(mMatrix);
            }
            if (mEffect == 4) unit *= heartbeatScale(mPhase);
            c.scale(unit*mScaleX, unit*mScaleY);
            c.translate(-mMask.getWidth()/2f, -mMask.getHeight()/2f);
            mPaint.setColor(tint);
            mPaint.setShader(mEffect == 2 ? null : mGradient);
            if (mGlow != null && mGlowAlpha > 0) {
                mPaint.setAlpha((int)(opacity*mGlowAlpha/100f));
                c.drawBitmap(mGlow, mBlurOffset[0], mBlurOffset[1], mPaint);
            }
            mPaint.setAlpha((int)opacity);
            c.drawBitmap(mMask, 0, 0, mPaint);
            c.restore();
        }
        if (mPreview) {
            c.restore();
            // Match the artwork's preview zoom without moving the camera with the decoration.
            float radius = mRadius * d * previewZoom * 0.85f;
            mHole.setStyle(Paint.Style.FILL);
            mHole.setColor(0xff46484d);
            c.drawCircle(cx, cy, radius + d, mHole);
            mHole.setColor(Color.BLACK);
            c.drawCircle(cx, cy, radius, mHole);
        }
    }
}
