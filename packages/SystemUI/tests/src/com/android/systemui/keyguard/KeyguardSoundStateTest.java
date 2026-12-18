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
        mSounds.onStartedWakingUp();
        assertTrue(mSounds.onExitFinished(true, true));
        assertFalse(mSounds.onExitFinished(true, true));
    }

    @Test
    public void rapidSuccessiveCycles_doNotSuppressRealTransitions() {
        for (int i = 0; i < 3; i++) {
            assertTrue(mSounds.onStartedGoingToSleep(true));
            mSounds.onKeyguardShown();
            mSounds.onStartedWakingUp();
            assertTrue(mSounds.onExitFinished(true, true));
        }
    }

    @Test
    public void delayedLock_allowsUnlockWithoutLockChime() {
        assertFalse(mSounds.onStartedGoingToSleep(false));
        mSounds.onKeyguardShown();
        mSounds.onStartedWakingUp();
        assertTrue(mSounds.onExitFinished(true, true));
    }

    @Test
    public void cameraWakeWithoutShowing_doesNotProduceUnlock() {
        assertTrue(mSounds.onStartedGoingToSleep(true));
        mSounds.onStartedWakingUp();
        assertFalse(mSounds.onExitFinished(true, true));
        assertTrue(mSounds.onStartedGoingToSleep(true));
    }

    @Test
    public void silentExit_cannotReplayOnLateCallback() {
        mSounds.onKeyguardShown();
        assertFalse(mSounds.onExitFinished(false, true));
        assertFalse(mSounds.onExitFinished(true, true));
        mSounds.onKeyguardShown();
        assertFalse(mSounds.onExitFinished(true, false));
        assertFalse(mSounds.onExitFinished(true, true));
    }

    @Test
    public void trustCallback_cannotRepeatOrPlayAfterDismissal() {
        mSounds.onKeyguardShown();
        assertTrue(mSounds.onTrustGranted());
        assertFalse(mSounds.onTrustGranted());
        assertTrue(mSounds.onExitFinished(true, true));
        assertFalse(mSounds.onTrustGranted());
        mSounds.onKeyguardShown();
        assertTrue(mSounds.onTrustGranted());
    }
}
