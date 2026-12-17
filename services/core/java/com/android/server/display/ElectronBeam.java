/*
 * Copyright (C) 2012 The Android Open Source Project
 * Copyright (C) 2018 The Dirty Unicorns Project
 * Copyright (C) 2022 The Potato Open Sauce Project
 * Copyright (C) 2026 crDroid Android Project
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

package com.android.server.display;

import static com.android.internal.policy.TransitionAnimation.hasProtectedContent;

import android.app.ActivityManagerInternal;
import android.content.Context;
import android.content.res.Resources;
import android.graphics.BLASTBufferQueue;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.SurfaceTexture;
import android.hardware.display.DisplayManagerInternal;
import android.hardware.display.DisplayManagerInternal.DisplayTransactionListener;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.os.UserHandle;
import android.util.Slog;
import android.view.Display;
import android.view.DisplayInfo;
import android.view.Surface;
import android.view.Surface.OutOfResourcesException;
import android.view.SurfaceControl;
import android.view.SurfaceControl.Transaction;
import android.window.ScreenCaptureInternal;

import com.android.internal.annotations.VisibleForTesting;
import com.android.internal.lunaris.ScreenOffRenderer;
import com.android.server.LocalServices;
import com.android.server.display.utils.DebugUtils;
import com.android.server.policy.WindowManagerPolicy;

import java.io.PrintWriter;

/**
 * <p>
 * Animates a screen transition from on to off by applying an effect to a screenshot:
 * a CRT-style ("electron beam") collapse, scale-down, iris close, desaturate-then-fade,
 * shutter close or power-button black hole suction.
 * </p><p>
 * This is the classic KitKat ElectronBeam effect, ported to the same surface and EGL
 * plumbing as {@link ColorFade}: a container layer with a BLAST child for GL rendering,
 * a color layer for {@link #MODE_FADE}, and OpenGL ES 2.0 shaders instead of the
 * fixed-function GLES 1.x pipeline (which is not available on ANGLE-backed devices
 * and cannot be combined with protected contexts on most drivers).
 * </p><p>
 * This component must only be created or accessed by the {@link Looper} thread
 * that belongs to the {@link DisplayPowerController}.
 * </p>
 */
final class ElectronBeam implements ScreenStateAnimator {
    private static final String TAG = "ElectronBeam";

    // To enable these logs, run:
    // 'adb shell setprop persist.log.tag.ElectronBeam DEBUG && adb reboot'
    private static final boolean DEBUG = DebugUtils.isDebuggable(TAG);

    // The layer for the electron beam surface.
    // This is currently hardcoded to be one layer above the boot animation.
    private static final int ELECTRON_BEAM_LAYER = WindowManagerPolicy.COLOR_FADE_LAYER;

    // The number of frames to draw when preparing the animation so that it will
    // be ready to run smoothly.  We use 3 frames because we are triple-buffered.
    private static final int DEJANK_FRAMES = 3;

    private static final int EGL_GL_COLORSPACE_KHR = 0x309D;
    private static final int EGL_GL_COLORSPACE_DISPLAY_P3_PASSTHROUGH_EXT = 0x3490;
    private static final int EGL_PROTECTED_CONTENT_EXT = 0x32C0;

    // MODE_BLACKHOLE: fallback vertical position of the physical power button from the
    // natural top edge when SystemUI's device dimen is unavailable.
    private static final float DEFAULT_POWER_BUTTON_Y_FRACTION = 0.38f;

    private static final int DEFAULT_ACCENT_COLOR = 0xFFFF6E40;
    private final int mDisplayId;

    // Set to true when the animation context has been fully prepared.
    private boolean mPrepared;
    private boolean mCreatedResources;
    private int mMode;

    private final DisplayManagerInternal mDisplayManagerInternal;
    private int mDisplayLayerStack; // layer stack associated with primary display
    private int mDisplayWidth;      // real width, not rotated
    private int mDisplayHeight;     // real height, not rotated
    // True when the display is rotated by 90/270 degrees, so the "user vertical" axis
    // is the natural horizontal one. Keeps the CRT line horizontal from the user's view.
    private boolean mSwapAxes;
    private SurfaceControl mSurfaceControl;
    private Surface mSurface;
    private SurfaceControl mBLASTSurfaceControl;
    private BLASTBufferQueue mBLASTBufferQueue;
    private NaturalSurfaceLayout mSurfaceLayout;
    private EGLDisplay mEglDisplay;
    private EGLConfig mEglConfig;
    private EGLContext mEglContext;
    private EGLSurface mEglSurface;
    private boolean mSurfaceVisible;
    private float mSurfaceAlpha;
    private boolean mLastWasWideColor;
    private boolean mLastWasProtectedContent;

    // Texture names.  We only use one texture, which contains the screenshot.
    private final int[] mTexNames = new int[1];
    private boolean mTexNamesGenerated;
    private final float[] mTexMatrix = new float[16];

    // Cached physical power button Y in natural OpenGL surface coordinates (bottom-up).
    private float mPowerButtonY = -1f;
    private int mCachedPowerButtonDisplayHeight = -1;

    private int mAccentColor = DEFAULT_ACCENT_COLOR;
    private ScreenOffRenderer mRenderer;
    private int mRotation;

    private final Transaction mTransaction = new Transaction();

    public ElectronBeam(int displayId) {
        this(displayId, LocalServices.getService(DisplayManagerInternal.class));
    }

    @VisibleForTesting
    ElectronBeam(int displayId, DisplayManagerInternal displayManagerInternal) {
        mDisplayId = displayId;
        mDisplayManagerInternal = displayManagerInternal;
    }

    /**
     * Warms up the electron beam in preparation for turning on or off.
     * This method prepares a GL context, and captures a screen shot.
     *
     * @param mode The desired mode for the upcoming animation.
     * @return True if the electron beam is ready, false if it is uncontrollable.
     */
    @Override
    public boolean prepare(Context context, int mode) {
        if (DEBUG) {
            Slog.d(TAG, "prepare: mode=" + mode);
        }

        mMode = mode;

        DisplayInfo displayInfo = mDisplayManagerInternal.getDisplayInfo(mDisplayId);
        if (displayInfo == null) {
            // displayInfo can be null if the associated display has been removed. There
            // is a delay between the display being removed and ElectronBeam being dismissed.
            return false;
        }

        // Get the display size and layer stack.
        // This is not expected to change while the electron beam surface is showing.
        mDisplayLayerStack = displayInfo.layerStack;
        mDisplayWidth = displayInfo.getNaturalWidth();
        mDisplayHeight = displayInfo.getNaturalHeight();
        mSwapAxes = displayInfo.rotation == Surface.ROTATION_90
                || displayInfo.rotation == Surface.ROTATION_270;
        if (mMode >= MODE_BLACKHOLE) {
            resolvePowerButtonY(context, displayInfo);
        }
        if (mMode >= MODE_BURN && mMode != MODE_PARTICLE && mMode != MODE_THERMAL) {
            mAccentColor = resolveAccentColor(context);
        }

        final boolean isWideColor = displayInfo.colorMode == Display.COLOR_MODE_DISPLAY_P3;
        // Set mPrepared here so if initialization fails, resources can be cleaned up.
        mPrepared = true;

        final ScreenCaptureInternal.ScreenshotHardwareBuffer hardwareBuffer = captureScreen();
        if (hardwareBuffer == null) {
            dismiss();
            return false;
        }

        final boolean isProtected = hasProtectedContent(hardwareBuffer.getHardwareBuffer());
        if (!createSurfaceControl(hardwareBuffer.containsSecureLayers())) {
            dismiss();
            return false;
        }

        // A surface left over from a previous MODE_FADE transition is a colour layer with
        // no BLAST child, so it cannot host GL rendering. Rather than tearing down the black
        // cover (which could leak a frame of content), degrade this transition to a fade.
        if (mMode != MODE_FADE && mBLASTSurfaceControl == null) {
            Slog.w(TAG, "Existing surface is a color layer, falling back to MODE_FADE");
            mMode = MODE_FADE;
        }

        // MODE_FADE use ColorLayer to implement.
        if (mMode == MODE_FADE) {
            return true;
        }

        // Don't stack GL objects if a previous GL transition was never dismissed.
        if (mCreatedResources) {
            dismissResources();
        }

        if (!(createEglContext(isProtected) && createEglSurface(isProtected, isWideColor)
                && setScreenshotTextureAndSetViewport(hardwareBuffer, displayInfo.rotation))) {
            dismiss();
            return false;
        }

        // Init GL
        if (!attachEglContext()) {
            dismiss();
            return false;
        }
        boolean glOk;
        try {
            mRenderer = new ScreenOffRenderer(true);
            glOk = mRenderer.prepare(context, mMode, mDisplayWidth, mDisplayHeight, mRotation,
                    mTexNames[0], mTexMatrix, mPowerButtonY, mAccentColor);
        } finally {
            detachEglContext();
        }
        if (!glOk) {
            dismiss();
            return false;
        }

        // Done.
        mCreatedResources = true;
        mLastWasProtectedContent = isProtected;
        mLastWasWideColor = isWideColor;

        // Dejanking optimization.
        // Some GL drivers can introduce a lot of lag in the first few frames as they
        // initialize their state and allocate graphics buffers for rendering.
        // Work around this problem by rendering the first frame of the animation a few
        // times.  The rest of the animation should run smoothly thereafter.
        // The frames we draw here aren't visible because we are essentially just
        // painting the screenshot as-is.
        // Every GL mode except MODE_WARM_UP is a screen-off effect whose first frame
        // (level 1.0) is the unmodified screenshot.
        if (mMode != MODE_WARM_UP) {
            for (int i = 0; i < DEJANK_FRAMES; i++) {
                draw(1.0f);
            }
        }
        return true;
    }

    /**
     * Dismisses the electron beam animation resources.
     *
     * This function destroys the GL resources and the EGL surface created for the
     * animation but does not clean up the surface (the black cover stays on screen).
     */
    @Override
    public void dismissResources() {
        if (DEBUG) {
            Slog.d(TAG, "dismissResources");
        }

        // Also handles partially-initialised state from a failed prepare(): the EGL
        // surface must never outlive the BLAST Surface it was created on.
        if (mEglSurface != null) {
            if (attachEglContext()) {
                try {
                    destroyScreenshotTexture();
                    if (mRenderer != null) mRenderer.release();
                } finally {
                    detachEglContext();
                }
            }
            destroyEglSurface();
        }
        // Anything we could not delete is owned by the context and goes away with it.
        mTexNamesGenerated = false;
        mRenderer = null;
        mCreatedResources = false;
    }

    /**
     * Dismisses the electron beam animation surface and cleans up.
     *
     * To prevent stray photons from leaking out after the electron beam has been
     * turned off, it is a good idea to defer dismissing the animation until the
     * electron beam has been turned back on fully.
     */
    @Override
    public void dismiss() {
        if (DEBUG) {
            Slog.d(TAG, "dismiss");
        }

        if (mPrepared) {
            dismissResources();
            destroySurface();
            mPrepared = false;
        }
    }

    /**
     * Destroys electron beam animation and its resources, including the EGL context.
     *
     * This method should be called when the electron beam is no longer in use; i.e. when
     * the {@link #mDisplayId display} has been removed or the animator was replaced.
     */
    @Override
    public void destroy() {
        if (DEBUG) {
            Slog.d(TAG, "destroy");
        }
        dismiss();
        dismissResources();
        destroyEglContext();
    }

    /**
     * Draws an animation frame showing the electron beam activated at the
     * specified level.
     *
     * @param level The electron beam level. 1.0 is fully on, 0.0 is fully off.
     * @return True if successful.
     */
    @Override
    public boolean draw(float level) {
        if (DEBUG) {
            Slog.d(TAG, "drawFrame: level=" + level);
        }

        if (!mPrepared) {
            return false;
        }

        if (mMode == MODE_FADE) {
            return showSurface(1.0f - level);
        }

        if (!attachEglContext()) {
            return false;
        }
        try {
            if (mRenderer == null || !mRenderer.draw(level)) {
                return false;
            }
            EGL14.eglSwapBuffers(mEglDisplay, mEglSurface);
        } finally {
            detachEglContext();
        }
        return showSurface(1.0f);
    }

    private int resolveAccentColor(Context context) {
        if (context == null) {
            return DEFAULT_ACCENT_COLOR;
        }
        try {
            final ActivityManagerInternal ami =
                    LocalServices.getService(ActivityManagerInternal.class);
            final Context userContext = ami != null
                    ? context.createContextAsUser(UserHandle.of(ami.getCurrentUserId()), 0)
                    : context;
            return userContext.getColor(android.R.color.system_accent1_500) | 0xFF000000;
        } catch (Exception e) {
            if (DEBUG) {
                Slog.d(TAG, "Falling back to default accent color", e);
            }
            return DEFAULT_ACCENT_COLOR;
        }
    }

    /**
     * Resolves the physical power button Y coordinate in OpenGL surface coordinates
     * (natural display pixels, origin at bottom-left). Reads SystemUI's device-overlayable
     * {@code physical_power_button_center_screen_location_y} dimen when available, falling back
     * to {@link #DEFAULT_POWER_BUTTON_Y_FRACTION} down from the natural top edge.
     */
    private void resolvePowerButtonY(Context context, DisplayInfo displayInfo) {
        if (mCachedPowerButtonDisplayHeight == mDisplayHeight && mPowerButtonY >= 0f) {
            return;
        }
        float yFromTop = mDisplayHeight * DEFAULT_POWER_BUTTON_Y_FRACTION;
        if (mDisplayId == Display.DEFAULT_DISPLAY
                && context != null && context.getPackageManager() != null) {
            try {
                final Resources sysUiRes = context.getPackageManager()
                        .getResourcesForApplication("com.android.systemui");
                final int resId = sysUiRes.getIdentifier(
                        "physical_power_button_center_screen_location_y",
                        "dimen", "com.android.systemui");
                if (resId != 0) {
                    final float dimenPx = sysUiRes.getDimension(resId)
                            * getResolutionScale(displayInfo);
                    if (dimenPx > mDisplayHeight * 0.05f && dimenPx < mDisplayHeight * 0.95f) {
                        yFromTop = dimenPx;
                    }
                }
            } catch (Exception e) {
                if (DEBUG) {
                    Slog.d(TAG, "Falling back to default power button Y", e);
                }
            }
        }
        mPowerButtonY = mDisplayHeight - yFromTop;
        mCachedPowerButtonDisplayHeight = mDisplayHeight;
    }

    private float getResolutionScale(DisplayInfo displayInfo) {
        int maxPhysicalHeight = 0;
        if (displayInfo.supportedModes != null) {
            for (Display.Mode mode : displayInfo.supportedModes) {
                maxPhysicalHeight = Math.max(maxPhysicalHeight,
                        Math.max(mode.getPhysicalWidth(), mode.getPhysicalHeight()));
            }
        }
        final int naturalLong = Math.max(mDisplayWidth, mDisplayHeight);
        if (maxPhysicalHeight <= 0 || naturalLong >= maxPhysicalHeight) {
            return 1.0f;
        }
        return (float) naturalLong / maxPhysicalHeight;
    }

    private boolean setScreenshotTextureAndSetViewport(
            ScreenCaptureInternal.ScreenshotHardwareBuffer screenshotBuffer,
            @Surface.Rotation int rotation) {
        if (!attachEglContext()) {
            return false;
        }
        try {
            if (!mTexNamesGenerated) {
                GLES20.glGenTextures(1, mTexNames, 0);
                if (checkGlErrors("glGenTextures")) {
                    return false;
                }
                mTexNamesGenerated = true;
            }

            final SurfaceTexture st = new SurfaceTexture(mTexNames[0]);
            final Surface s = new Surface(st);
            try {
                s.attachAndQueueBufferWithColorSpace(screenshotBuffer.getHardwareBuffer(),
                        screenshotBuffer.getColorSpace());

                st.updateTexImage();
                st.getTransformMatrix(mTexMatrix);
            } finally {
                s.release();
                st.release();
            }

            // Linear filtering: the quads are stretched/scaled, unlike ColorFade's 1:1 blit.
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, mTexNames[0]);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                    GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                    GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                    GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                    GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0);

            mRotation = rotation;
        } finally {
            detachEglContext();
        }
        return true;
    }

    private void destroyScreenshotTexture() {
        // Must be called with the EGL context attached.
        if (mTexNamesGenerated) {
            mTexNamesGenerated = false;
            GLES20.glDeleteTextures(1, mTexNames, 0);
            checkGlErrors("glDeleteTextures");
        }
    }

    private ScreenCaptureInternal.ScreenshotHardwareBuffer captureScreen() {
        ScreenCaptureInternal.ScreenshotHardwareBuffer screenshotBuffer =
                mDisplayManagerInternal.systemScreenshot(mDisplayId);
        if (screenshotBuffer == null) {
            Slog.e(TAG, "Failed to take screenshot. Buffer is null");
            return null;
        }
        return screenshotBuffer;
    }

    private boolean createSurfaceControl(boolean isSecure) {
        if (mSurfaceControl != null) {
            mTransaction.setSecure(mSurfaceControl, isSecure);
            if (mBLASTSurfaceControl != null) {
                mTransaction.setSecure(mBLASTSurfaceControl, isSecure);
            }
            mTransaction.apply();
            return true;
        }

        try {
            final SurfaceControl.Builder builder = new SurfaceControl.Builder()
                    .setName("ElectronBeam")
                    .setSecure(isSecure)
                    .setCallsite("ElectronBeam.createSurface");
            if (mMode == MODE_FADE) {
                builder.setColorLayer();
            } else {
                builder.setContainerLayer();
            }
            mSurfaceControl = builder.build();
        } catch (OutOfResourcesException ex) {
            Slog.e(TAG, "Unable to create surface.", ex);
            return false;
        }

        mTransaction.setLayerStack(mSurfaceControl, mDisplayLayerStack);
        mTransaction.setWindowCrop(mSurfaceControl, mDisplayWidth, mDisplayHeight);
        mSurfaceLayout = new NaturalSurfaceLayout(mDisplayManagerInternal, mDisplayId,
                mSurfaceControl);
        mSurfaceLayout.onDisplayTransaction(mTransaction);
        mTransaction.apply();

        if (mMode != MODE_FADE) {
            final SurfaceControl.Builder b = new SurfaceControl.Builder()
                    .setName("ElectronBeam BLAST")
                    .setParent(mSurfaceControl)
                    .setHidden(false)
                    .setSecure(isSecure)
                    .setBLASTLayer();
            mBLASTSurfaceControl = b.build();
            mBLASTBufferQueue = new BLASTBufferQueue("ElectronBeam",
                    /*updateDestinationFrame*/ true);
            mBLASTBufferQueue.update(mBLASTSurfaceControl, mDisplayWidth, mDisplayHeight,
                    PixelFormat.TRANSLUCENT);
            mSurface = mBLASTBufferQueue.createSurface();
        }
        return true;
    }

    private boolean createEglContext(boolean isProtected) {
        if (mEglDisplay == null) {
            mEglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
            if (mEglDisplay == EGL14.EGL_NO_DISPLAY) {
                mEglDisplay = null;
                logEglError("eglGetDisplay");
                return false;
            }

            int[] version = new int[2];
            if (!EGL14.eglInitialize(mEglDisplay, version, 0, version, 1)) {
                mEglDisplay = null;
                logEglError("eglInitialize");
                return false;
            }
        }

        if (mEglConfig == null) {
            int[] eglConfigAttribList = new int[] {
                    EGL14.EGL_RENDERABLE_TYPE,
                    EGL14.EGL_OPENGL_ES2_BIT,
                    EGL14.EGL_RED_SIZE, 8,
                    EGL14.EGL_GREEN_SIZE, 8,
                    EGL14.EGL_BLUE_SIZE, 8,
                    EGL14.EGL_ALPHA_SIZE, 8,
                    EGL14.EGL_NONE
            };
            int[] numEglConfigs = new int[1];
            EGLConfig[] eglConfigs = new EGLConfig[1];
            if (!EGL14.eglChooseConfig(mEglDisplay, eglConfigAttribList, 0,
                    eglConfigs, 0, eglConfigs.length, numEglConfigs, 0)) {
                logEglError("eglChooseConfig");
                return false;
            }
            if (numEglConfigs[0] <= 0) {
                Slog.e(TAG, "no valid config found");
                return false;
            }

            mEglConfig = eglConfigs[0];
        }

        // The old context needs to be destroyed if the protected flag has changed. The context will
        // be recreated based on the protected flag
        if (mEglContext != null && isProtected != mLastWasProtectedContent) {
            EGL14.eglDestroyContext(mEglDisplay, mEglContext);
            mEglContext = null;
        }

        if (mEglContext == null) {
            // { CLIENT_VERSION, 2, [PROTECTED_CONTENT_EXT, TRUE,] NONE }
            int[] eglContextAttribList = new int[] {
                    EGL14.EGL_CONTEXT_CLIENT_VERSION, 2,
                    EGL14.EGL_NONE, EGL14.EGL_NONE,
                    EGL14.EGL_NONE
            };
            if (isProtected) {
                eglContextAttribList[2] = EGL_PROTECTED_CONTENT_EXT;
                eglContextAttribList[3] = EGL14.EGL_TRUE;
            }
            mEglContext = EGL14.eglCreateContext(mEglDisplay, mEglConfig, EGL14.EGL_NO_CONTEXT,
                    eglContextAttribList, 0);
            // EGL14 returns EGL_NO_CONTEXT (not null) on failure.
            if (mEglContext == null || mEglContext == EGL14.EGL_NO_CONTEXT) {
                mEglContext = null;
                logEglError("eglCreateContext");
                return false;
            }
        }
        return true;
    }

    private boolean createEglSurface(boolean isProtected, boolean isWideColor) {
        // The old surface needs to be destroyed if either the protected flag or wide color flag has
        // changed. The surface will be recreated based on the new flags.
        boolean didContentAttributesChange =
                isProtected != mLastWasProtectedContent || isWideColor != mLastWasWideColor;
        if (mEglSurface != null && didContentAttributesChange) {
            EGL14.eglDestroySurface(mEglDisplay, mEglSurface);
            mEglSurface = null;
        }

        if (mEglSurface == null) {
            int[] eglSurfaceAttribList = new int[] {
                    EGL14.EGL_NONE,
                    EGL14.EGL_NONE,
                    EGL14.EGL_NONE,
                    EGL14.EGL_NONE,
                    EGL14.EGL_NONE
            };

            int index = 0;
            // If the current display is in wide color, then so is the screenshot.
            if (isWideColor) {
                eglSurfaceAttribList[index++] = EGL_GL_COLORSPACE_KHR;
                eglSurfaceAttribList[index++] = EGL_GL_COLORSPACE_DISPLAY_P3_PASSTHROUGH_EXT;
            }
            if (isProtected) {
                eglSurfaceAttribList[index++] = EGL_PROTECTED_CONTENT_EXT;
                eglSurfaceAttribList[index] = EGL14.EGL_TRUE;
            }
            // turn our SurfaceControl into a Surface
            mEglSurface = EGL14.eglCreateWindowSurface(mEglDisplay, mEglConfig, mSurface,
                    eglSurfaceAttribList, 0);
            if (mEglSurface == null || mEglSurface == EGL14.EGL_NO_SURFACE) {
                mEglSurface = null;
                logEglError("eglCreateWindowSurface");
                return false;
            }
        }
        return true;
    }

    private void destroyEglSurface() {
        if (mEglSurface != null) {
            if (!EGL14.eglDestroySurface(mEglDisplay, mEglSurface)) {
                logEglError("eglDestroySurface");
            }
            mEglSurface = null;
        }
    }

    private void destroySurface() {
        if (mSurfaceControl != null) {
            mSurfaceLayout.dispose();
            mSurfaceLayout = null;
            mTransaction.remove(mSurfaceControl).apply();
            if (mSurface != null) {
                mSurface.release();
                mSurface = null;
            }

            if (mBLASTSurfaceControl != null) {
                mBLASTSurfaceControl.release();
                mBLASTSurfaceControl = null;
                mBLASTBufferQueue.destroy();
                mBLASTBufferQueue = null;
            }

            mSurfaceControl = null;
            mSurfaceVisible = false;
            mSurfaceAlpha = 0f;
        }
    }

    private boolean showSurface(float alpha) {
        if (mSurfaceControl == null) {
            return false;
        }
        if (!mSurfaceVisible || mSurfaceAlpha != alpha) {
            mTransaction.setLayer(mSurfaceControl, ELECTRON_BEAM_LAYER)
                    .setAlpha(mSurfaceControl, alpha)
                    .show(mSurfaceControl)
                    .apply();
            mSurfaceVisible = true;
            mSurfaceAlpha = alpha;
        }
        return true;
    }

    private boolean attachEglContext() {
        if (mEglSurface == null || mEglContext == null) {
            return false;
        }
        if (!EGL14.eglMakeCurrent(mEglDisplay, mEglSurface, mEglSurface, mEglContext)) {
            logEglError("eglMakeCurrent");
            return false;
        }
        return true;
    }

    private void detachEglContext() {
        if (mEglDisplay != null) {
            EGL14.eglMakeCurrent(mEglDisplay,
                    EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
        }
    }

    private void destroyEglContext() {
        if (mEglDisplay != null && mEglContext != null) {
            EGL14.eglDestroyContext(mEglDisplay, mEglContext);
            mEglContext = null;
        }
    }

    private static void logEglError(String func) {
        Slog.e(TAG, func + " failed: error " + EGL14.eglGetError(), new Throwable());
    }

    private static boolean checkGlErrors(String func) {
        boolean hadError = false;
        int error;
        while ((error = GLES20.glGetError()) != GLES20.GL_NO_ERROR) {
            Slog.e(TAG, func + " failed: error " + error, new Throwable());
            hadError = true;
        }
        return hadError;
    }

    @Override
    public void dump(PrintWriter pw) {
        pw.println();
        pw.println("Electron Beam State:");
        pw.println("  mPrepared=" + mPrepared);
        pw.println("  mCreatedResources=" + mCreatedResources);
        pw.println("  mMode=" + mMode);
        pw.println("  mDisplayLayerStack=" + mDisplayLayerStack);
        pw.println("  mDisplayWidth=" + mDisplayWidth);
        pw.println("  mDisplayHeight=" + mDisplayHeight);
        pw.println("  mSwapAxes=" + mSwapAxes);
        pw.println("  mPowerButtonY=" + mPowerButtonY);
        pw.println("  mAccentColor=#" + Integer.toHexString(mAccentColor));
        pw.println("  mGrainCount=" + (mRenderer == null ? 0 : mRenderer.grainCount()));
        pw.println("  mSurfaceVisible=" + mSurfaceVisible);
        pw.println("  mSurfaceAlpha=" + mSurfaceAlpha);
    }

    /**
     * Keeps a surface aligned with the natural orientation of the device.
     * Updates the position and transformation of the matrix whenever the display
     * is rotated.  This is a little tricky because the display transaction
     * callback can be invoked on any thread, not necessarily the thread that
     * owns the electron beam.
     */
    private static final class NaturalSurfaceLayout implements DisplayTransactionListener {
        private final DisplayManagerInternal mDisplayManagerInternal;
        private final int mDisplayId;
        private SurfaceControl mSurfaceControl;

        public NaturalSurfaceLayout(DisplayManagerInternal displayManagerInternal,
                int displayId, SurfaceControl surfaceControl) {
            mDisplayManagerInternal = displayManagerInternal;
            mDisplayId = displayId;
            mSurfaceControl = surfaceControl;
            mDisplayManagerInternal.registerDisplayTransactionListener(this);
        }

        public void dispose() {
            synchronized (this) {
                mSurfaceControl = null;
            }
            mDisplayManagerInternal.unregisterDisplayTransactionListener(this);
        }

        @Override
        public void onDisplayTransaction(Transaction t) {
            synchronized (this) {
                if (mSurfaceControl == null) {
                    return;
                }

                DisplayInfo displayInfo = mDisplayManagerInternal.getDisplayInfo(mDisplayId);
                if (displayInfo == null) {
                    // displayInfo can be null if the associated display has been removed. There
                    // is a delay between the display being removed and ElectronBeam being
                    // dismissed.
                    return;
                }

                switch (displayInfo.rotation) {
                    case Surface.ROTATION_0:
                        t.setPosition(mSurfaceControl, 0, 0);
                        t.setMatrix(mSurfaceControl, 1, 0, 0, 1);
                        break;
                    case Surface.ROTATION_90:
                        t.setPosition(mSurfaceControl, 0, displayInfo.logicalHeight);
                        t.setMatrix(mSurfaceControl, 0, -1, 1, 0);
                        break;
                    case Surface.ROTATION_180:
                        t.setPosition(mSurfaceControl, displayInfo.logicalWidth,
                                displayInfo.logicalHeight);
                        t.setMatrix(mSurfaceControl, -1, 0, 0, -1);
                        break;
                    case Surface.ROTATION_270:
                        t.setPosition(mSurfaceControl, displayInfo.logicalWidth, 0);
                        t.setMatrix(mSurfaceControl, 0, 1, -1, 0);
                        break;
                }
            }
        }
    }
}
