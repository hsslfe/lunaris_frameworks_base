/*
 * Copyright (C) 2024 The Android Open Source Project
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

package com.android.systemui.volume.dialog.ui.binder

import com.android.systemui.volume.VolumeKeyMotion
import com.android.systemui.volume.applyVolumeFrame
import com.android.systemui.volume.volumeMotionEnabled
import android.app.Dialog
import android.content.Context
import android.graphics.Rect
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.accessibility.AccessibilityEvent
import androidx.compose.ui.util.lerp
import androidx.core.view.updatePadding
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.FloatValueHolder
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.android.app.tracing.coroutines.launchInTraced
import com.android.app.tracing.coroutines.launchTraced
import com.android.systemui.Flags
import com.android.systemui.common.ui.view.onApplyWindowInsets
import com.android.systemui.common.ui.view.updateMargin
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.res.R
import com.android.systemui.util.kotlin.awaitCancellationThenDispose
import com.android.systemui.util.view.listenToComputeInternalInsets
import com.android.systemui.volume.dialog.captions.ui.viewmodel.VolumeDialogCaptionsButtonViewModel
import com.android.systemui.volume.dialog.dagger.scope.VolumeDialog
import com.android.systemui.volume.dialog.dagger.scope.VolumeDialogScope
import com.android.systemui.volume.dialog.shared.model.VolumeDialogVisibilityModel
import com.android.systemui.volume.dialog.ui.utils.JankListenerFactory
import com.android.systemui.volume.dialog.ui.utils.suspendAnimate
import com.android.systemui.volume.dialog.ui.viewmodel.VolumeDialogViewModel
import com.android.systemui.volume.dialog.utils.VolumeTracer
import com.android.systemui.volume.followVolumePanelPosition
import com.android.systemui.volume.readVolumePanelVerticalBias
import com.android.systemui.volume.volumePanelVerticalBias
import javax.inject.Inject
import kotlin.math.ceil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.scan

private const val SPRING_STIFFNESS = 700f
private const val SPRING_DAMPING_RATIO = 0.9f

private const val FRACTION_HIDE = 0f
private const val FRACTION_SHOW = 1f
private const val ANIMATION_MINIMUM_VISIBLE_CHANGE = 0.01f

/** Binds the root view of the Volume Dialog. */
@OptIn(ExperimentalCoroutinesApi::class)
@VolumeDialogScope
class VolumeDialogViewBinder
@Inject
constructor(
    @Application context: Context,
    private val viewModel: VolumeDialogViewModel,
    private val captionsButtonViewModel: VolumeDialogCaptionsButtonViewModel,
    private val jankListenerFactory: JankListenerFactory,
    private val tracer: VolumeTracer,
    @VolumeDialog private val viewBinders: List<@JvmSuppressWildcards ViewBinder>,
) {

    private val halfOpenedOffsetPx: Float =
        context.resources.getDimensionPixelSize(R.dimen.volume_dialog_half_opened_offset).toFloat()
    private val mainSliderVerticalMargin: Int by lazy {
        context.resources.getDimensionPixelSize(R.dimen.volume_dialog_slider_vertical_margin)
    }

    private val mainSliderWithCaptionsToggleVerticalMargin: Int by lazy {
        context.resources.getDimensionPixelSize(
            R.dimen.volume_dialog_slider_vertical_margin_with_captions_toggle
        )
    }

    fun CoroutineScope.bind(dialog: Dialog, isVolumeDialogVertical: Boolean = true) {
        // Root view of the Volume Dialog.
        val root: ViewGroup = dialog.requireViewById(R.id.volume_dialog)
        val mainSliderContainer: View? = root.findViewById(R.id.volume_dialog_main_slider_container)
        root.accessibilityDelegate = Accessibility(viewModel)
        root.setOnHoverListener { _, event ->
            viewModel.onHover(
                event.actionMasked == MotionEvent.ACTION_HOVER_ENTER ||
                    event.actionMasked == MotionEvent.ACTION_HOVER_MOVE
            )
            true
        }
        viewModel.dialogTitle
            .filter { it.isNotEmpty() }
            .onEach { dialog.window?.setTitle(it) }
            .launchInTraced("VDVB#dialogTitle", this)
        var verticalBias =
            if (isVolumeDialogVertical && !viewModel.isHalfOpened.value) {
                root.context.readVolumePanelVerticalBias()
            } else {
                0.5f
            }
        if (isVolumeDialogVertical) {
            launchTraced("VDVB#verticalPosition") {
                val targets =
                    combine(root.context.volumePanelVerticalBias(), viewModel.isHalfOpened) {
                        bias, folded ->
                        if (folded) 0.5f else bias
                    }
                root.followVolumePanelPosition(verticalBias, targets) { bias ->
                    verticalBias = bias
                    root.invalidate()
                }
            }
        }
        viewModel.isHalfOpened
            .scan<Boolean, Boolean?>(null) { acc, isHalfOpened ->
                // don't animate the initial state
                root.applyVerticalOffset(
                    offsetPx = if (isHalfOpened) halfOpenedOffsetPx else 0f,
                    shouldAnimate = acc != null,
                )
                isHalfOpened
            }
            .launchInTraced("VDVB#isHalfOpened", this)

        val content = dialog.requireViewById<View>(android.R.id.content)
        var baseOffset = 0f
        var keyOffset = 0f
        launchTraced("VDVB#volumeKeyMotion") {
            VolumeKeyMotion.follow(root) {
                keyOffset = it
                content.translationY = baseOffset + keyOffset
                root.invalidate()
            }
        }
        launchTraced("VDVB#viewTreeObserver") {
            val background = root.requireViewById<View>(R.id.volume_dialog_background)
            val ringer = root.requireViewById<View>(R.id.ringer_buttons_background)
            val buttons = root.requireViewById<ViewGroup>(R.id.volume_dialog_bottom_section_container)
            val ringerBounds = Rect()
            root.viewTreeObserver.listenToComputeInternalInsets {
                if (isVolumeDialogVertical) {
                    val travel =
                        if (verticalBias < 0.5f) {
                            var top = background.top
                            if (ringer.isShown) {
                                ringer.getDrawingRect(ringerBounds)
                                root.offsetDescendantRectToMyCoords(ringer, ringerBounds)
                                top = minOf(top, ringerBounds.top)
                            }
                            top - root.paddingTop
                        } else if (verticalBias > 0.5f) {
                            var bottom = background.bottom
                            for (i in 0 until buttons.childCount) {
                                val button = buttons.getChildAt(i)
                                if (button.isShown) bottom = maxOf(bottom, buttons.top + button.bottom)
                            }
                            root.height - root.paddingBottom - bottom
                        } else {
                            0
                        }
                    baseOffset = (2f * verticalBias - 1f) * travel.coerceAtLeast(0)
                    content.translationY = baseOffset + keyOffset
                }
                viewModel.fillTouchableBounds(this)
            }
        }
        animateVisibility(root, dialog, viewModel.dialogVisibilityModel)

        launchTraced("VDVB#insets") {
            root
                .onApplyWindowInsets { view, newInsets ->
                    val insetsValues =
                        newInsets.getInsets(
                            WindowInsets.Type.displayCutout() or
                                WindowInsets.Type.navigationBars() or
                                WindowInsets.Type.statusBars()
                        )
                    view.updatePadding(
                        left = insetsValues.left,
                        top = insetsValues.top,
                        right = insetsValues.right,
                        bottom = insetsValues.bottom,
                    )
                    if (isVolumeDialogVertical) {
                        mainSliderContainer?.updateMargin(
                            top = getSliderVerticalMargin() - view.paddingTop,
                            bottom = getSliderVerticalMargin() - view.paddingBottom,
                        )
                    } else {
                        mainSliderContainer?.updateMargin(
                            left = getSliderVerticalMargin() - view.paddingLeft,
                            right = getSliderVerticalMargin() - view.paddingRight,
                        )
                    }
                    WindowInsets.CONSUMED
                }
                .awaitCancellationThenDispose()
        }

        for (viewBinder in viewBinders) {
            with(viewBinder) { bind(root) }
        }
    }

    private fun CoroutineScope.animateVisibility(
        view: View,
        dialog: Dialog,
        visibilityModel: Flow<VolumeDialogVisibilityModel>,
    ) {
        val motion = view.context.volumeMotionEnabled()
        fun applyProgress(fraction: Float) {
            val gravity = dialog.window?.attributes?.gravity ?: Gravity.RIGHT
            val absoluteGravity = Gravity.getAbsoluteGravity(gravity, view.layoutDirection)
            val isLeft = (absoluteGravity and Gravity.HORIZONTAL_GRAVITY_MASK) == Gravity.LEFT
            if (motion) {
                applyVolumeFrame(view, isLeft, 1f - fraction, (fraction * 1.25f).coerceIn(0f, 1f))
            } else {
                view.applyAnimationProgress(fraction, isLeft)
            }
        }
        applyProgress(FRACTION_HIDE)
        val animationValueHolder = FloatValueHolder(FRACTION_HIDE)
        val animation: SpringAnimation =
            SpringAnimation(animationValueHolder)
                .setSpring(
                    SpringForce()
                        .setStiffness(SPRING_STIFFNESS)
                        .setDampingRatio(SPRING_DAMPING_RATIO)
                )
                .setMinimumVisibleChange(ANIMATION_MINIMUM_VISIBLE_CHANGE)
                .addUpdateListener { _, value, _ -> applyProgress(value) }
        var jankListener: DynamicAnimation.OnAnimationUpdateListener? = null

        visibilityModel
            .conflate()
            .onEach {
                when (it) {
                    is VolumeDialogVisibilityModel.Visible -> {
                        tracer.traceVisibilityEnd(it)
                        // A repeated show keeps the current spring and its listeners.
                        if (animation.isRunning) return@onEach
                        jankListener?.let(animation::removeUpdateListener)
                        jankListener =
                            jankListenerFactory.show(view).also(animation::addUpdateListener)
                        if (motion) {
                            animation.spring.setStiffness(100f).setDampingRatio(0.42f)
                            animation.animateToFinalPosition(FRACTION_SHOW)
                        } else {
                            animation.suspendAnimate(FRACTION_SHOW)
                        }
                    }

                    is VolumeDialogVisibilityModel.Dismissed -> {
                        tracer.traceVisibilityEnd(it)
                        // Both the jank tracker and suspendAnimate install update listeners.
                        // Stop first and resume from the fraction retained by the holder.
                        animation.cancel()
                        jankListener?.let(animation::removeUpdateListener)
                        jankListener =
                            jankListenerFactory.dismiss(view).also(animation::addUpdateListener)
                        if (motion) {
                            animation.spring.setStiffness(SPRING_STIFFNESS)
                                .setDampingRatio(SPRING_DAMPING_RATIO)
                        }
                        animation.suspendAnimate(FRACTION_HIDE)
                        dialog.dismiss()
                    }

                    is VolumeDialogVisibilityModel.Invisible -> {
                        // do nothing
                    }
                }
            }
            .launchInTraced("VDVB#visibilityModel", this)
    }

    /**
     * @param fraction in range [0, 1]. 0 corresponds to the dialog being hidden and 1 - visible.
     * @param isLeft whether the dialog is positioned on the left side of the screen.
     */
    private fun View.applyAnimationProgress(fraction: Float, isLeft: Boolean) {
        alpha = ceil(fraction)

        val startTranslationX = if (isLeft) {
            -width.toFloat()
        } else {
            width.toFloat()
        }

        translationX = lerp(startTranslationX, 0f, fraction)
    }

    private suspend fun View.applyVerticalOffset(offsetPx: Float, shouldAnimate: Boolean) {
        if (!shouldAnimate) {
            translationY = offsetPx
            return
        }
        animate().setDuration(150).translationY(offsetPx).suspendAnimate()
    }

    private fun getSliderVerticalMargin(): Int =
        if (Flags.captionsToggleInVolumeDialogV1() && captionsButtonViewModel.isVisible.value) {
            mainSliderWithCaptionsToggleVerticalMargin
        } else {
            mainSliderVerticalMargin
        }

    private class Accessibility(private val viewModel: VolumeDialogViewModel) :
        View.AccessibilityDelegate() {

        override fun dispatchPopulateAccessibilityEvent(
            host: View,
            event: AccessibilityEvent,
        ): Boolean {
            // Activities populate their title here. Follow that example.
            val title = viewModel.dialogTitle.value
            if (title.isNotEmpty()) {
                event.text.add(title)
            }
            return true
        }

        override fun onRequestSendAccessibilityEvent(
            host: ViewGroup,
            child: View,
            event: AccessibilityEvent,
        ): Boolean {
            viewModel.resetDialogTimeout()
            return super.onRequestSendAccessibilityEvent(host, child, event)
        }
    }
}
