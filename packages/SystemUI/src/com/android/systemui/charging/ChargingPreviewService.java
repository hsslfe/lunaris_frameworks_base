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
            android.content.Context context = createDisplayContext(display);
            android.util.DisplayMetrics metrics = context.getResources().getDisplayMetrics();
            mHost = new SurfaceControlViewHost(context, display, token);
            WirelessChargingLayout layout = WirelessChargingLayout.createPixel(context,
                    Math.max(0, Math.min(100, request.arg2)));
            mHost.setView(layout, metrics.widthPixels, metrics.heightPixels);
            SurfaceControlViewHost.SurfacePackage surface = mHost.getSurfacePackage();
            if (surface == null) {
                releaseHost();
                return true;
            }
            try {
                Message response = Message.obtain();
                response.getData().putParcelable("surface", surface);
                request.replyTo.send(response);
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
