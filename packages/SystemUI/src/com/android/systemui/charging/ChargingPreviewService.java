/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.charging;

import android.app.Service;
import android.content.Intent;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;
import android.view.Display;
import android.view.SurfaceControlViewHost;

/** Render the production ripple into Settings' surface without creating an overlay window. */
public final class ChargingPreviewService extends Service {
    private SurfaceControlViewHost mHost;
    private Messenger mReceiver;

    @Override
    public IBinder onBind(Intent intent) {
        mReceiver = new Messenger(new Handler(getMainLooper(), this::render));
        return mReceiver.getBinder();
    }

    private boolean render(Message request) {
        if (mReceiver == null || request.replyTo == null) return true;
        IBinder token = request.getData().getBinder("host");
        Display display = getSystemService(DisplayManager.class).getDisplay(request.arg1);
        if (token == null || display == null) return true;
        releaseHost();
        try {
            android.content.Context context = new android.view.ContextThemeWrapper(
                    createWindowContext(display,
                            android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null),
                    getApplicationInfo().theme != 0
                            ? getApplicationInfo().theme : android.R.style.Theme_DeviceDefault);
            android.util.DisplayMetrics metrics = context.getResources().getDisplayMetrics();
            // The preview uses portrait phone coordinates even when Settings is in landscape.
            int maxSide = Math.max(metrics.widthPixels, metrics.heightPixels);
            int width = request.getData().getInt("width", metrics.widthPixels);
            int height = request.getData().getInt("height", metrics.heightPixels);
            if (width <= 0 || height <= 0 || width > maxSide || height > maxSide) {
                width = metrics.widthPixels;
                height = metrics.heightPixels;
            }
            mHost = new SurfaceControlViewHost(context, display, token);
            final int level = Math.max(0, Math.min(100, request.arg2));
            final android.widget.FrameLayout stage = new android.widget.FrameLayout(context);
            android.view.WindowManager.LayoutParams params = new android.view.WindowManager.LayoutParams(
                    width, height,
                    android.view.WindowManager.LayoutParams.TYPE_APPLICATION,
                    android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                    android.graphics.PixelFormat.TRANSLUCENT);
            mHost.setView(stage, params);
            SurfaceControlViewHost.SurfacePackage surface = mHost.getSurfacePackage();
            if (surface == null) {
                releaseHost();
                return true;
            }
            try {
                Message response = Message.obtain();
                response.getData().putParcelable("surface", surface);
                // The production layout starts animating in its constructor. Start only
                // after Settings has attached this package, including on a cold bind.
                final SurfaceControlViewHost owner = mHost;
                Runnable start = () -> stage.postOnAnimation(() -> {
                    if (owner != mHost || !stage.isAttachedToWindow()
                            || stage.getChildCount() != 0) return;
                    try {
                        stage.addView(WirelessChargingLayout.createPixel(context, level));
                    } catch (RuntimeException e) {
                        android.util.Log.w("ChargingPreview", "Cannot render charging effect", e);
                        releaseHost();
                    }
                });
                if (request.getData().getBoolean("waitForAttach")) {
                    response.replyTo = new Messenger(new Handler(getMainLooper(), ignored -> {
                        if (owner == mHost) start.run();
                        return true;
                    }));
                }
                request.replyTo.send(response);
                if (response.replyTo == null) start.run();
            } finally {
                surface.release();
            }
        } catch (RemoteException | RuntimeException e) {
            android.util.Log.w("ChargingPreview", "Preview surface unavailable", e);
            releaseHost();
        }
        return true;
    }

    private void releaseHost() {
        if (mHost != null) mHost.release();
        mHost = null;
    }

    @Override
    public boolean onUnbind(Intent intent) {
        mReceiver = null;
        releaseHost();
        return false;
    }

    @Override
    public void onDestroy() {
        mReceiver = null;
        releaseHost();
        super.onDestroy();
    }
}
