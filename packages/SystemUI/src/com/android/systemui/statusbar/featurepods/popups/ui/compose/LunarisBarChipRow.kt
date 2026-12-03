/* Copyright (C) 2026 Lunaris AOSP
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.statusbar.featurepods.popups.ui.compose

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth

internal const val LunarisBarCameraGap = "lunaris_camera_gap"

@Composable
internal fun LunarisBarChipRow(
    centerCamera: Boolean,
    spacing: Dp,
    companion: Boolean,
    modifier: Modifier = Modifier,
    cameraBounds: Rect? = null,
    content: @Composable () -> Unit,
) {
    if (!centerCamera) {
        Row(
            modifier = modifier,
            horizontalArrangement =
                if (companion) Arrangement.Center else Arrangement.spacedBy(spacing),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            content()
        }
        return
    }
    val cameraMotion = LocalLunarisBarCameraMotion.current
    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    Layout(
        content = content,
        modifier = if (cameraBounds != null) modifier.onGloballyPositioned {
            coordinates = it
        } else modifier,
    ) { measurables, constraints ->
        val gapIndex = measurables.indexOfFirst { it.layoutId == LunarisBarCameraGap }
        val childConstraints = constraints.copy(minWidth = 0, minHeight = 0)
        val gap = measurables[gapIndex].measure(childConstraints)
        val sideChildCount = maxOf(gapIndex, measurables.size - gapIndex - 1, 1)
        val space =
            spacing.roundToPx().coerceIn(0, (constraints.maxWidth - gap.width) / 2 / sideChildCount)
        val sideLimit = ((constraints.maxWidth - gap.width) / 2 - space).coerceAtLeast(0)
        fun measureSide(children: List<Measurable>, fromEnd: Boolean = false): List<Placeable> {
            var remaining =
                (sideLimit - space * (children.size - 1).coerceAtLeast(0)).coerceAtLeast(0)
            val ordered = if (fromEnd) children.asReversed() else children
            val measured =
                ordered.map { child ->
                    child.measure(childConstraints.copy(maxWidth = remaining)).also {
                        remaining = (remaining - it.width).coerceAtLeast(0)
                    }
                }
            return if (fromEnd) measured.asReversed() else measured
        }
        val start = measureSide(measurables.take(gapIndex))
        val end = measureSide(measurables.drop(gapIndex + 1), fromEnd = true)
        fun List<Placeable>.rowWidth() = sumOf { it.width } + space * (size - 1).coerceAtLeast(0)
        val sideWidth = maxOf(start.rowWidth(), end.rowWidth())
        val width = constraints.constrainWidth(2 * (sideWidth + space) + gap.width)
        val height = constraints.constrainHeight((start + gap + end).maxOf { it.height })
        layout(width, height) {
            val rtl = layoutDirection == LayoutDirection.Rtl
            val fadeDistance = minOf(8.dp.toPx(),
                ((gap.width - (cameraBounds?.width ?: 0f)) / 2f + space).coerceAtLeast(1f))
            fun placeSide(children: List<Placeable>, left: Int, atEnd: Boolean) {
                var x = left
                children.forEach { child ->
                    val y = (height - child.height) / 2
                    if (cameraBounds == null) {
                        child.placeRelative(x, y)
                    } else {
                        val physicalX = if (rtl) width - x - child.width else x
                        val onRight = atEnd != rtl
                        child.placeWithLayer(physicalX, y) {
                            // Read the shared motion state as well as the live
                            // layout coordinates; layer translations need not
                            // trigger a new measurement on every animation frame.
                            val moving = cameraMotion()
                            compositingStrategy = CompositingStrategy.ModulateAlpha
                            val position = coordinates
                            alpha = if (moving && position != null && position.isAttached) {
                                val a = position.localToWindow(Offset(physicalX.toFloat(), y.toFloat()))
                                val b = position.localToWindow(
                                    Offset((physicalX + child.width).toFloat(),
                                        (y + child.height).toFloat())
                                )
                                if (!a.x.isFinite() || !a.y.isFinite() ||
                                    !b.x.isFinite() || !b.y.isFinite()) 1f
                                else if (minOf(a.y, b.y) >= cameraBounds.bottom ||
                                    maxOf(a.y, b.y) <= cameraBounds.top) 1f
                                else lunarisBarCameraClearance(
                                    minOf(a.x, b.x), maxOf(a.x, b.x),
                                    cameraBounds, onRight, fadeDistance,
                                )
                            } else 1f
                        }
                    }
                    x += child.width + space
                }
            }
            placeSide(start, 0, false)
            gap.placeRelative((width - gap.width) / 2, (height - gap.height) / 2)
            placeSide(end, width - end.rowWidth(), true)
        }
    }
}
