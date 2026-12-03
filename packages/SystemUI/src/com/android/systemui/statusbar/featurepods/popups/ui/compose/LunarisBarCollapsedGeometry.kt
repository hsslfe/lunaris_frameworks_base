/* Copyright (C) 2026 Lunaris AOSP
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.statusbar.featurepods.popups.ui.compose

import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import com.android.systemui.statusbar.featurepods.popups.ui.model.PopupChipId

// Apply visibility at the real chip layer, not at a smaller intermediate
// alpha layer which would crop the original press/rebound transform.
internal val LocalLunarisBarSlotVisibility = compositionLocalOf<() -> Float> { { 1f } }
internal val LocalLunarisBarContentVisibility = compositionLocalOf<() -> Float> { { 1f } }
internal val LocalLunarisBarPageGlowVisibility = compositionLocalOf<() -> Float> { { 1f } }

internal fun lunarisBarCollisionEase(value: Float): Float {
    val x = value.coerceIn(0f, 1f)
    return x * x * (3f - 2f * x)
}

// localToWindow retains the actual footprint even while an ancestor is
// interpolating its width. boundsInWindow() may return a clipped rectangle.
private fun LayoutCoordinates.collapsedFrame(): Rect? {
    if (!isAttached || size.width <= 0 || size.height <= 0) return null
    val start = localToWindow(Offset.Zero)
    val end = localToWindow(Offset(size.width.toFloat(), size.height.toFloat()))
    if (!start.x.isFinite() || !start.y.isFinite() ||
        !end.x.isFinite() || !end.y.isFinite()) return null
    val bounds = Rect(minOf(start.x, end.x), minOf(start.y, end.y),
        maxOf(start.x, end.x), maxOf(start.y, end.y))
    return bounds.takeUnless { it.isEmpty }
}

/**
 * Geometry of the real animated pages, before our correction. The companion
 * stays in its original slot; a sliding page is moved only as far as needed
 * to avoid that slot. No new Animatable, timer or per-frame coroutine.
 */
internal class LunarisBarCollapsedFrames {
    private data class Page(
        val bounds: Rect,
        val scale: Float,
        val opacity: State<Float>,
        val drag: State<Float>,
    )

    private data class Companion(val bounds: Rect, val onRight: Boolean)

    private val pages = mutableStateMapOf<PopupChipId, Page>()
    private var companion by mutableStateOf<Companion?>(null)
    private var restMain by mutableStateOf<Rect?>(null)

    fun recordRestMain(id: PopupChipId) {
        pages[id]?.bounds?.let { if (restMain != it) restMain = it }
    }

    fun clearRestMain() { restMain = null }

    fun updatePage(id: PopupChipId, coordinates: LayoutCoordinates,
        opacity: State<Float>, drag: State<Float>) {
        val bounds = coordinates.collapsedFrame() ?: return
        val scale = bounds.width / coordinates.size.width
        if (scale <= 0f || !scale.isFinite()) return
        val page = Page(bounds, scale, opacity, drag)
        if (pages[id] != page) pages[id] = page
    }

    fun removePage(id: PopupChipId) { pages.remove(id) }

    fun updateCompanion(coordinates: LayoutCoordinates, onRight: Boolean) {
        val bounds = coordinates.collapsedFrame() ?: return
        val next = Companion(bounds, onRight)
        if (companion != next) companion = next
    }

    fun clearCompanion() { companion = null }

    private fun shift(page: Page, drag: Float, onRight: Boolean, gapPx: Float): Float {
        val delta = drag * page.scale
        val gap = gapPx * page.scale
        val side = companion?.takeIf { it.onRight == onRight }?.bounds
        val rest = restMain
        // Reserve a small travel margin on the clock/status-icon side of the
        // settled pill. This is a placement correction, never a drawing clip.
        // Account for a changing pill width so the target can settle naturally.
        val extra = gap + maxOf(0f, page.bounds.width - (rest?.width ?: page.bounds.width)) / 2f
        var minLeft = rest?.let { it.left - extra } ?: Float.NEGATIVE_INFINITY
        var maxRight = rest?.let { it.right + extra } ?: Float.POSITIVE_INFINITY
        if (side != null && page.bounds.bottom > side.top && page.bounds.top < side.bottom) {
            if (onRight) maxRight = side.left - gap
            else minLeft = side.right + gap
        }
        if (maxRight - minLeft < page.bounds.width) {
            // Companion separation has priority when a wide transient frame
            // cannot fit in the previous main slot.
            if (side != null) {
                if (onRight) minLeft = maxRight - page.bounds.width
                else maxRight = minLeft + page.bounds.width
            } else {
                val center = (minLeft + maxRight) / 2f
                minLeft = center - page.bounds.width / 2f
                maxRight = center + page.bounds.width / 2f
            }
        }
        val left = page.bounds.left + delta
        val right = page.bounds.right + delta
        return when {
            left < minLeft -> (minLeft - left) / page.scale
            right > maxRight -> (maxRight - right) / page.scale
            else -> 0f
        }
    }

    fun correction(id: PopupChipId, drag: Float, onRight: Boolean, gapPx: Float): Float =
        pages[id]?.let { shift(it, drag, onRight, gapPx) } ?: 0f

    private fun corrected(page: Page, onRight: Boolean, gapPx: Float): Rect {
        val drag = page.drag.value
        val x = (drag + shift(page, drag, onRight, gapPx)) * page.scale
        return page.bounds.translate(Offset(x, 0f))
    }

    // Keep the normal surface crossfade, but never paint two sets of
    // labels/artwork on top of each other. Ownership follows the existing
    // enter/exit opacity; the short coverage ramp is spatial, not a timer.
    fun contentVisibility(id: PopupChipId, onRight: Boolean, gapPx: Float): Float {
        val page = pages[id] ?: return 1f
        val bounds = corrected(page, onRight, gapPx)
        val otherOpacity = pages.entries.asSequence()
            .filter { (otherId, other) ->
                otherId != id && other.opacity.value > 0.005f &&
                    bounds.overlaps(corrected(other, onRight, gapPx))
            }
            .maxOfOrNull { it.value.opacity.value } ?: return 1f
        return lunarisBarCollisionEase((page.opacity.value - otherOpacity) / 0.12f)
    }
}

/** Re-evaluate real window-space camera clearance when an ancestor animates. */
internal val LocalLunarisBarCameraMotion = compositionLocalOf<() -> Unit> { {} }

/** Fade a moving label before it reaches the physical camera, without resizing it. */
internal fun lunarisBarCameraClearance(
    left: Float,
    right: Float,
    camera: Rect,
    onRight: Boolean,
    fadeDistance: Float,
): Float {
    val distance = if (onRight) left - camera.right else camera.left - right
    return lunarisBarCollisionEase(distance / fadeDistance.coerceAtLeast(1f))
}

/** Follow only horizontal gestures which are actually configured to page. */
internal fun lunarisBarSwipePageStep(
    settings: com.android.internal.util.lunaris.LunarisBarSettings,
    x: Float,
    y: Float,
): Int {
    if (kotlin.math.abs(x) <= kotlin.math.abs(y) || x == 0f) return 0
    val action = if (x < 0f) settings.text("gesture_swipe_left", "next_card")
        else settings.text("gesture_swipe_right", "previous_card")
    return when (action) {
        "next_card" -> 1
        "previous_card" -> -1
        else -> 0
    }
}
