/*
 * Copyright (C) 2024-2026 Lunaris AOSP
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

package com.android.systemui.statusbar.featurepods.popups.ui.compose

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.android.internal.util.lunaris.LunarisBarSettings
import com.android.systemui.statusbar.featurepods.popups.shared.model.PopupActionRole
import com.android.systemui.statusbar.featurepods.popups.ui.model.PopupChipId
import com.android.systemui.statusbar.featurepods.popups.ui.model.PopupContentModel
import com.android.systemui.statusbar.featurepods.popups.ui.model.SystemEventKind
import com.android.systemui.axdynamicbar.ui.compose.LocalSwipePageOpacity
import kotlin.math.min

internal data class LunarisBarSquircle(val radius: Dp) : Shape {
    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline {
        val r = min(with(density) { radius.toPx() }, size.minDimension / 2f)
        val h = r * 0.49477f
        val w = size.width
        val b = size.height
        return Outline.Generic(
            Path().apply {
                moveTo(r, 0f)
                lineTo(w - r, 0f)
                cubicTo(w - r + h, 0f, w, r - h, w, r)
                lineTo(w, b - r)
                cubicTo(w, b - r + h, w - r + h, b, w - r, b)
                lineTo(r, b)
                cubicTo(r - h, b, 0f, b - r + h, 0f, b - r)
                lineTo(0f, r)
                cubicTo(0f, r - h, r - h, 0f, r, 0f)
                close()
            }
        )
    }
}

internal fun lunarisBarExpandedRadiusDp(
    settings: LunarisBarSettings,
    content: PopupContentModel? = null,
    chipId: PopupChipId? = null,
): Dp {
    if (settings.isCustomRadius) {
        return settings.cornerRadius.dp
    }
    return when (content) {
        is PopupContentModel.Media -> 42.dp
        is PopupContentModel.ScreenRecord -> 44.dp
        is PopupContentModel.Alarm,
        is PopupContentModel.Stopwatch -> 44.dp
        is PopupContentModel.Flashlight,
        is PopupContentModel.Info,
        is PopupContentModel.LiveScore,
        is PopupContentModel.Utility -> 38.dp
        is PopupContentModel.SystemEvent ->
            when (content.kind) {
                SystemEventKind.Timer,
                SystemEventKind.Recording,
                SystemEventKind.Ringer,
                SystemEventKind.Dnd,
                SystemEventKind.Unlock,
                SystemEventKind.Hotspot,
                SystemEventKind.Vpn,
                SystemEventKind.NowPlaying -> 44.dp
                SystemEventKind.Bluetooth ->
                    if (content.bluetoothBatteries.isEmpty()) 44.dp else 38.dp
                SystemEventKind.Charging ->
                    if (content.chargingDetails.isEmpty()) 44.dp else 38.dp
                SystemEventKind.Call -> {
                    val isIncoming =
                        content.actions.any { it.role == PopupActionRole.AnswerCall }
                    if (isIncoming) 44.dp else 38.dp
                }
                SystemEventKind.Ongoing ->
                    if (content.live == null && (content.progress != null || content.indeterminate))
                        44.dp
                    else 38.dp
                SystemEventKind.Notification,
                SystemEventKind.RecentApps -> 38.dp
            }
        PopupContentModel.None -> 38.dp
        null -> 42.dp
    }
}

internal fun lunarisBarExpandedShape(
    settings: LunarisBarSettings,
    content: PopupContentModel? = null,
    chipId: PopupChipId? = null,
): Shape {
    val radius = lunarisBarExpandedRadiusDp(settings, content, chipId)
    if (!settings.isCustomRadius) {
        return RoundedCornerShape(radius)
    }
    return when (settings.expandedShape) {
        2 -> LunarisBarSquircle(radius)
        else -> RoundedCornerShape(radius)
    }
}

internal fun lunarisBarScaledShape(shape: Shape, width: Float, height: Float): Shape =
    object : Shape {
        override fun createOutline(
            size: Size,
            layoutDirection: LayoutDirection,
            density: Density,
        ): Outline {
            val outline = shape.createOutline(Size(width, height), layoutDirection, density)
            val path =
                Path().apply {
                    when (outline) {
                        is Outline.Generic -> addPath(outline.path)
                        is Outline.Rounded -> addRoundRect(outline.roundRect)
                        is Outline.Rectangle -> addRect(outline.rect)
                    }
                    transform(
                        Matrix().apply {
                            scale(
                                size.width / width.coerceAtLeast(1f),
                                size.height / height.coerceAtLeast(1f),
                            )
                        }
                    )
                }
            return Outline.Generic(path)
        }
    }

@Composable
internal fun LunarisBarSurface(
    modifier: Modifier = Modifier,
    mini: Boolean = false,
    resting: Boolean = false,
    shape: Shape = lunarisBarExpandedShape(LocalLunarisBarState.current.settings),
    background: (@Composable BoxScope.() -> Unit)? = null,
    blurAlpha: Float = 1f,
    restingProgress: Float? = null,
    drawOuterGlow: Boolean = true,
    outlineRotationOverride: State<Float>? = null,
    effectsActive: Boolean = true,
    content: @Composable BoxScope.() -> Unit,
) {
    val settings = LocalLunarisBarState.current.settings
    val colors = LocalLunarisBarColors.current
    val surfaceColor =
        if (resting) colors.miniSurface.copy(alpha = settings.collapsedOpacity)
        else if (mini) colors.miniSurface else colors.surface
    // Resolve the custom color at the drawing surface, after activity palette overrides.
    val customOutline = settings.outlineColor
    val outlineColor = if (customOutline != 0) Color(customOutline)
        else syncedMusicPalette(mini)?.theme?.outline ?: colors.outline
    // Idle borders keep their independent width and visibility settings.
    val restingOutline = if (customOutline != 0) outlineColor else surfaceColor
    val foreground = if (mini) colors.miniContent else colors.content
    val effects = rememberBarEffects(settings, mini, colors)
    val customBackground = effects.backgroundStyle != 0
    val blur = !customBackground && !mini && settings.enabled("capsule_blur", false)
    val elevation = if (settings.shadow(colors.dark)) settings.shadowElevation.dp else 0.dp
    val restBlend = restingProgress?.coerceIn(0f, 1f)?.takeIf { resting && mini }
    val blendedBorder =
        restBlend?.let {
            val floatingBorder = if (settings.outline(colors.dark)) settings.outlineWidth else 0f
            floatingBorder + (settings.collapsedBorder - floatingBorder) * it
        }
    val originalBorder =
        if (blendedBorder != null && blendedBorder > 0f)
            BorderStroke(blendedBorder.dp, lerp(outlineColor, restingOutline, restBlend!!))
        else if (restBlend != null) null
        else if (resting && settings.collapsedBorder > 0)
            BorderStroke(settings.collapsedBorder.dp, restingOutline)
        else if (!resting && settings.outline(colors.dark) && settings.outlineWidth > 0f)
            BorderStroke(settings.outlineWidth.dp, outlineColor)
        else null
    val effectWidth = if (restBlend != null)
        effects.outlineWidth + (settings.collapsedBorder - effects.outlineWidth) * restBlend
        else if (resting) settings.collapsedBorder.toFloat() else effects.outlineWidth
    val effectOpacity = if (restBlend != null)
        colors.miniSurface.alpha + (settings.collapsedOpacity - colors.miniSurface.alpha) * restBlend
        else surfaceColor.alpha
    val outlineRotation = if (effectsActive) {
        outlineRotationOverride ?: rememberBarOutlineRotation(effects, effectWidth)
    } else null
    val chipGlow = LocalBarChipGlow.current
    val glowModifier = when {
        !drawOuterGlow -> Modifier
        mini && chipGlow != null -> barWindowOuterGlow(chipGlow, effects, shape, outlineRotation)
        else -> Modifier.barOuterGlow(effects, shape, outlineRotation)
    }
    val swipePhase = LocalSwipePageOpacity.current
    Surface(
        modifier = modifier.then(if (mini) Modifier else Modifier.graphicsLayer {
            alpha = swipePhase().coerceIn(0f, 1f)
            compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.ModulateAlpha
        }).then(glowModifier),
        shape = shape,
        color =
            if (customBackground || background != null || blur) Color.Transparent
            else if (restBlend != null)
                lerp(
                    colors.miniSurface,
                    if (settings.collapsedBorder > 0) Color.Transparent else surfaceColor,
                    restBlend,
                )
            else if (resting && settings.collapsedBorder > 0) Color.Transparent else surfaceColor,
        contentColor = foreground,
        shadowElevation =
            if (restBlend != null) minOf(elevation, 4.dp) * (1f - restBlend)
            else if (resting) 0.dp else if (mini) minOf(elevation, 4.dp) else elevation,
        border = if (effects.outlineStyle == 0) originalBorder else null,
    ) {
        Box(propagateMinConstraints = true) {
            if (customBackground) {
                BarEffectBackground(
                    effects, surfaceColor, effectOpacity,
                    Modifier.matchParentSize(),
                )
            } else if (background != null) {
                background()
            } else if (blur) {
                PopupBlurBackground(
                    shape = shape,
                    overlayColor = surfaceColor.copy(alpha = surfaceColor.alpha * 0.62f).toArgb(),
                    fallbackColor = surfaceColor.toArgb(),
                    modifier = Modifier.matchParentSize(),
                    blurAlpha = blurAlpha,
                )
            }
            CompositionLocalProvider(
                LocalContentColor provides foreground,
                LocalInsidePagingSurface provides !mini,
            ) { content() }
            if (effectsActive && (effects.outlineStyle != 0 || effects.innerGlow)) {
                BarEffectOutline(
                    effects.copy(innerGlow = effects.innerGlow && (!resting || effectOpacity > 0f)),
                    shape, effectWidth, Modifier.matchParentSize(), outlineRotation,
                )
            }
        }
    }
}

// Some motion styles put the player inside the surface. Others use sibling layers.
internal val LocalInsidePagingSurface = androidx.compose.runtime.staticCompositionLocalOf { false }

/** Surface opacity already includes the page transition. */
@Composable
internal fun BoxScope.PagingMediaPopupBackground(shape: Shape) {
    val surfaceColor = LocalLunarisBarColors.current.surface
    Box(
        Modifier.matchParentSize().graphicsLayer {
            this.shape = shape
            clip = true
        }.drawBehind {
            // Keep a solid underlay while the artwork fades through the pinch.
            drawRect(surfaceColor)
        },
    ) {
        RedesignedMediaPopupBackground(shape)
    }
}
