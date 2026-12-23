/*
 * Copyright (C) 2026 The Lunaris Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.keyguard;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class KeyguardSoundStateTest {
    private final KeyguardSoundState mSounds = new KeyguardSoundState();

    @Test
    public void repeatedSleepAndExitCallbacks_playOnceEach() {
        assertTrue(mSounds.onStartedGoingToSleep(true));
        assertFalse(mSounds.onStartedGoingToSleep(true));
        mSounds.onKeyguardShown();
        mSounds.onStartedWakingUp(false);
        assertTrue(mSounds.onUnlock(mSounds.generation(), true, true));
        assertFalse(mSounds.onUnlock(mSounds.generation(), true, true));
    }

    @Test
    public void rapidSuccessiveCycles_doNotSuppressRealTransitions() {
        for (int i = 0; i < 1000; i++) {
            assertTrue(mSounds.onStartedGoingToSleep(true));
            mSounds.onKeyguardShown();
            mSounds.onStartedWakingUp(false);
            long exit = mSounds.generation();
            assertTrue(mSounds.onUnlock(exit, true, true));
            assertFalse(mSounds.onUnlock(exit, true, true));
        }
    }

    @Test
    public void delayedLock_allowsUnlockWithoutLockChime() {
        assertFalse(mSounds.onStartedGoingToSleep(false));
        mSounds.onKeyguardShown();
        mSounds.onStartedWakingUp(false);
        assertTrue(mSounds.onUnlock(mSounds.generation(), true, true));
    }

    @Test
    public void cameraWakeWithoutShowing_doesNotProduceUnlock() {
        assertTrue(mSounds.onStartedGoingToSleep(true));
        mSounds.onStartedWakingUp(true);
        assertFalse(mSounds.onUnlock(mSounds.generation(), true, true));
        assertTrue(mSounds.onStartedGoingToSleep(true));
    }

    @Test
    public void silentExit_cannotReplayOnLateCallback() {
        mSounds.onKeyguardShown();
        assertFalse(mSounds.onUnlock(mSounds.generation(), false, true));
        assertFalse(mSounds.onUnlock(mSounds.generation(), true, true));
        mSounds.onKeyguardShown();
        assertFalse(mSounds.onUnlock(mSounds.generation(), true, false));
        assertFalse(mSounds.onUnlock(mSounds.generation(), true, true));
    }

    @Test
    public void trustCallback_cannotRepeatOrPlayAfterDismissal() {
        mSounds.onKeyguardShown();
        assertTrue(mSounds.onTrustGranted());
        assertFalse(mSounds.onTrustGranted());
        assertTrue(mSounds.onUnlock(mSounds.generation(), true, true));
        assertFalse(mSounds.onTrustGranted());
        mSounds.onKeyguardShown();
        assertTrue(mSounds.onTrustGranted());
    }

    @Test
    public void wakeWithoutDismissal_doesNotReplayPendingOrShownLock() {
        assertTrue(mSounds.onStartedGoingToSleep(true));
        mSounds.onStartedWakingUp(false);
        assertFalse(mSounds.onStartedGoingToSleep(true));
        mSounds.onKeyguardShown();
        mSounds.onStartedWakingUp(false);
        assertFalse(mSounds.onStartedGoingToSleep(true));
        mSounds.onStartedWakingUp(false);
        assertTrue(mSounds.onUnlock(mSounds.generation(), true, true));
        assertTrue(mSounds.onStartedGoingToSleep(true));
    }

    @Test
    public void wakeAndUnlockBeforeShow_playsOnceEvenBeforeInteractiveCallback() {
        assertTrue(mSounds.onStartedGoingToSleep(true));
        mSounds.onWakeAndUnlocking();
        long exit = mSounds.generation();
        assertTrue(mSounds.onUnlock(exit, true, true));
        mSounds.onStartedWakingUp(false);
        mSounds.onWakeAndUnlocking();
        assertFalse(mSounds.onUnlock(mSounds.generation(), true, true));
        assertTrue(mSounds.onStartedGoingToSleep(true));
    }

    @Test
    public void rapidRelock_oldRemoteExitCannotConsumeNextUnlock() {
        mSounds.onKeyguardShown();
        long oldExit = mSounds.generation();
        assertTrue(mSounds.onUnlock(oldExit, true, true));
        assertTrue(mSounds.onStartedGoingToSleep(true));
        mSounds.onKeyguardShown();
        mSounds.onStartedWakingUp(false);
        assertFalse(mSounds.onUnlock(oldExit, true, true));
        assertTrue(mSounds.onUnlock(mSounds.generation(), true, true));
    }

    @Test
    public void canceledSwipeAndScreenOff_keepNextRealExitArmed() {
        mSounds.onKeyguardShown();
        long swipe = mSounds.generation();
        assertFalse(mSounds.onUnlock(KeyguardSoundState.CANCELLED, true, true));
        assertFalse(mSounds.onStartedGoingToSleep(false));
        mSounds.onStartedWakingUp(false);
        assertFalse(mSounds.onUnlock(swipe, true, true));
        assertTrue(mSounds.onUnlock(mSounds.generation(), true, true));
    }

    @Test
    public void dismissibleShow_doesNotArmUnlockOrTrust() {
        assertTrue(mSounds.onStartedGoingToSleep(true));
        mSounds.cancelLockRequest();
        mSounds.onStartedWakingUp(false);
        mSounds.onWakeAndUnlocking();
        assertFalse(mSounds.onTrustGranted());
        assertFalse(mSounds.onUnlock(mSounds.generation(), true, true));
    }

    @Test
    public void lockReshown_ignoresOldExitAndRepeatedTrust() {
        mSounds.onKeyguardShown();
        long first = mSounds.generation();
        assertTrue(mSounds.onTrustGranted());
        mSounds.onKeyguardShown();
        assertFalse(mSounds.onTrustGranted());
        assertFalse(mSounds.onUnlock(first, true, true));
        assertTrue(mSounds.onUnlock(mSounds.generation(), true, true));
    }
}
