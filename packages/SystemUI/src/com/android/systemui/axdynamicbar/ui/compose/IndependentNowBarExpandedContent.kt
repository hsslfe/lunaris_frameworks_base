@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.android.systemui.axdynamicbar.ui.compose

import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable

import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.animation.AnimatedVisibilityScope

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.AvTimer
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import kotlin.math.cos
import kotlin.math.sin
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.android.systemui.media.controls.shared.MediaSeekBarSettings
import com.android.systemui.media.controls.shared.MediaSeekBarStyle
import com.android.systemui.media.controls.ui.composable.StyledMediaSeekBar
import com.android.systemui.axdynamicbar.shared.IslandActions
import com.android.systemui.common.shared.colors.SurfaceEffectColors
import com.android.systemui.common.ui.drawable.CosTileBorderDrawable
import com.android.systemui.res.R
import com.android.systemui.islandevents.model.IslandEvent
import com.android.systemui.islandevents.model.RecordingState
import com.android.systemui.axdynamicbar.shared.*
import com.android.systemui.haptics.slider.compose.ui.SliderHapticsViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop

private val LocalExpandedCosTileBackground = compositionLocalOf { false }

private val KeyguardMediaMaxHeight = 640.dp
private val KeyguardMediaArtworkMaxSize = 340.dp

/**
 * A media application may recreate Drawable wrappers on every playback-state
 * update. Using those wrappers as Crossfade targets causes the album and its
 * blurred background to flicker even when the track has not changed.
 *
 * Keep one valid artwork snapshot per displayed track (and media application),
 * including during pause/resume or temporary null-artwork updates. A genuine
 * track change produces a different key and still crossfades normally.
 */
internal data class KeyguardMediaArtworkFrame(
    val trackId: String,
    val drawable: Drawable?,
)

/** Ignore equivalent bitmap wrappers but allow a genuinely different cover to arrive late. */
private fun sameArtwork(first: Drawable?, second: Drawable?): Boolean {
    if (first === second) return true
    if (first !is BitmapDrawable || second !is BitmapDrawable) return false
    val a = first.bitmap ?: return false
    val b = second.bitmap ?: return false
    if (a === b) return true
    if (a.width != b.width || a.height != b.height ||
        a.width <= 0 || a.height <= 0) return false
    return try {
        for (yi in 0..4) {
            val y = yi * (a.height - 1) / 4
            for (xi in 0..4) {
                val x = xi * (a.width - 1) / 4
                if (a.getPixel(x, y) != b.getPixel(x, y)) return false
            }
        }
        true
    } catch (_: RuntimeException) {
        false
    }
}

@Composable
internal fun rememberKeyguardMediaArtwork(
    event: IslandEvent.Media,
): KeyguardMediaArtworkFrame {
    val observedTrack = "${event.packageName}|${event.track}"
    var lastTrack by remember { mutableStateOf(observedTrack) }
    if (event.track.isNotBlank() && lastTrack != observedTrack) {
        lastTrack = observedTrack
    }
    val trackId = if (event.track.isBlank()) lastTrack else observedTrack
    var stableFrame by remember {
        mutableStateOf(KeyguardMediaArtworkFrame(trackId, event.albumArt))
    }

    if (event.albumArt != null &&
        (stableFrame.trackId != trackId || !sameArtwork(stableFrame.drawable, event.albumArt))) {
        // Accept the correct cover even if it arrives after the next track title.
        // Equivalent bitmap wrappers will not retrigger the fade on pause/resume.
        stableFrame = KeyguardMediaArtworkFrame(trackId, event.albumArt)
    }
    LaunchedEffect(trackId, event.albumArt == null) {
        if (event.albumArt == null && stableFrame.trackId != trackId) {
            // Some players publish track metadata before the matching image.
            // Retain the previous image briefly, then fall back if the new
            // track genuinely has no artwork. This is one delay, not polling.
            delay(280L)
            if (stableFrame.trackId != trackId) {
                stableFrame = KeyguardMediaArtworkFrame(trackId, null)
            }
        }
    }
    return stableFrame
}

@Composable
internal fun AnimatedVisibilityScope.IndependentNowBarExpandedContent(
    event: IslandEvent,
    allEvents: List<IslandEvent>,
    interactor: IslandActions,
    onCollapse: () -> Unit,
    onOpenNotification: (IslandEvent.Notification) -> Unit,
    hapticsViewModelFactory: SliderHapticsViewModel.Factory,
    cosTileBackground: Boolean = false,
    hideNotificationContent: Boolean = false,
) {
    if (event is IslandEvent.KeyguardIndication ||
        event is IslandEvent.AppSwitch ||
        event is IslandEvent.AospChip
    ) {
        LaunchedEffect(Unit) { onCollapse() }
        return
    }

    val view = LocalView.current
    // Animate the card, not the full-screen touch-dismiss surface. Scaling
    // that surface exposes the wallpaper at the screen edges during expansion.
    val cardMotion = Modifier.animateEnterExit(
        enter = pillPanelEnter(TransformOrigin.Center, edge = 1),
        exit = pillPanelExit(TransformOrigin.Center, edge = 1),
    )
    Box(
        modifier = Modifier
            .fillMaxSize()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onCollapse,
            )
            .pointerInput(view) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    val parent = view.parent
                    parent?.requestDisallowInterceptTouchEvent(true)
                    try {
                        do {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                        } while (event.changes.any { it.pressed })
                    } finally {
                        parent?.requestDisallowInterceptTouchEvent(false)
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        if (event is IslandEvent.Media) {
            KeyguardMediaPanel(
                event, interactor, Modifier.align(Alignment.BottomCenter).then(cardMotion),
            )
        } else {
            CompositionLocalProvider(
                LocalExpandedCosTileBackground provides
                    (cosTileBackground && event !is IslandEvent.NowPlaying)
            ) {
                Box(modifier = cardMotion, contentAlignment = Alignment.Center) {
                    when (event) {
                        is IslandEvent.Timer -> KeyguardTimerPanel(event, interactor)
                        is IslandEvent.Stopwatch -> KeyguardStopwatchPanel(event, interactor)
                        is IslandEvent.AudioRecording -> KeyguardAudioRecordingPanel(event, interactor)
                        is IslandEvent.Notification -> {
                            // Never retain private content from the collapsing panel snapshot.
                            val current = allEvents.firstOrNull { it.id == event.id } as? IslandEvent.Notification
                            if (current != null) {
                                KeyguardNotificationPanel(current, onOpenNotification, hideNotificationContent)
                            } else {
                                LaunchedEffect(event.id) { onCollapse() }
                            }
                        }
                        else -> KeyguardGenericPanel(event, interactor, hapticsViewModelFactory)
                    }
                }
            }
        }
    }
}

@Composable
private fun ProgressRing(
    progress: Float,
    color: Color,
    modifier: Modifier = Modifier,
    trackColor: Color = color.copy(alpha = AlphaFaint),
    strokeWidth: Dp = 10.dp,
    handleRadius: Dp = 8.dp,
) {
    Canvas(modifier = modifier) {
        val stroke = strokeWidth.toPx()
        val handle = handleRadius.toPx()
        val pad = handle.coerceAtLeast(stroke / 2)
        val arcSize = Size(size.width - pad * 2, size.height - pad * 2)
        val topLeft = Offset(pad, pad)
        drawArc(
            color = trackColor,
            startAngle = -90f,
            sweepAngle = 360f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = Stroke(width = stroke, cap = StrokeCap.Round),
        )
        if (progress > 0f) {
            val sweep = 360f * progress
            drawArc(
                color = color,
                startAngle = -90f,
                sweepAngle = sweep,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = stroke, cap = StrokeCap.Round),
            )
            val angleRad = Math.toRadians((-90.0 + sweep)).toFloat()
            val cx = size.width / 2 + (arcSize.width / 2) * cos(angleRad)
            val cy = size.height / 2 + (arcSize.height / 2) * sin(angleRad)
            drawCircle(color = color, radius = handle, center = Offset(cx, cy))
        }
    }
}

@Composable
private fun KeyguardPanelSurface(content: @Composable () -> Unit) {
    val cos = LocalExpandedCosTileBackground.current
    val context = LocalContext.current
    val surface = if (cos) Color(SurfaceEffectColors.surfaceEffect2(context)) else CardBg
    Box(
        modifier = Modifier
            .widthIn(max = ExpandedMaxWidth)
            .fillMaxWidth()
            .padding(horizontal = SpaceSection)
            .clip(ShapeXl)
            .then(if (cos) Modifier.drawWithCache {
                // Adapt the existing QS/notification border drawable to Compose.
                val border = CosTileBorderDrawable(density).apply {
                    setCornerRadius(RadiusXl.toPx())
                    setBounds(0, 0, size.width.toInt(), size.height.toInt())
                }
                onDrawWithContent {
                    drawContent()
                    drawIntoCanvas { border.draw(it.nativeCanvas) }
                }
            } else Modifier.border(1.dp, CardBorderBrush, ShapeXl))
            .islandBlur(cornerRadius = RadiusXl, fallbackColor = surface)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {},
            ),
    ) {
        content()
    }
}

@Composable
private fun TonalBanner(
    colors: IslandColorScheme,
    content: @Composable () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(ShapeLg)
            .background(colors.tonal)
            .padding(horizontal = SpaceXxl, vertical = SpaceLg),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(SpaceMd),
    ) {
        content()
    }
}

@Composable
private fun BoxScope.KeyguardMediaBackdropOverlay(accent: Color) {
    Box(
        modifier = Modifier
            .matchParentSize()
            .background(
                Brush.verticalGradient(
                    0f to Color.Black.copy(alpha = 0.30f),
                    0.45f to Color.Black.copy(alpha = 0.55f),
                    1f to Color.Black.copy(alpha = 0.88f),
                )
            )
    )
    Box(
        modifier = Modifier
            .matchParentSize()
            .background(accent.copy(alpha = 0.08f))
    )
}

@Composable
private fun KeyguardMediaPanel(
    event: IslandEvent.Media,
    interactor: IslandActions,
    modifier: Modifier,
) {
    val context = LocalContext.current
    val styleKey = MediaSeekBarStyle.NOW_BAR_SETTING
    val seekBarStyle by remember(context) {
        MediaSeekBarSettings.observe(context, styleKey)
    }.collectAsStateWithLifecycle(
        initialValue = remember(context) { MediaSeekBarSettings.read(context, styleKey) }
    )
    // Reserve the same space during transient metadata gaps between songs.
    val seekHeight = if (seekBarStyle == MediaSeekBarStyle.DEFAULT) SpaceSection else 34.dp
    val artworkFrame = rememberKeyguardMediaArtwork(event)
    val colors = rememberMediaColors(event.copy(albumArt = artworkFrame.drawable), useAlbumArt = true)
    val motionScheme = MaterialTheme.motionScheme

    BoxWithConstraints(
        modifier = modifier
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            .widthIn(max = ExpandedMaxWidth)
            .fillMaxWidth()
            .padding(horizontal = SpaceSection, vertical = SpaceLg)
            .heightIn(max = KeyguardMediaMaxHeight)
            .clip(ShapeXl)
            .background(CardBg)
            .border(1.dp, CardBorderBrush, ShapeXl)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {},
            ),
    ) {
        val compact = maxHeight < 400.dp
        val panelPadding = if (compact) SpaceLg else SpaceSection
        val sectionSpacing = if (compact) SpaceMd else SpaceLg

        Crossfade(
            targetState = artworkFrame,
            modifier = Modifier.matchParentSize(),
            animationSpec = motionScheme.defaultEffectsSpec(),
            label = "kg_media_backdrop",
        ) { frame ->
            val art = frame.drawable
            Box(modifier = Modifier.fillMaxSize()) {
                if (art != null) {
                    Image(
                        bitmap = art.toSquareScaledBitmap(350.dp),
                        contentDescription = null,
                        modifier = Modifier
                            .matchParentSize()
                            .graphicsLayer {
                                scaleX = 1.15f
                                scaleY = 1.15f
                            }
                            .blur(32.dp),
                        contentScale = ContentScale.Crop,
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .matchParentSize()
                            .background(Brush.verticalGradient(listOf(colors.tonal, CardBg)))
                    )
                }

            }
        }
        // Keep the tint stable while the two artwork frames crossfade underneath.
        KeyguardMediaBackdropOverlay(colors.accent)

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(panelPadding),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // Measure the controls first, then fit a square into the remaining height.
            // Do not fill the slot: surplus height would leave a gap below the artwork.
            BoxWithConstraints(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                Crossfade(
                    targetState = artworkFrame,
                    modifier = Modifier.size(minOf(maxWidth, maxHeight, KeyguardMediaArtworkMaxSize)),
                    animationSpec = motionScheme.defaultEffectsSpec(),
                    label = "kg_media_album_art",
                ) { frame ->
                    val art = frame.drawable
                    if (art != null) {
                        Image(
                            bitmap = art.toSquareScaledBitmap(KeyguardMediaArtworkMaxSize),
                            contentDescription = null,
                            modifier = Modifier
                                .fillMaxSize()
                                .clip(ShapeLg),
                            contentScale = ContentScale.Crop,
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .clip(ShapeLg)
                                .background(colors.tonal),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Filled.MusicNote,
                                null,
                                tint = colors.accent.copy(alpha = AlphaDisabled),
                                modifier = Modifier.size(SpacePanelLarge),
                            )
                        }
                    }
                }
            }

            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Spacer(Modifier.height(sectionSpacing))

                val trackText = event.track.ifEmpty { stringResource(R.string.ax_dynamic_bar_now_playing) }
                AnimatedContent(
                    targetState = trackText,
                    transitionSpec = {
                        fadeIn(motionScheme.defaultEffectsSpec()) togetherWith
                            fadeOut(motionScheme.fastEffectsSpec()) using
                            SizeTransform(clip = false)
                    },
                    label = "kg_media_track",
                ) { title ->
                    Text(
                        title,
                        color = Color.White,
                        style = if (compact) MaterialTheme.typography.titleMedium
                            else MaterialTheme.typography.titleLarge,
                        textAlign = TextAlign.Center,
                        maxLines = if (compact) 1 else 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                if (event.artist.isNotEmpty()) {
                    Spacer(Modifier.height(SpaceMd))
                    AnimatedContent(
                        targetState = event.artist,
                        transitionSpec = {
                            fadeIn(motionScheme.defaultEffectsSpec()) togetherWith
                                fadeOut(motionScheme.fastEffectsSpec()) using
                                SizeTransform(clip = false)
                        },
                        label = "kg_media_artist",
                    ) { artist ->
                        Text(
                            artist,
                            color = Color.White.copy(alpha = AlphaSecondary),
                            style = MaterialTheme.typography.bodyMedium,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                Spacer(Modifier.height(sectionSpacing))

                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, CardBorderBrush, ShapeCard),
                    shape = ShapeCard,
                    color = Color.Black.copy(alpha = 0.22f),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = panelPadding, vertical = sectionSpacing),
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                modifier = Modifier.weight(1f),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(SpaceMd),
                            ) {
                                event.appIcon?.let { icon ->
                                    Image(
                                        bitmap = icon.toScaledBitmap(SizeIconSm),
                                        contentDescription = null,
                                        modifier = Modifier.size(SizeIconSm).clip(ShapeXs),
                                        colorFilter = ColorFilter.tint(colors.accent),
                                    )
                                } ?: Icon(
                                    Icons.Filled.MusicNote,
                                    null,
                                    tint = colors.accent,
                                    modifier = Modifier.size(SizeIconSm),
                                )
                                Text(
                                    event.outputDeviceName.ifBlank {
                                        stringResource(R.string.ax_dynamic_bar_now_playing)
                                    },
                                    color = colors.accent,
                                    style = MaterialTheme.typography.labelMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }

                            Surface(
                                onClick = {
                                    interactor.openMediaOutputSwitcher()
                                    interactor.collapseIsland()
                                },
                                shape = ShapeChip,
                                color = colors.accent.copy(alpha = AlphaSubtle),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = SpaceLg, vertical = SpaceSm),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(SpaceXs),
                                ) {
                                    Icon(
                                        Icons.Filled.VolumeUp,
                                        stringResource(R.string.ax_dynamic_bar_output),
                                        tint = colors.accent,
                                        modifier = Modifier.size(SizeIconSm),
                                    )
                                }
                            }
                        }

                        // Some media apps briefly report duration = 0 when
                        // advancing tracks. Without the progress row the panel
                        // shrinks, then bounces back when metadata arrives.
                        // Remember whether this app has displayed a seek bar,
                        // but do not show stale progress or allow seeking while
                        // the current duration is unknown.
                        var hadSeekableMedia by remember(event.packageName) {
                            mutableStateOf(event.duration > 0L)
                        }
                        if (event.duration > 0L && !hadSeekableMedia) {
                            hadSeekableMedia = true
                        }

                        if (event.duration > 0L) {
                            Spacer(Modifier.height(SpaceMd))
                            val mediaProgress = rememberMediaProgress(event)
                            var isSeeking by remember(event.track, event.artist, event.duration) {
                                mutableStateOf(false)
                            }
                            var seekProgress by remember(event.track, event.artist, event.duration) {
                                mutableFloatStateOf(mediaProgress.progress)
                            }
                            if (!isSeeking) seekProgress = mediaProgress.progress
                            val displayMs =
                                if (isSeeking) (seekProgress * event.duration).toLong()
                                else mediaProgress.positionMs

                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(seekHeight)
                                    .pointerInput(interactor, event.track, event.artist, event.duration) {
                                        detectTapGestures { offset ->
                                            val f = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                                            seekProgress = f
                                            interactor.seekTo((f * event.duration).toLong())
                                        }
                                    }
                                    .pointerInput(interactor, event.track, event.artist, event.duration) {
                                        detectHorizontalDragGestures(
                                            onDragStart = { offset ->
                                                isSeeking = true
                                                seekProgress =
                                                    (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                                            },
                                            onDragEnd = {
                                                isSeeking = false
                                                interactor.seekTo((seekProgress * event.duration).toLong())
                                            },
                                            onDragCancel = { isSeeking = false },
                                            onHorizontalDrag = { change, _ ->
                                                seekProgress =
                                                    (change.position.x / size.width.toFloat()).coerceIn(0f, 1f)
                                                change.consume()
                                            },
                                        )
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                if (seekBarStyle == MediaSeekBarStyle.DEFAULT) {
                                    LinearWavyProgressIndicator(
                                        progress = { seekProgress },
                                        modifier = Modifier.fillMaxWidth(),
                                        color = colors.accent,
                                        trackColor = colors.accent.copy(alpha = AlphaSubtle),
                                        amplitude = { if (event.isPlaying) 1f else 0f },
                                    )
                                } else {
                                    // The parent handles taps and drags, including seek on release.
                                    StyledMediaSeekBar(
                                        style = seekBarStyle,
                                        artwork = artworkFrame.drawable,
                                        positionMs = displayMs,
                                        durationMs = event.duration,
                                        isPlaying = event.isPlaying,
                                        isScrubbing = isSeeking,
                                        modifier = Modifier.fillMaxSize(),
                                        contentColor = colors.accent.toArgb(),
                                    )
                                }
                            }

                            Spacer(Modifier.height(SpaceXs))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    formatElapsedTime(displayMs),
                                    color = Color.White.copy(alpha = AlphaSecondary),
                                    style = MaterialTheme.typography.labelSmall,
                                )
                                Text(
                                    formatElapsedTime(event.duration),
                                    color = Color.White.copy(alpha = AlphaSecondary),
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            }
                        } else if (hadSeekableMedia) {
                            // Reserve the identical progress-row height during
                            // a metadata gap. This is invisible, not seekable,
                            // and keeps Now Bar artwork, controls and card still.
                            Spacer(Modifier.height(SpaceMd))
                            Spacer(Modifier.height(seekHeight))
                            Spacer(Modifier.height(SpaceXs))
                            Row(
                                modifier = Modifier.fillMaxWidth().clearAndSetSemantics {},
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    "00:00",
                                    color = Color.Transparent,
                                    style = MaterialTheme.typography.labelSmall,
                                )
                                Text(
                                    "00:00",
                                    color = Color.Transparent,
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            }
                        }

                        Spacer(Modifier.height(SpaceMd))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            var customAction1ToggleCount by remember { mutableIntStateOf(0) }
                            var prevToggleCount by remember { mutableIntStateOf(0) }
                            var playPauseToggleCount by remember { mutableIntStateOf(0) }
                            var nextToggleCount by remember { mutableIntStateOf(0) }
                            var customAction2ToggleCount by remember { mutableIntStateOf(0) }
                            IconButton(
                                onClick = {
                                    event.customActions.firstOrNull()?.let {
                                        interactor.sendCustomAction(it.action)
                                    }
                                    customAction1ToggleCount++
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .size(SizeButtonLg)
                                    .squishAnimation(customAction1ToggleCount),
                            ) {
                                val ca = event.customActions.firstOrNull()
                                if (ca != null) {
                                    CustomActionIcon(ca, tint = colors.accent, modifier = Modifier.size(SizeIconMd))
                                } else {
                                    Icon(
                                        Icons.Filled.Shuffle,
                                        stringResource(R.string.ax_dynamic_bar_shuffle),
                                        tint = colors.accent.copy(alpha = AlphaDisabled),
                                        modifier = Modifier.size(SizeIconMd),
                                    )
                                }
                            }

                            IconButton(
                                onClick = {
                                    interactor.skipPrev()
                                    prevToggleCount++
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .size(SizeButtonLg)
                                    .squishAnimation(prevToggleCount),
                            ) {
                                Icon(
                                    Icons.Filled.SkipPrevious,
                                    stringResource(R.string.ax_dynamic_bar_previous),
                                    tint = colors.accent,
                                    modifier = Modifier.size(SizeIconMd),
                                )
                            }

                            Surface(
                                onClick = {
                                    interactor.togglePlayPause()
                                    playPauseToggleCount++
                                },
                                modifier = Modifier
                                    .size(SizeButtonLg)
                                    .squishAnimation(playPauseToggleCount),
                                shape = CircleShape,
                                color = colors.accent,
                            ) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier.fillMaxSize(),
                                ) {
                                    AnimatedContent(
                                        targetState = event.isPlaying,
                                        transitionSpec = {
                                            fadeIn(motionScheme.defaultEffectsSpec()) togetherWith
                                                fadeOut(motionScheme.fastEffectsSpec())
                                        },
                                        label = "kg_media_playpause",
                                    ) { playing ->
                                        Icon(
                                            if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                            if (playing) stringResource(R.string.ax_dynamic_bar_pause)
                                            else stringResource(R.string.ax_dynamic_bar_play),
                                            tint = colors.onAccent,
                                            modifier = Modifier.size(SizeIconMd),
                                        )
                                    }
                                }
                            }

                            IconButton(
                                onClick = {
                                    interactor.skipNext()
                                    nextToggleCount++
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .size(SizeButtonLg)
                                    .squishAnimation(nextToggleCount),
                            ) {
                                Icon(
                                    Icons.Filled.SkipNext,
                                    stringResource(R.string.ax_dynamic_bar_next),
                                    tint = colors.accent,
                                    modifier = Modifier.size(SizeIconMd),
                                )
                            }

                            IconButton(
                                onClick = {
                                    event.customActions.getOrNull(1)?.let {
                                        interactor.sendCustomAction(it.action)
                                    }
                                    customAction2ToggleCount++
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .size(SizeButtonLg)
                                    .squishAnimation(customAction2ToggleCount),
                            ) {
                                val ca = event.customActions.getOrNull(1)
                                if (ca != null) {
                                    CustomActionIcon(ca, tint = colors.accent, modifier = Modifier.size(SizeIconMd))
                                } else {
                                    Icon(
                                        Icons.Filled.Shuffle,
                                        stringResource(R.string.ax_dynamic_bar_shuffle),
                                        tint = colors.accent.copy(alpha = AlphaDisabled),
                                        modifier = Modifier.size(SizeIconMd),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun KeyguardTimerPanel(event: IslandEvent.Timer, interactor: IslandActions) {
    val context = LocalContext.current
    val colors = rememberIslandColors(event)
    var remainingMs by remember(event.endTimeMs) {
        mutableLongStateOf((event.endTimeMs - System.currentTimeMillis()).coerceAtLeast(0L))
    }
    if (!event.isPaused) {
        LaunchedEffect(event.endTimeMs) {
            while (remainingMs > 0L) {
                delay(500)
                remainingMs = (event.endTimeMs - System.currentTimeMillis()).coerceAtLeast(0L)
            }
        }
    }

    val elapsedFraction = if (event.originalDurationMs > 0L)
        (remainingMs.toFloat() / event.originalDurationMs).coerceIn(0f, 1f)
    else 0f

    val pulseTransition = rememberInfiniteTransition(label = "timer_pulse")
    val pulseScale by pulseTransition.animateFloat(
        initialValue = 1f, targetValue = if (remainingMs < 10_000L) 1.06f else 1f,
        animationSpec = infiniteRepeatable(tween(500), RepeatMode.Reverse),
        label = "timer_pulse_scale",
    )

    KeyguardPanelSurface { Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(SpaceSection),
        verticalArrangement = Arrangement.spacedBy(SpaceXxl),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        TonalBanner(colors) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(colors.accent.copy(alpha = AlphaSubtle)),
                contentAlignment = Alignment.Center,
            ) {
                eventStyleFor(event).icon?.let { Icon(it, null, tint = colors.accent, modifier = Modifier.size(18.dp)) }
            }
            Text(
                event.label.ifEmpty { stringResource(R.string.ax_dynamic_bar_timer) }.uppercase(),
                color = colors.accent,
                style = MaterialTheme.typography.labelMedium,
            )
        }

        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(SizeAlbumLg)
                .graphicsLayer { scaleX = pulseScale; scaleY = pulseScale },
        ) {
            ProgressRing(
                progress = elapsedFraction,
                color = colors.accent,
                modifier = Modifier.fillMaxSize(),
            )
            Text(
                if (event.isPaused) stringResource(R.string.ax_dynamic_bar_paused) else formatCountdownLong(remainingMs),
                color = OnCardText,
                style = MaterialTheme.typography.displayMedium,
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(SpaceLg),
        ) {
            val toggleAction = event.actions.firstOrNull()
            if (toggleAction != null) {
                ExpressivePillButton(
                    label = if (event.isPaused) stringResource(R.string.ax_dynamic_bar_resume) else stringResource(R.string.ax_dynamic_bar_pause),
                    icon = if (event.isPaused) Icons.Filled.PlayArrow else Icons.Filled.Pause,
                    contentColor = colors.onAccent,
                    backgroundColor = colors.accent,
                    modifier = Modifier.weight(1f),
                    onClick = { toggleAction.action.actionIntent?.sendWithBal(context) },
                )
            }
            ExpressivePillButton(
                label = stringResource(R.string.ax_dynamic_bar_dismiss),
                icon = Icons.Filled.Stop,
                contentColor = colors.accent,
                backgroundColor = colors.tonal,
                modifier = Modifier.weight(1f),
                onClick = { interactor.dismissEvent(event) },
            )
        }
    }
}
}

@Composable
private fun KeyguardStopwatchPanel(event: IslandEvent.Stopwatch, interactor: IslandActions) {
    val context = LocalContext.current
    val colors = rememberIslandColors(event)
    var elapsedMs by remember(event.startTimeMs) {
        mutableLongStateOf((System.currentTimeMillis() - event.startTimeMs).coerceAtLeast(0L))
    }
    if (event.isRunning) {
        LaunchedEffect(event.startTimeMs) {
            while (true) {
                delay(200)
                elapsedMs = (System.currentTimeMillis() - event.startTimeMs).coerceAtLeast(0L)
            }
        }
    }

    val secFraction = if (event.isRunning) (elapsedMs % 60000) / 60000f else 0f

    KeyguardPanelSurface { Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(SpaceSection),
        verticalArrangement = Arrangement.spacedBy(SpaceXxl),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        TonalBanner(colors) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(colors.accent.copy(alpha = AlphaSubtle)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Filled.AvTimer, null, tint = colors.accent, modifier = Modifier.size(18.dp))
            }
            Text(
                event.label.ifEmpty { stringResource(R.string.ax_dynamic_bar_stopwatch) }.uppercase(),
                color = colors.accent,
                style = MaterialTheme.typography.labelMedium,
            )
        }

        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(SizeAlbumLg)) {
            ProgressRing(
                progress = secFraction,
                color = colors.accent,
                modifier = Modifier.fillMaxSize(),
            )
            Text(
                if (event.isRunning) formatStopwatch(elapsedMs) else stringResource(R.string.ax_dynamic_bar_paused),
                color = OnCardText,
                style = MaterialTheme.typography.displayMedium,
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(SpaceLg),
        ) {
            val toggleAction = event.actions.firstOrNull()
            if (toggleAction != null) {
                ExpressivePillButton(
                    label = if (event.isRunning) stringResource(R.string.ax_dynamic_bar_pause) else stringResource(R.string.ax_dynamic_bar_resume),
                    icon = if (event.isRunning) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    contentColor = colors.onAccent,
                    backgroundColor = colors.accent,
                    modifier = Modifier.weight(1f),
                    onClick = { toggleAction.action.actionIntent?.sendWithBal(context) },
                )
            }
            ExpressivePillButton(
                label = stringResource(R.string.ax_dynamic_bar_reset),
                icon = Icons.Filled.Stop,
                contentColor = colors.accent,
                backgroundColor = colors.tonal,
                modifier = Modifier.weight(1f),
                onClick = { interactor.dismissEvent(event) },
            )
        }
    }
}
}

@Composable
private fun KeyguardAudioRecordingPanel(event: IslandEvent.AudioRecording, interactor: IslandActions) {
    val context = LocalContext.current
    val colors = rememberIslandColors(event)
    var elapsedMs by remember { mutableLongStateOf(0L) }
    LaunchedEffect(event.startTimeMs, event.state, event.pausedDurationMs) {
        if (event.state == RecordingState.RECORDING) {
            while (true) {
                elapsedMs = (System.currentTimeMillis() - event.startTimeMs - event.pausedDurationMs)
                    .coerceAtLeast(0L)
                delay(1000)
            }
        } else {
            elapsedMs = (System.currentTimeMillis() - event.startTimeMs - event.pausedDurationMs)
                .coerceAtLeast(0L)
        }
    }

    val isRecording = event.state == RecordingState.RECORDING

    KeyguardPanelSurface { Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(SpaceSection),
        verticalArrangement = Arrangement.spacedBy(SpaceXxl),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        TonalBanner(colors) {
            if (isRecording) PulsingDot(color = colors.accent, size = SpaceMd)
            Icon(Icons.Filled.Mic, null, tint = colors.accent, modifier = Modifier.size(SizeIconSm))
            Text(
                when (event.state) {
                    RecordingState.RECORDING -> stringResource(R.string.ax_dynamic_bar_recording)
                    RecordingState.PAUSED -> stringResource(R.string.ax_dynamic_bar_paused)
                    RecordingState.SAVED -> stringResource(R.string.ax_dynamic_bar_saved)
                }.uppercase(),
                color = colors.accent,
                style = MaterialTheme.typography.labelMedium,
            )
        }

        Text(
            formatElapsedTime(elapsedMs),
            color = OnCardText,
            style = MaterialTheme.typography.displayLarge,
        )

        if (isRecording) {
            LinearWavyProgressIndicator(
                modifier = Modifier.fillMaxWidth().clip(ShapeChip),
                color = colors.accent,
                trackColor = colors.accent.copy(alpha = AlphaFaint),
            )
        } else {
            LinearWavyProgressIndicator(
                progress = { 0f },
                modifier = Modifier.fillMaxWidth().clip(ShapeChip),
                color = colors.accent.copy(alpha = AlphaDisabled),
                trackColor = colors.accent.copy(alpha = AlphaFaint),
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(SpaceLg),
        ) {
            val classifiedActions = remember(event.actions, context) {
                event.actions.map { action ->
                    val pkg = action.action.actionIntent?.creatorPackage ?: context.packageName
                    action to action.action.classify(context, pkg)
                }
            }
            val pauseResume = classifiedActions.firstOrNull { (_, kind) ->
                kind == NotificationActionType.PAUSE || kind == NotificationActionType.RESUME
            }?.first
            val stop = classifiedActions.firstOrNull { (_, kind) ->
                kind == NotificationActionType.STOP || kind == NotificationActionType.DELETE
            }?.first
            if (pauseResume != null) {
                ExpressivePillButton(
                    label = if (isRecording) stringResource(R.string.ax_dynamic_bar_pause) else stringResource(R.string.ax_dynamic_bar_resume),
                    icon = if (isRecording) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    contentColor = colors.onAccent,
                    backgroundColor = colors.accent,
                    modifier = Modifier.weight(1f),
                    onClick = { pauseResume.action.actionIntent?.sendWithBal(context) },
                )
            }
            ExpressivePillButton(
                label = stringResource(R.string.ax_dynamic_bar_stop),
                icon = Icons.Filled.Stop,
                contentColor = colors.accent,
                backgroundColor = colors.tonal,
                modifier = Modifier.weight(1f),
                onClick = {
                    if (stop != null) {
                        stop.action.actionIntent?.sendWithBal(context)
                        interactor.collapseIsland()
                    } else {
                        interactor.dismissEvent(event)
                    }
                },
            )
        }
    }
}
}

@Composable
private fun KeyguardNotificationPanel(
    event: IslandEvent.Notification,
    onOpenNotification: (IslandEvent.Notification) -> Unit,
    hideNotificationContent: Boolean,
) {
    val colors = rememberIslandColors(event)
    val privatePreview = hideNotificationContent
    val appName = event.appName.ifBlank { stringResource(R.string.ax_dynamic_bar_notification) }
    val title = if (privatePreview || event.isRedacted) appName else
        event.senderName?.takeIf { event.isConversation && it.isNotBlank() }
            ?: event.title?.takeIf { it.isNotBlank() } ?: appName
    val message = if (privatePreview) stringResource(R.string.now_bar_new_message)
        else if (event.isRedacted) stringResource(R.string.ax_dynamic_bar_sensitive_content)
        else event.text?.takeIf { it.isNotBlank() && it != title }

    KeyguardPanelSurface {
        Column(
            modifier = Modifier.fillMaxWidth().padding(SpaceSection),
            verticalArrangement = Arrangement.spacedBy(SpaceLg),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(SpaceMd),
            ) {
                KeyguardNotificationPillIcon(event, colors.accent, MaterialTheme.colorScheme.onSurface, 44.dp, hideAvatar = privatePreview)
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        appName,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (title != appName) {
                        Text(
                            title,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (privatePreview) {
                    Icon(
                        Icons.Filled.Lock,
                        contentDescription = stringResource(R.string.ax_dynamic_bar_sensitive_content),
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (!message.isNullOrBlank()) {
                Text(
                    message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 6,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            // Do not inflate private RemoteViews or run reply/action intents on keyguard.
            if (event.sbn.notification?.contentIntent != null) {
                ExpressivePillButton(
                    label = stringResource(R.string.ax_dynamic_bar_open),
                    contentColor = colors.onAccent,
                    backgroundColor = colors.accent,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { onOpenNotification(event) },
                )
            }
        }
    }
}

@Composable
private fun KeyguardGenericPanel(
    event: IslandEvent,
    interactor: IslandActions,
    hapticsViewModelFactory: SliderHapticsViewModel.Factory,
) {
    val colors = rememberIslandColors(event)
        KeyguardPanelSurface { Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(SpaceSection),
            verticalArrangement = Arrangement.spacedBy(SpaceXxl),
        ) {
            ExpandedEventContent(event, interactor, hapticsViewModelFactory)

            ExpressivePillButton(
                label = stringResource(R.string.ax_dynamic_bar_dismiss),
                contentColor = colors.onAccent,
                backgroundColor = colors.accent,
                modifier = Modifier.fillMaxWidth(),
                onClick = { interactor.dismissEvent(event) },
            )
        }
    }
}

@Composable
private fun Modifier.squishAnimation(toggleCount: Int): Modifier {
    val scaleX = remember { Animatable(1f, visibilityThreshold = 0.01f) }
    val scaleY = remember { Animatable(1f, visibilityThreshold = 0.01f) }
    val currentToggleCount by rememberUpdatedState(toggleCount)
    LaunchedEffect(Unit) {
        snapshotFlow { currentToggleCount }
            .drop(1)
            .collectLatest {
                scaleX.snapTo(1f)
                scaleY.snapTo(1f)
                coroutineScope {
                    launch {
                        scaleX.animateTo(
                            targetValue = 1f,
                            animationSpec = keyframes {
                                durationMillis = 400
                                1.066f at 120 using FastOutSlowInEasing
                                0.967f at 260
                                1f at 400
                            },
                        )
                    }
                    launch {
                        scaleY.animateTo(
                            targetValue = 1f,
                            animationSpec = keyframes {
                                durationMillis = 400
                                0.945f at 120 using FastOutSlowInEasing
                                1.033f at 260
                                1f at 400
                            },
                        )
                    }
                }
            }
    }
    return this.graphicsLayer {
        this.scaleX = scaleX.value
        this.scaleY = scaleY.value
    }
}
