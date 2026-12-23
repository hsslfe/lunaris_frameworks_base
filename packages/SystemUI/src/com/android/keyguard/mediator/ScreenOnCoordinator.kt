/*
 * Copyright (C) 2022 The Android Open Source Project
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

package com.android.keyguard.mediator

import android.annotation.BinderThread
import android.os.Handler
import android.os.Trace
import com.android.systemui.Flags
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Main
import com.android.systemui.shade.display.EnsureWallpaperDrawnOnDisplaySwitch
import com.android.systemui.shade.display.PendingDisplayChangeController
import com.android.systemui.unfold.SysUIUnfoldComponent
import com.android.systemui.util.concurrency.PendingTasksContainer
import com.android.systemui.util.kotlin.getOrNull
import java.util.Optional
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject

/**
 * Coordinates screen on/turning on animations for the KeyguardViewMediator. Specifically for screen
 * on events, this will invoke the onDrawn Runnable after all tasks have completed. This should
 * route back to the [com.android.systemui.keyguard.KeyguardService], which informs the
 * system_server that keyguard has drawn.
 */
@SysUISingleton
class ScreenOnCoordinator
@Inject
constructor(
    unfoldComponent: Optional<SysUIUnfoldComponent>,
    @Main private val mainHandler: Handler,
    private val pendingDisplayChangeController: PendingDisplayChangeController
) {

    private val foldAodAnimationController =
        unfoldComponent.map(SysUIUnfoldComponent::getFoldAodAnimationController).getOrNull()
    private val fullScreenLightRevealAnimations =
        unfoldComponent.map(SysUIUnfoldComponent::getFullScreenLightRevealAnimations).getOrNull()
    // A completion from an interrupted screen-on must never count towards the next one.
    private val activeRequest = AtomicReference<PendingTasksContainer?>()

    /**
     * When turning on, registers tasks that may need to run before invoking [onDrawn]. This is
     * called on a binder thread from [com.android.systemui.keyguard.KeyguardService].
     */
    @BinderThread
    fun onScreenTurningOn(reason: Int, onDrawn: Runnable) =
        onScreenTurningOn(reason, false, onDrawn)

    @BinderThread
    fun onScreenTurningOn(reason: Int, waitForPowerButtonCleanup: Boolean, onDrawn: Runnable) {
        Trace.beginSection("ScreenOnCoordinator#onScreenTurningOn")

        val pendingTasks = PendingTasksContainer()
        activeRequest.set(pendingTasks)

        foldAodAnimationController?.onScreenTurningOn(pendingTasks.registerTask("fold-to-aod"))
        fullScreenLightRevealAnimations?.forEach {
            it.onScreenTurningOn(pendingTasks.registerTask(it::class.java.simpleName))
        }

        if (EnsureWallpaperDrawnOnDisplaySwitch.isEnabled) {
            pendingDisplayChangeController.onScreenTurningOn(reason,
                pendingTasks.registerTask("pending-display-change-controller"));
        }

        pendingTasks.onTasksComplete {
            val deliver = Runnable {
                if (activeRequest.compareAndSet(pendingTasks, null)) onDrawn.run()
            }
            if (!waitForPowerButtonCleanup && Flags.enableBackgroundKeyguardOndrawnCallback()) {
                deliver.run()
            } else {
                // KeyguardService already queued the lifecycle messages on the main looper.
                // Let their observers retire the old animations before releasing the display.
                mainHandler.post(deliver)
            }
        }
        Trace.endSection()
    }

    /**
     * Called when screen is fully turned on and screen on blocker is removed. This is called on a
     * binder thread from [com.android.systemui.keyguard.KeyguardService].
     */
    @BinderThread
    fun onScreenTurnedOn() {
        foldAodAnimationController?.onScreenTurnedOn()
    }

    @BinderThread
    fun onScreenTurnedOff() {
        activeRequest.set(null)
    }
}
