/*
 * Copyright (C) 2026 The Lunaris Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.keyguard;

/**
 * Claims chimes before dispatching audio work. Sleep and animation callbacks can arrive on
 * different threads, and a legitimate unlock can immediately follow a lock.
 */
final class KeyguardSoundState {
    private boolean mSleepHandled;
    private boolean mUnlockPending;
    private boolean mTrustNotified;

    synchronized boolean onStartedGoingToSleep(boolean pendingLock) {
        if (mSleepHandled) return false;
        mSleepHandled = true;
        return pendingLock;
    }

    synchronized void onStartedWakingUp() {
        mSleepHandled = false;
    }

    synchronized void onKeyguardShown() {
        mUnlockPending = true;
        mTrustNotified = false;
    }

    synchronized boolean onTrustGranted() {
        if (!mUnlockPending || mTrustNotified) return false;
        mTrustNotified = true;
        return true;
    }

    synchronized boolean onExitFinished(boolean interactive, boolean phoneIdle) {
        if (!mUnlockPending) return false;
        mUnlockPending = false;
        return interactive && phoneIdle;
    }
}
