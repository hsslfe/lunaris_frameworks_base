/*
 * Copyright (C) 2025 The AxionAOSP Project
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

package com.android.systemui.util

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.service.notification.StatusBarNotification
import android.view.View
import android.view.ViewTreeObserver
import com.android.systemui.Dependency
import com.android.systemui.keyguard.KeyguardUnlockAnimationController
import com.android.systemui.res.R
import com.android.systemui.statusbar.StatusBarState.KEYGUARD
import com.android.systemui.statusbar.StatusBarState.SHADE_LOCKED
import com.android.systemui.statusbar.phone.ScrimController
import java.util.concurrent.atomic.AtomicBoolean

/* Scrim - aka testing utils */
class ScrimUtils private constructor(context: Context?) {

    interface ScrimEventListener {
        fun onKeyguardShowingChanged(showing: Boolean) {}
        fun onKeyguardFadingAwayChanged(fadingAway: Boolean) {}
        fun onKeyguardGoingAwayChanged(goingAway: Boolean) {}
        fun onPrimaryBouncerShowingChanged(showing: Boolean) {}
        fun onDozingChanged(dozing: Boolean) {}
        fun onExpandedFractionChanged(expandedFraction: Float) {}
        fun onBarStateChanged(state: Int) {}
        fun onQsVisibilityChanged(visible: Boolean) {}
        fun onStartedWakingUp() {}
        fun onScreenTurnedOff() {}
        fun onUserChanged() {}
        fun setPulsing(pulsing: Boolean) {}
        fun onDozePulseChanged(pulsing: Boolean, notificationPulse: Boolean) {
            setPulsing(pulsing)
        }
        fun onNotificationPosted(sbn: StatusBarNotification) {}
        fun onNotificationRemoved(sbn: StatusBarNotification) {}
        fun onKeyguardLayoutChanged() {}
        fun onKeyguardAlphaChanged(alpha: Float) {}
        fun onMediaArtVisibilityChanged(visible: Boolean) {}
    }

    private val listeners = WeakListenerManager<ScrimEventListener>()
    private val mainHandler = Handler(Looper.getMainLooper())

    private val mQsVisible = AtomicBoolean()
    private val mPulsing = AtomicBoolean()
    private var mMediaArtVisible = false
    private val mFadingAwayDuration = 500L

    private val mContext: Context by lazy {
        context ?: throw IllegalStateException("ScrimUtils requires a valid Context")
    }

    private val mScrimController: ScrimController? by lazy {
        try {
            Dependency.get(ScrimController::class.java)
        } catch (e: Exception) {
            null
        }
    }

    private var mWallpaperDepthUtils: WallpaperDepthUtils? = null
    private var mDepthWallpaperQsVisible = false
    private var mDepthWallpaperNotificationDrag = false
    private var mDepthWallpaperBackScrim: View? = null
    private var mDepthWallpaperBackScrimOriginalZ = 0f
    private var mDepthWallpaperKeyguardRoot: View? = null
    private var mDepthWallpaperKeyguardRootOriginalZ = 0f
    private var mAmbientWallpaperEnabled = false
    private var mAmbientWallpaperBlurRadius = 0f

    fun setWallpaperDepthUtils(utils: WallpaperDepthUtils) {
        mWallpaperDepthUtils = utils
        applyDepthWallpaperLayer()
        utils.setAmbientWallpaperState(mAmbientWallpaperEnabled, mAmbientWallpaperBlurRadius)
        utils.onDozingChanged(isDozing())
        updateDepthWallpaperUnlockState()
    }

    fun setAmbientWallpaperState(enabled: Boolean, blurRadius: Float) {
        mAmbientWallpaperEnabled = enabled
        mAmbientWallpaperBlurRadius = blurRadius
        mWallpaperDepthUtils?.setAmbientWallpaperState(enabled, blurRadius)
    }

    private var mUnlockAnimationController: KeyguardUnlockAnimationController? = null
    private val hideDepthOnUnlock = Runnable {
        // The remote animation's delayed callback can outlive a rapid power
        // reversal. Never hide a newly visible lockscreen for an old unlock.
        if (mKeyguardGoingAway == true || mKeyguardFadingAway == true) {
            mWallpaperDepthUtils?.onUnlockStarted()
        }
    }

    private val mUnlockAnimationListener =
        object : KeyguardUnlockAnimationController.KeyguardUnlockAnimationListener {
            override fun onUnlockAnimationStarted(
                playingCannedAnimation: Boolean,
                isWakeAndUnlockNotFromDream: Boolean,
                unlockAnimationStartDelay: Long,
                unlockAnimationDuration: Long,
            ) {
                keyguardRetryRunnable?.let { mainHandler.removeCallbacks(it) }
                mainHandler.removeCallbacks(hideDepthOnUnlock)
                mainHandler.postDelayed(hideDepthOnUnlock, unlockAnimationStartDelay)
            }

            override fun onUnlockAnimationFinished() {
                mainHandler.removeCallbacks(hideDepthOnUnlock)
                updateDepthWallpaperUnlockState()
            }
        }

    fun setKeyguardUnlockAnimationController(controller: KeyguardUnlockAnimationController) {
        mainHandler.removeCallbacks(hideDepthOnUnlock)
        mUnlockAnimationController?.removeKeyguardUnlockAnimationListener(mUnlockAnimationListener)
        mUnlockAnimationController = controller
        controller.addKeyguardUnlockAnimationListener(mUnlockAnimationListener)
    }

    @Volatile private var mIsDozing: Boolean? = null
    @Volatile private var mKeyguardShowing: Boolean? = null
    @Volatile private var mExpandedFraction: Float? = null
    @Volatile private var mBarState: Int? = null
    @Volatile private var mAwake: Boolean? = null

    private val mStateIsKeyguard get() = mBarState == SHADE_LOCKED || mBarState == KEYGUARD

    private var keyguardRetryRunnable: Runnable? = null

    companion object {
        private const val LAYOUT_STABLE_DELAY = 350L

        @Volatile private var instance: ScrimUtils? = null

        @JvmStatic
        fun get(): ScrimUtils =
            instance ?: synchronized(this) {
                instance ?: ScrimUtils(null).also { instance = it }
            }

        @JvmStatic
        fun get(context: Context): ScrimUtils =
            instance ?: synchronized(this) {
                instance ?: ScrimUtils(context).also { instance = it }
            }
    }

    fun addListener(listener: ScrimEventListener) = listeners.addListener(listener)
    fun removeListener(listener: ScrimEventListener) = listeners.removeListener(listener)

    fun setMediaArtVisible(visible: Boolean) {
        if (mMediaArtVisible == visible) return
        mMediaArtVisible = visible
        listeners.notifyOnMain { it.onMediaArtVisibilityChanged(visible) }
        mWallpaperDepthUtils?.updateDepthWallpaperVisibility()
    }

    fun isMediaArtVisible(): Boolean = mMediaArtVisible

    fun setKeyguardShowing(showing: Boolean) {
        if (mKeyguardShowing == null || mKeyguardShowing != showing) {
            mKeyguardShowing = showing
            listeners.notifyOnMain { it.onKeyguardShowingChanged(showing) }
            if (showing) {
                if (mKeyguardFadingAway != true && mKeyguardGoingAway != true) {
                    mWallpaperDepthUtils?.updateDepthWallpaperVisibility()
                    mWallpaperDepthUtils?.updateDepthWallpaper()
                }
            } else {
                val wallpaper = mWallpaperDepthUtils
                if (wallpaper?.isKeyguardSurfaceVisible() == true) {
                    // Going-away can start before the keyguard surface has finished
                    // rendering; do not flatten its depth foreground in that gap.
                    wallpaper.updateDepthWallpaperVisibility()
                } else {
                    wallpaper?.hideDepthWallpaperImmediate()
                }
            }
        }
    }

    @Volatile private var mKeyguardFadingAway: Boolean? = null
    @Volatile private var mKeyguardGoingAway: Boolean? = null

    fun onKeyguardFadingAwayChanged(fadingAway: Boolean) {
        mKeyguardFadingAway = fadingAway
        listeners.notifyOnMain { it.onKeyguardFadingAwayChanged(fadingAway) }
        postKeyguardRetry()
        updateDepthWallpaperUnlockState()
    }

    fun onKeyguardGoingAwayChanged(goingAway: Boolean) {
        mKeyguardGoingAway = goingAway
        listeners.notifyOnMain { it.onKeyguardGoingAwayChanged(goingAway) }
        postKeyguardRetry()
        updateDepthWallpaperUnlockState()
    }

    private fun updateDepthWallpaperUnlockState() {
        if (mKeyguardFadingAway == true || mKeyguardGoingAway == true) {
            mWallpaperDepthUtils?.onUnlockStarted()
        } else {
            mainHandler.removeCallbacks(hideDepthOnUnlock)
            mWallpaperDepthUtils?.onUnlockCancelled()
        }
    }

    fun onPrimaryBouncerShowingChanged(showing: Boolean) {
        listeners.notifyOnMain { it.onPrimaryBouncerShowingChanged(showing) }
        postKeyguardRetry()
        mWallpaperDepthUtils?.onBouncerShowingChanged(showing)
    }

    private fun postKeyguardRetry() {
        keyguardRetryRunnable?.let { mainHandler.removeCallbacks(it) }
        keyguardRetryRunnable = Runnable {
            listeners.notifyOnMain { it.onKeyguardShowingChanged(mKeyguardShowing == true) }
        }
        mainHandler.postDelayed(keyguardRetryRunnable!!, mFadingAwayDuration)
    }

    fun setExpandedFraction(fraction: Float) {
        if (mExpandedFraction == null ||
            ((fraction == 0.0f || fraction == 1.0f) && mExpandedFraction != fraction)) {
            mExpandedFraction = fraction
            listeners.notifyOnBackground { it.onExpandedFractionChanged(fraction) }
        }
    }

    fun onDozingChanged(dozing: Boolean) {
        if (mIsDozing == null || mIsDozing != dozing) {
            mIsDozing = dozing
            listeners.notify { it.onDozingChanged(dozing) }
            mWallpaperDepthUtils?.onDozingChanged(dozing)
            // Additional refresh when exiting doze to ensure depth wallpaper appears
            if (!dozing && mStateIsKeyguard) {
                mainHandler.postDelayed({
                    mWallpaperDepthUtils?.updateDepthWallpaper()
                }, 200)
            }
        }
    }

    fun setBarState(state: Int) {
        if (mBarState == null || mBarState != state) {
            val wallpaperStillLocked = mWallpaperDepthUtils?.isKeyguardWallpaperVisible() == true
            val enteringKeyguardFromShade = state == KEYGUARD && !mStateIsKeyguard
            mBarState = state
            if (enteringKeyguardFromShade && !wallpaperStillLocked) {
                // A fresh keyguard must not inherit the unlocked shade's foreground Z.
                mDepthWallpaperNotificationDrag = false
                setDepthWallpaperQsVisible(false)
            } else if (!mStateIsKeyguard && !wallpaperStillLocked) {
                mDepthWallpaperNotificationDrag = false
                mDepthWallpaperQsVisible = false
            }
            applyDepthWallpaperLayer()
            listeners.notifyOnMain { it.onBarStateChanged(state) }
        }
        // hack 4 bug:
        // 1. user is on keyguard but is mBarState == SHADE
        // 2. keyguard update monitor wrong state when dozing
        val shouldShowKeyguard = mStateIsKeyguard || mIsDozing == true || mPulsing.get()
        setKeyguardShowing(shouldShowKeyguard)
    }

    fun setQsVisible(visible: Boolean) {
        if (mQsVisible.getAndSet(visible) != visible) {
            listeners.notifyOnMain { it.onQsVisibilityChanged(visible) }
            if (!visible && mStateIsKeyguard) {
                mainHandler.postDelayed({
                    mWallpaperDepthUtils?.updateDepthWallpaper()
                    mWallpaperDepthUtils?.updateDepthWallpaperVisibility()
                }, 100)
            }
        }
    }

    fun setPulsing(pulsing: Boolean) = setPulsing(pulsing, false)

    fun setPulsing(pulsing: Boolean, notificationPulse: Boolean) {
        if (mPulsing.getAndSet(pulsing) != pulsing) {
            listeners.notify { it.onDozePulseChanged(pulsing, notificationPulse) }
            if (!pulsing && mStateIsKeyguard) {
                mainHandler.postDelayed({
                    mWallpaperDepthUtils?.updateDepthWallpaper()
                    mWallpaperDepthUtils?.updateDepthWallpaperVisibility()
                }, 120)
            }
        }
    }

    fun onStartedWakingUp() {
        mAwake = true
        // A new wake invalidates an old delayed unlock hide, unless this
        // wake is itself legitimately unlocking via biometrics.
        if (mKeyguardGoingAway != true && mKeyguardFadingAway != true) {
            mainHandler.removeCallbacks(hideDepthOnUnlock)
        }
        listeners.notify { it.onStartedWakingUp() }
        if (mStateIsKeyguard) {
            mainHandler.postDelayed({
                mWallpaperDepthUtils?.updateDepthWallpaper()
                mWallpaperDepthUtils?.updateDepthWallpaperVisibility()
            }, 150)
        }
    }

    fun onScreenTurnedOff() {
        mAwake = false
        mainHandler.removeCallbacks(hideDepthOnUnlock)
        listeners.notify { it.onScreenTurnedOff() }
    }

    fun onUserChanged() {
        listeners.notify { it.onUserChanged() }
    }

    fun onNotificationPosted(sbn: StatusBarNotification) {
        listeners.notifyOnMain { it.onNotificationPosted(sbn) }
    }

    fun onNotificationRemoved(sbn: StatusBarNotification) {
        listeners.notifyOnMain { it.onNotificationRemoved(sbn) }
    }

    private var keyguardRootView: View? = null
    private var layoutChangePending = false
    private var layoutStableRunnable: Runnable? = null
    private val preDrawActions = mutableListOf<Runnable>()

    private val keyguardPreDrawListener = ViewTreeObserver.OnPreDrawListener {
        val root = keyguardRootView ?: return@OnPreDrawListener true

        for (action in preDrawActions) {
            action.run()
        }

        if (mKeyguardShowing == true && root.isDirty) {
            if (!layoutChangePending) {
                layoutChangePending = true
                listeners.notifyOnMain { it.onKeyguardLayoutChanged() }
            }
            layoutStableRunnable?.let { mainHandler.removeCallbacks(it) }
            layoutStableRunnable = Runnable { layoutChangePending = false }
            mainHandler.postDelayed(layoutStableRunnable!!, LAYOUT_STABLE_DELAY)
        }
        true
    }

    fun addKeyguardPreDrawAction(action: Runnable) {
        if (!preDrawActions.contains(action)) preDrawActions.add(action)
    }

    fun removeKeyguardPreDrawAction(action: Runnable) {
        preDrawActions.remove(action)
    }

    fun attachKeyguardView(view: View) {
        detachKeyguardView()
        keyguardRootView = view
        view.viewTreeObserver.addOnPreDrawListener(keyguardPreDrawListener)
    }

    fun detachKeyguardView() {
        keyguardRootView?.viewTreeObserver?.removeOnPreDrawListener(keyguardPreDrawListener)
        keyguardRootView = null
        layoutStableRunnable?.let { mainHandler.removeCallbacks(it) }
        layoutStableRunnable = null
        layoutChangePending = false
    }

    fun setKeyguardAlpha(alpha: Float) {
        listeners.notifyOnMain { it.onKeyguardAlphaChanged(alpha) }
    }

    fun isDozing(): Boolean = mIsDozing == true
    fun isAwake(): Boolean = mAwake == true
    fun isPulsing(): Boolean = mPulsing.get()
    fun isKeyguardShowing(): Boolean = mKeyguardShowing == true

    fun isPanelFullyCollapsed(): Boolean =
        if (mStateIsKeyguard) {
            !mQsVisible.get()
        } else {
            (mExpandedFraction ?: 0.0f) <= 0.0f
        }

    // Depth Wallpaper control methods
    fun setViewAlpha(subjectAlpha: Float) {
        mWallpaperDepthUtils?.setSubjectAlpha(subjectAlpha)
    }

    // Use the current QS/QQS clipping target, not the visibility captured by a running
    // clipping animation or the expansion fraction alone (QQS can be visible at zero).
    fun setDepthWallpaperQsVisible(visible: Boolean) {
        mDepthWallpaperQsVisible = visible &&
            (mStateIsKeyguard || mWallpaperDepthUtils?.isKeyguardWallpaperVisible() == true)
        applyDepthWallpaperLayer()
    }

    fun setDepthWallpaperNotificationDrag(visible: Boolean) {
        val dragging = visible &&
            (mStateIsKeyguard || mWallpaperDepthUtils?.isKeyguardWallpaperVisible() == true)
        if (mDepthWallpaperNotificationDrag == dragging) return
        mDepthWallpaperNotificationDrag = dragging
        applyDepthWallpaperLayer()
    }

    fun isDepthWallpaperPanelVisible(): Boolean {
        val wallpaper = mWallpaperDepthUtils
        return (mStateIsKeyguard || wallpaper?.isKeyguardWallpaperVisible() == true) &&
            (mDepthWallpaperQsVisible || mDepthWallpaperNotificationDrag || mBarState == SHADE_LOCKED ||
                wallpaper?.isDynamicBarExpanded() == true ||
                wallpaper?.isWallpaperAuthenticationOrBrightnessVisible() == true)
    }

    // Expansion and its exit animation share the existing wallpaper layer policy.
    // The lockscreen section releases this state only when collapse has settled.
    fun applyDepthWallpaperLayer() {
        val wallpaper = mWallpaperDepthUtils ?: return
        val subject = wallpaper.getDepthWallpaperView()
        val background = wallpaper.getBackgroundView()
        val panelVisible = isDepthWallpaperPanelVisible()
        val musicArtwork = wallpaper.shouldShowSubjectOverNowBarArtwork()
        // While an expanded music card owns the UI, the depth cutout goes above
        // its full-screen artwork backdrop, but stays below the keyguard card.
        // Other panels still push both depth layers down as before.
        val subjectZ = if (musicArtwork) 1f else if (panelVisible) -100f else 0f
        val backgroundZ = if (panelVisible) -101f else 0f
        if (background.translationZ != backgroundZ) background.translationZ = backgroundZ
        if (subject.translationZ != subjectZ) {
            subject.translationZ = subjectZ
            if (panelVisible) wallpaper.restorePanelSubjectAlpha()
        }
        // The card lives inside keyguard_root_view, not in the root containing
        // the wallpaper layers. Temporarily lift that parent so the cutout cannot
        // draw over the music controls. Restore its exact Z on exit/interrupt.
        val keyguardRoot = if (musicArtwork) {
            subject.rootView.findViewById<View>(R.id.keyguard_root_view)
        } else null
        if (mDepthWallpaperKeyguardRoot !== keyguardRoot) {
            mDepthWallpaperKeyguardRoot?.translationZ = mDepthWallpaperKeyguardRootOriginalZ
            mDepthWallpaperKeyguardRoot = keyguardRoot
            mDepthWallpaperKeyguardRootOriginalZ = keyguardRoot?.translationZ ?: 0f
        }
        if (keyguardRoot != null) {
            val liftedZ = maxOf(
                mDepthWallpaperKeyguardRootOriginalZ,
                subject.z + 1f - keyguardRoot.elevation,
            )
            if (keyguardRoot.translationZ != liftedZ) keyguardRoot.translationZ = liftedZ
        }

        // With clipped QS scrims, the backing scrim can become fully opaque;
        // the notification scrim owns the visible shade tint in that mode.
        // Keep the paired wallpaper immediately above the backing scrim but
        // below the notification scrim, QS controls and all security overlays.
        val lockedShade = mDepthWallpaperQsVisible || mDepthWallpaperNotificationDrag ||
            mBarState == SHADE_LOCKED
        val backScrim = if (panelVisible && lockedShade &&
            wallpaper.shouldKeepAboveClippedBackScrim()) {
            subject.rootView.findViewById<View>(R.id.scrim_behind)
        } else {
            null
        }
        if (mDepthWallpaperBackScrim !== backScrim) {
            mDepthWallpaperBackScrim?.translationZ = mDepthWallpaperBackScrimOriginalZ
            mDepthWallpaperBackScrim = backScrim
            mDepthWallpaperBackScrimOriginalZ = backScrim?.translationZ ?: 0f
        }
        if (backScrim != null) {
            val z = minOf(mDepthWallpaperBackScrimOriginalZ, background.z - 1f - backScrim.elevation)
            if (backScrim.translationZ != z) backScrim.translationZ = z
        }
    }

    fun setQsExpansion(expansion: Float) {
        if (expansion <= 0f && mStateIsKeyguard) {
            mWallpaperDepthUtils?.updateDepthWallpaper()
            mWallpaperDepthUtils?.updateDepthWallpaperVisibility()
        }
    }

    fun onScreenStateChange() {
        updateDepthWallpaperElements()
        mainHandler.postDelayed({
            updateDepthWallpaperElements()
        }, 250)
    }

    private fun updateDepthWallpaperElements() {
        mWallpaperDepthUtils?.updateDepthWallpaperVisibility()
    }

    fun onScrimDispatched() {
        mWallpaperDepthUtils?.updateDepthWallpaper()
        mWallpaperDepthUtils?.updateDepthWallpaperVisibility()
    }

    fun updateDepthWallpaper() {
        mWallpaperDepthUtils?.updateDepthWallpaper()
    }

    fun updateDepthWallpaperVisibility() {
        mWallpaperDepthUtils?.updateDepthWallpaperVisibility()
    }

    fun hideDepthWallpaper() {
        mWallpaperDepthUtils?.hideDepthWallpaper()
    }

    fun getScrimBehindAlphaKeyguard(): Float {
        return mScrimController?.getScrimBehindAlpha() ?: 0f
    }
}
