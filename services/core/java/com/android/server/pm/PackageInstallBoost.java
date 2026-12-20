/*
 * Copyright (C) 2026 The Lunaris Project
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

package com.android.server.pm;

import android.content.Context;
import android.content.pm.PackageManager;
import android.hardware.power.IPower;
import android.os.Binder;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.RemoteException;
import android.os.ServiceManager;
import android.os.SystemClock;
import android.util.Slog;

import com.android.internal.os.BackgroundThread;

import google.hardware.power.extension.pixel.IPowerExt;

/** One bounded, optional Power HAL request per install phase. */
final class PackageInstallBoost {
    private static final String TAG = "PackageInstallBoost";
    private static final String HINT = "PACKAGE_INSTALL";
    private static final int WRITE_MS = 700;
    private static final int INSTALL_MS = 1800;
    private static final int COOLDOWN_MS = 3000;

    // Accessed only on BackgroundThread. Never call the HAL under a session or package lock.
    private static IBinder sPower;
    private static IPowerExt sExtension;
    private static PackageInstallBoost sOwner;
    private static long sNextWrite;
    private static long sNextInstall;

    private final long mDeadline;
    private volatile boolean mFinished;

    PackageInstallBoost(Context context, int reason, int scenario, boolean writing) {
        mDeadline = SystemClock.elapsedRealtime() + (writing ? WRITE_MS : INSTALL_MS);
        if ((reason == PackageManager.INSTALL_REASON_USER
                || reason == PackageManager.INSTALL_REASON_UNKNOWN)
                && (scenario == PackageManager.INSTALL_SCENARIO_DEFAULT
                || scenario == PackageManager.INSTALL_SCENARIO_FAST)) {
            BackgroundThread.getHandler().post(() -> acquire(context, writing));
        }
    }

    private static IPowerExt getExtension() throws RemoteException {
        if (sPower == null || !sPower.isBinderAlive()) {
            IBinder power = ServiceManager.checkService(IPower.DESCRIPTOR + "/default");
            if (power == null) return null;
            IBinder extension = power.getExtension();
            IPowerExt supported = null;
            if (extension != null && IPowerExt.DESCRIPTOR.equals(extension.getInterfaceDescriptor())) {
                IPowerExt candidate = IPowerExt.Stub.asInterface(Binder.allowBlocking(extension));
                if (candidate.isBoostSupported(HINT)) supported = candidate;
            }
            sPower = power;
            sExtension = supported;
        }
        return sExtension;
    }

    private void acquire(Context context, boolean writing) {
        long now = SystemClock.elapsedRealtime();
        if (mFinished || now >= mDeadline || now < (writing ? sNextWrite : sNextInstall)) {
            return;
        }
        // A short write request must never cut off another session's longer install.
        if (sOwner != null && sOwner.mDeadline >= mDeadline) return;
        try {
            PowerManager power = context.getSystemService(PowerManager.class);
            if (power == null || !power.isInteractive() || power.isPowerSaveMode()
                    || power.getCurrentThermalStatus() >= PowerManager.THERMAL_STATUS_MODERATE) {
                return;
            }
            IPowerExt extension = getExtension();
            now = SystemClock.elapsedRealtime();
            if (extension == null || mFinished || now >= mDeadline) return;

            // A finite HAL timeout covers process death, abandoned sessions and slow dexopt.
            extension.setBoost(HINT, (int) (mDeadline - now));
            sOwner = this;
            if (writing) {
                sNextWrite = now + COOLDOWN_MS;
            } else {
                sNextInstall = now + COOLDOWN_MS;
            }
        } catch (RemoteException | RuntimeException e) {
            Slog.w(TAG, "Unable to request install boost", e);
        }
    }

    void finish() {
        if (mFinished) return;
        mFinished = true;
        BackgroundThread.getHandler().post(() -> {
            // A stale callback must not cancel a newer request sharing the same hint.
            if (sOwner != this) return;
            sOwner = null;
            if (SystemClock.elapsedRealtime() >= mDeadline) return;
            try {
                if (sExtension != null) sExtension.setBoost(HINT, -1);
            } catch (RemoteException | RuntimeException e) {
                Slog.w(TAG, "Unable to release install boost", e);
            }
        });
    }
}
