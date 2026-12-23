/*
 * Copyright (C) 2026 The Lunaris Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.keyguard;

/**
 * One chime per logical transition, independent of surface visibility and animation duration.
 * Binder callbacks and the main thread can both finish an exit.
 */
final class KeyguardSoundState {
    static final long CANCELLED = -1;

    private enum Phase { UNLOCKED, LOCK_REQUESTED, LOCKED }

    private Phase mPhase = Phase.UNLOCKED;
    private boolean mSleeping;
    private boolean mTrustNotified;
    private long mGeneration;

    synchronized boolean onStartedGoingToSleep(boolean immediateLock) {
        if (mSleeping) return false;
        mSleeping = true;
        // Retire callbacks from the previous wake even if keyguard stays visible.
        mGeneration++;
        if (!immediateLock || mPhase != Phase.UNLOCKED) return false;
        mPhase = Phase.LOCK_REQUESTED;
        return true;
    }

    synchronized void onStartedWakingUp(boolean cameraGesture) {
        mSleeping = false;
        if (cameraGesture) cancelLockRequest();
    }

    synchronized void cancelLockRequest() {
        if (mPhase == Phase.LOCK_REQUESTED) mPhase = Phase.UNLOCKED;
    }

    synchronized void onKeyguardShown() {
        mGeneration++;
        if (mPhase != Phase.LOCKED) mTrustNotified = false;
        mPhase = Phase.LOCKED;
    }

    synchronized void onWakeAndUnlocking() {
        // Successful biometric wake may bypass SHOW entirely.
        if (mPhase == Phase.LOCK_REQUESTED) onKeyguardShown();
    }

    synchronized boolean onTrustGranted() {
        if (mPhase != Phase.LOCKED || mTrustNotified) return false;
        mTrustNotified = true;
        return true;
    }

    synchronized long generation() {
        return mGeneration;
    }

    synchronized boolean onUnlock(long generation, boolean interactive, boolean phoneIdle) {
        if (generation != mGeneration || mPhase != Phase.LOCKED) return false;
        // A silent dismissal also consumes this lock. A later callback must not replay it.
        mPhase = Phase.UNLOCKED;
        return interactive && phoneIdle;
    }
}
