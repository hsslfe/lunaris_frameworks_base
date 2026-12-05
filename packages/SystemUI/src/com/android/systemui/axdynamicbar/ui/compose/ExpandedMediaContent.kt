package com.android.systemui.axdynamicbar.ui.compose

import android.animation.ValueAnimator
import android.graphics.Paint
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.graphics.drawable.LayerDrawable
import android.util.TypedValue
import android.widget.SeekBar
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.keyframes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.android.systemui.axdynamicbar.shared.IslandActions
import com.android.systemui.islandevents.model.IslandEvent
import com.android.systemui.axdynamicbar.shared.*
import com.android.systemui.media.controls.shared.MediaSeekBarStyle
import com.android.systemui.media.remedia.shared.model.MediaPlayerAppearance
import com.android.systemui.media.remedia.shared.model.LockscreenMediaStyle
import com.android.systemui.common.shared.model.asIcon
import com.android.systemui.qs.panels.ui.media.MediaPlayerAppearanceBackground
import com.android.systemui.axdynamicbar.domain.AxDynamicBarInteractor
import com.android.systemui.media.controls.ui.drawable.MediaInteractionEffects
import com.android.systemui.media.controls.ui.drawable.SquigglyProgress
import com.android.systemui.res.R
import kotlinx.coroutines.delay
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.android.systemui.media.controls.ui.composable.StyledMediaSeekBar
import com.android.systemui.media.controls.ui.view.WaveformSeekBar
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop

private val AlbumArtSize = 64.dp
private val PlayPauseSize = 48.dp
private val ControlButtonSize = 40.dp
private val ControlIconSize = 22.dp
private val SeekBarHeight = 28.dp

internal val LocalStatusBarMediaAppearance = staticCompositionLocalOf { false }

private val AlbumNameColor = Color.White
private val ArtistNameColor = Color.White.copy(alpha = 0.8f)

/**
 * Status-bar media metadata may arrive in several callbacks. Keep valid visual data while
 * the session publishes the new cover/color; do not cache playback state or seek position.
 */
@Composable
private fun rememberStableDynamicBarVisuals(event: IslandEvent.Media): IslandEvent.Media {
    if (!LocalStatusBarMediaAppearance.current) return event
    // A different package is a different media source. Never retain its predecessor's art.
    val retainedArt = remember(event.packageName) { mutableStateOf<Drawable?>(null) }
    val retainedColor = remember(event.packageName) { mutableIntStateOf(0) }
    val incoming = event.albumArt?.takeUnless {
        it is BitmapDrawable && (it.bitmap == null || it.bitmap.isRecycled)
    }
    // BitmapDrawable wrappers may be recreated on position/playback updates.
    // Underlying pixels, not wrapper identity or playback progress, determine the key.
    val bitmap = (incoming as? BitmapDrawable)?.bitmap
    val stableIncoming = remember(bitmap ?: incoming, bitmap?.generationId) { incoming }
    val art = stableIncoming ?: retainedArt.value?.takeUnless {
        it is BitmapDrawable && (it.bitmap == null || it.bitmap.isRecycled)
    }
    val color = if (event.mediaColor != 0) event.mediaColor else retainedColor.intValue
    SideEffect {
        if (stableIncoming != null && retainedArt.value !== stableIncoming) {
            retainedArt.value = stableIncoming
        }
        if (event.mediaColor != 0) retainedColor.intValue = event.mediaColor
    }
    return event.copy(albumArt = art, mediaColor = color)
}

@Composable
internal fun MediaCard(event: IslandEvent.Media, interactor: IslandActions) {
    val statusBarMedia = LocalStatusBarMediaAppearance.current
    val visualEvent = rememberStableDynamicBarVisuals(event)
    val dynamicBar = interactor as? AxDynamicBarInteractor
    val selectedStyle = dynamicBar?.mediaPlayerStyle?.collectAsStateWithLifecycle()?.value
        ?: LockscreenMediaStyle.DEFAULT
    val style = if (statusBarMedia && selectedStyle == LockscreenMediaStyle.DEFAULT)
        LockscreenMediaStyle.ALBUM_ART else selectedStyle
    val appearance = dynamicBar?.mediaPlayerAppearance?.collectAsStateWithLifecycle()?.value
        ?: MediaPlayerAppearance.BLURRED_ALBUM_IMAGE
    val accent = rememberMediaColors(visualEvent).accent
    val artwork = remember(visualEvent.albumArt) { visualEvent.albumArt?.asIcon() }

    Surface(
        modifier = Modifier.fillMaxWidth().border(1.dp, CardBorderBrush, ShapeCard),
        shape = ShapeCard,
        color = CardBg,
    ) {
        Box(Modifier.fillMaxWidth()) {
            MediaPlayerAppearanceBackground(
                appearance = appearance,
                artwork = artwork,
                fallback = accent,
                track = if (statusBarMedia) event.packageName else Triple(event.id, event.track, event.artist),
                retainArtworkPalette = statusBarMedia,
                shape = ShapeCard,
                modifier = Modifier.matchParentSize(),
            )
            if (statusBarMedia) {
                MediaTrackWave(event, accent, style, 14.dp, Modifier.matchParentSize())
            }
            MediaExpandedContent(
                event = visualEvent,
                interactor = interactor,
                style = style,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            )
        }
    }
}

@Composable
internal fun MediaExpanded(
    event: IslandEvent.Media,
    interactor: IslandActions,
    modifier: Modifier = Modifier,
) {
    val statusBarMedia = LocalStatusBarMediaAppearance.current
    val visualEvent = rememberStableDynamicBarVisuals(event)
    val dynamicBar = interactor as? AxDynamicBarInteractor
    val selectedStyle = dynamicBar?.mediaPlayerStyle?.collectAsStateWithLifecycle()?.value
        ?: LockscreenMediaStyle.DEFAULT
    val style = if (statusBarMedia && selectedStyle == LockscreenMediaStyle.DEFAULT)
        LockscreenMediaStyle.ALBUM_ART else selectedStyle
    val appearance = dynamicBar?.mediaPlayerAppearance?.collectAsStateWithLifecycle()?.value
        ?: MediaPlayerAppearance.BLURRED_ALBUM_IMAGE
    val accent = rememberMediaColors(visualEvent).accent
    val artwork = remember(visualEvent.albumArt) { visualEvent.albumArt?.asIcon() }
    Box(modifier.fillMaxWidth().clip(ShapeCard)) {
        MediaPlayerAppearanceBackground(
            appearance = appearance,
            artwork = artwork,
            fallback = accent,
            track = if (statusBarMedia) event.packageName else Triple(event.id, event.track, event.artist),
            retainArtworkPalette = statusBarMedia,
            shape = ShapeCard,
            modifier = Modifier.matchParentSize(),
        )
        if (statusBarMedia) {
            MediaTrackWave(event, accent, style, 10.dp, Modifier.matchParentSize())
        }
        MediaExpandedContent(visualEvent, interactor, style, Modifier.padding(10.dp))
    }
}

@Composable
private fun MediaExpandedContent(
    event: IslandEvent.Media,
    interactor: IslandActions,
    style: LockscreenMediaStyle,
    modifier: Modifier = Modifier,
) {
    val seekBarStyle = (interactor as? AxDynamicBarInteractor)
        ?.mediaSeekBarStyle?.collectAsStateWithLifecycle()?.value ?: MediaSeekBarStyle.DEFAULT
    val accent = rememberMediaColors(event).accent
    if (style == LockscreenMediaStyle.ONE_UI) {
        Column(
            modifier = modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                event.appIcon?.let { icon ->
                    Image(
                        bitmap = icon.toScaledBitmap(SizeIconSm),
                        contentDescription = null,
                        modifier = Modifier.size(SizeIconSm).clip(ShapeXs),
                        colorFilter = ColorFilter.tint(Color.White),
                    )
                }
                Text(
                    stringResource(R.string.ax_dynamic_bar_now_playing),
                    color = ArtistNameColor,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f),
                )
                Surface(
                    onClick = {
                        interactor.openMediaOutputSwitcher()
                        interactor.collapseIsland()
                    },
                    shape = CircleShape,
                    color = accent.copy(alpha = AlphaSubtle),
                    modifier = Modifier.size(32.dp),
                ) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Icon(Icons.Filled.VolumeUp, null, tint = accent, modifier = Modifier.size(18.dp))
                    }
                }
            }
            Text(
                listOf(event.track.ifEmpty { stringResource(R.string.ax_dynamic_bar_now_playing) },
                    event.artist).filter { it.isNotBlank() }.joinToString(" · "),
                modifier = Modifier.fillMaxWidth().clickable {
                    interactor.openMediaApp()
                    interactor.collapseIsland()
                },
                color = AlbumNameColor,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            MediaSeekBar(event, interactor, accent, seekBarStyle)
            MediaControls(event, interactor, accent, style)
        }
        return
    }
    val artworkSize = when (style) {
        LockscreenMediaStyle.ALBUM_ART -> 76.dp
        LockscreenMediaStyle.ONE_UI -> 68.dp
        LockscreenMediaStyle.COS -> 56.dp
        else -> AlbumArtSize
    }
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().clickable {
                interactor.openMediaApp()
                interactor.collapseIsland()
            },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (LocalStatusBarMediaAppearance.current) {
                FlippingMediaArtwork(event, artworkSize, accent)
            } else {
                event.albumArt?.let { art ->
                    Image(
                        bitmap = art.toSquareScaledBitmap(artworkSize),
                        contentDescription = null,
                        modifier = Modifier.size(artworkSize).clip(ShapeLg),
                        contentScale = ContentScale.Crop,
                    )
                } ?: Box(
                    modifier = Modifier.size(artworkSize).clip(ShapeLg)
                        .background(accent.copy(alpha = AlphaFaint)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Filled.MusicNote, null, tint = accent, modifier = Modifier.size(30.dp))
                }
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    event.track.ifEmpty { stringResource(R.string.ax_dynamic_bar_now_playing) },
                    color = AlbumNameColor,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    event.artist,
                    color = ArtistNameColor,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            event.appIcon?.let { icon ->
                Image(
                    bitmap = icon.toScaledBitmap(SizeIconSm),
                    contentDescription = null,
                    modifier = Modifier.size(SizeIconSm).clip(ShapeXs),
                    colorFilter = ColorFilter.tint(Color.White),
                )
            }
        }
        // Reserve the seek row even when the new session has not published duration.
        MediaSeekBar(event, interactor, accent, seekBarStyle)
        MediaControls(event, interactor, accent, style)
    }
}

/** The expanded status-bar player shares Lunaris Bar's flip timing and rotation.
 *  Keep one cover on each face; artwork-only updates never flip the whole panel.
 */
@Composable
private fun FlippingMediaArtwork(
    event: IslandEvent.Media,
    artworkSize: Dp,
    accent: Color,
) {
    val incoming = event.albumArt?.takeUnless {
        it is BitmapDrawable && (it.bitmap == null || it.bitmap.isRecycled)
    }?.toSquareScaledBitmap(artworkSize)
    var current by remember(event.packageName, artworkSize) { mutableStateOf(incoming) }
    var previous by remember(event.packageName, artworkSize) { mutableStateOf<ImageBitmap?>(null) }
    val progress = remember(event.packageName, artworkSize) { Animatable(1f) }
    val showPrevious by remember(progress) {
        derivedStateOf { progress.value < .5f }
    }

    LaunchedEffect(event.packageName, artworkSize, incoming) {
        if (incoming === current) return@LaunchedEffect
        // On a rapid skip, continue from the face actually visible on screen.
        val visible = if (progress.value < .5f) previous ?: current else current
        if (incoming == null || visible == null || incoming === visible ||
            !ValueAnimator.areAnimatorsEnabled()
        ) {
            progress.snapTo(1f)
            current = incoming
            previous = null
            return@LaunchedEffect
        }
        previous = visible
        current = incoming
        progress.snapTo(0f)
        progress.animateTo(
            1f,
            tween(MediaInteractionEffects.ARTWORK_FLIP_DURATION_MS, easing = LinearEasing),
        )
        previous = null
    }

    val cover = if (showPrevious) previous ?: current else current
    Box(
        modifier = Modifier.size(artworkSize).graphicsLayer {
            rotationY = MediaInteractionEffects.artworkFlipRotationY(
                MediaInteractionEffects.artworkFlipAngle(progress.value),
            )
            cameraDistance = 8f * density
        }.clip(ShapeLg),
        contentAlignment = Alignment.Center,
    ) {
        if (cover != null) {
            Image(
                bitmap = cover,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        } else {
            Box(
                Modifier.fillMaxSize().background(accent.copy(alpha = AlphaFaint)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Filled.MusicNote, null, tint = accent, modifier = Modifier.size(30.dp))
            }
        }
    }
}

@Composable
private fun MediaControls(
    event: IslandEvent.Media,
    interactor: IslandActions,
    accent: Color,
    style: LockscreenMediaStyle = LockscreenMediaStyle.DEFAULT,
) {
    val onAccent = chipContentColorOn(accent)
    val tonalBg = if (style == LockscreenMediaStyle.COS) Color.Transparent
        else accent.copy(alpha = AlphaSubtle)
    var prevToggleCount by remember { mutableIntStateOf(0) }
    var playPauseToggleCount by remember { mutableIntStateOf(0) }
    var nextToggleCount by remember { mutableIntStateOf(0) }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MediaCustomActionButton(event, interactor, accent, tonalBg)

        Surface(
            onClick = {
                interactor.skipPrev()
                prevToggleCount++
            },
            shape = CircleShape,
            color = tonalBg,
            modifier = Modifier
                .size(ControlButtonSize)
                .squishAnimation(prevToggleCount),
        ) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                Icon(
                    Icons.Filled.SkipPrevious, null,
                    tint = accent,
                    modifier = Modifier.size(ControlIconSize),
                )
            }
        }

        Surface(
            onClick = {
                interactor.togglePlayPause()
                playPauseToggleCount++
            },
            shape = if (style == LockscreenMediaStyle.ALBUM_ART) ShapeLg else CircleShape,
            color = accent,
            modifier = Modifier
                .size(PlayPauseSize)
                .mediaTapRipple(playPauseToggleCount)
                .squishAnimation(playPauseToggleCount),
        ) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                Icon(
                    if (event.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    if (event.isPlaying)
                        stringResource(R.string.ax_dynamic_bar_pause)
                    else
                        stringResource(R.string.ax_dynamic_bar_play),
                    tint = onAccent,
                    modifier = Modifier.size(26.dp),
                )
            }
        }

        Surface(
            onClick = {
                interactor.skipNext()
                nextToggleCount++
            },
            shape = CircleShape,
            color = tonalBg,
            modifier = Modifier
                .size(ControlButtonSize)
                .squishAnimation(nextToggleCount),
        ) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                Icon(
                    Icons.Filled.SkipNext, null,
                    tint = accent,
                    modifier = Modifier.size(ControlIconSize),
                )
            }
        }

        MediaEndActionButton(event, interactor, accent, tonalBg)
    }
}

@Composable
private fun MediaSeekBar(
    event: IslandEvent.Media,
    interactor: IslandActions,
    accent: Color,
    seekBarStyle: MediaSeekBarStyle = MediaSeekBarStyle.DEFAULT,
) {
    val mediaProgress = rememberMediaProgress(event)
    val seekBarHeight =
        if (
            seekBarStyle == MediaSeekBarStyle.GLOWING ||
                seekBarStyle == MediaSeekBarStyle.COMET_TRAIL ||
                seekBarStyle == MediaSeekBarStyle.GRADIENT_WAVE ||
                seekBarStyle == MediaSeekBarStyle.COS ||
                seekBarStyle == MediaSeekBarStyle.DUAL_TONE_GLASS ||
                seekBarStyle == MediaSeekBarStyle.SOFT_GRADIENT ||
                seekBarStyle == MediaSeekBarStyle.SEGMENTED_BARS
        ) 34.dp else SeekBarHeight
    val isPlaying = event.isPlaying
    val durationMs = event.duration.coerceAtLeast(0L)
    val positionMs = mediaProgress.positionMs.coerceIn(0L, durationMs)
    val serverFraction = if (durationMs > 0L) {
        mediaProgress.progress.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0f
    } else 0f

    // A new track must not inherit the previous track's scrub or displayed position.
    var isScrubbing by remember(event.id, event.track, event.artist, durationMs) {
        mutableStateOf(false)
    }
    var displayFraction by remember(event.id, event.track, event.artist, durationMs) {
        mutableStateOf(serverFraction)
    }

    val interactorRef = rememberUpdatedState(interactor)
    val swipeLock = LocalDismissSwipeLock.current

    LaunchedEffect(event.id, event.track, event.artist, positionMs, durationMs, isPlaying, isScrubbing) {
        if (isScrubbing) return@LaunchedEffect
        displayFraction = serverFraction
        if (!isPlaying || durationMs <= 0L) return@LaunchedEffect
        val startWallMs = android.os.SystemClock.elapsedRealtime()
        val startProgressMs = positionMs
        while (true) {
            delay(16L)
            if (isScrubbing) break
            val elapsed = android.os.SystemClock.elapsedRealtime() - startWallMs
            val interpolated = ((startProgressMs + elapsed).toFloat() / durationMs).coerceIn(0f, 1f)
            displayFraction = interpolated
            if (interpolated >= 1f) break
        }
    }

    val displayMs = (displayFraction * durationMs).toLong()
    // The seek thumb moves every frame, but the labels only change once per second.
    val locales = androidx.compose.ui.platform.LocalConfiguration.current.locales
    val elapsedLabel = remember(displayMs / 1000L, durationMs > 0L, locales) {
        if (durationMs > 0L) formatElapsedTime(displayMs) else "--:--"
    }
    val durationLabel = remember(durationMs, locales) {
        if (durationMs > 0L) formatElapsedTime(durationMs) else "--:--"
    }
    val accentArgb = accent.toArgb()
    val trackAlphaArgb = accent.copy(alpha = AlphaSubtle).toArgb()

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(SpaceXs),
    ) {
        Text(
            elapsedLabel,
            color = ArtistNameColor,
            style = MaterialTheme.typography.labelSmall,
        )

        Box(
            modifier = Modifier
                .weight(1f)
                .height(seekBarHeight)
                .pointerInput(swipeLock, durationMs, event.id, event.track, event.artist) {
                    if (durationMs <= 0L) return@pointerInput
                    awaitEachGesture {
                        awaitPointerEvent()
                        swipeLock.value = true
                        try {
                            do {
                                val event = awaitPointerEvent()
                            } while (event.changes.any { it.pressed })
                        } finally {
                            swipeLock.value = false
                        }
                    }
                }
                .pointerInput("tap", durationMs, event.id, event.track, event.artist) {
                    if (durationMs <= 0L) return@pointerInput
                    detectTapGestures { offset ->
                        val fraction = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                        displayFraction = fraction
                        interactorRef.value.seekTo((fraction * durationMs).toLong())
                    }
                }
                .pointerInput("drag", durationMs, event.id, event.track, event.artist) {
                    if (durationMs <= 0L) return@pointerInput
                    detectHorizontalDragGestures(
                        onDragStart = { offset ->
                            isScrubbing = true
                            displayFraction = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                        },
                        onDragEnd = {
                            interactorRef.value.seekTo((displayFraction * durationMs).toLong())
                            isScrubbing = false
                        },
                        onDragCancel = { isScrubbing = false },
                        onHorizontalDrag = { change, _ ->
                            displayFraction =
                                (change.position.x / size.width.toFloat()).coerceIn(0f, 1f)
                            change.consume()
                        },
                    )
                },
            contentAlignment = Alignment.Center,
        ) {
            if (
                seekBarStyle == MediaSeekBarStyle.GLOWING ||
                    seekBarStyle == MediaSeekBarStyle.COMET_TRAIL ||
                    seekBarStyle == MediaSeekBarStyle.GRADIENT_WAVE ||
                    seekBarStyle == MediaSeekBarStyle.COS ||
                    seekBarStyle == MediaSeekBarStyle.DUAL_TONE_GLASS ||
                    seekBarStyle == MediaSeekBarStyle.SOFT_GRADIENT ||
                    seekBarStyle == MediaSeekBarStyle.SEGMENTED_BARS
            ) {
                StyledMediaSeekBar(
                    style = seekBarStyle,
                    artwork = event.albumArt,
                    positionMs = displayMs,
                    durationMs = durationMs,
                    isPlaying = isPlaying && durationMs > 0L,
                    isScrubbing = isScrubbing,
                    modifier = Modifier.fillMaxWidth().height(seekBarHeight),
                )
            } else if (seekBarStyle == MediaSeekBarStyle.WAVEFORM) {
                AndroidView(
                    factory = { context ->
                        WaveformSeekBar(context).apply {
                            max = 10_000
                            setWaveformColor(accentArgb)
                            setThumbColor(accentArgb)
                            isEnabled = false
                        }
                    },
                    update = { bar ->
                        val target = (displayFraction * 10_000f).toInt().coerceIn(0, 10_000)
                        if (bar.progress != target) bar.progress = target
                        when {
                            isPlaying && durationMs > 0L && !bar.isPlaying -> bar.startWaveAnimation()
                            (!isPlaying || durationMs <= 0L) && bar.isPlaying -> bar.stopWaveAnimation()
                        }
                    },
                    modifier = Modifier.fillMaxWidth().height(seekBarHeight),
                    onRelease = { bar -> bar.stopWaveAnimation() },
                )
            } else {
                AndroidView(
                    factory = { context ->
                        SeekBar(context).apply {
                            max = 10_000
                            splitTrack = false
                            setPadding(0, 0, 0, 0)
                            isEnabled = false

                            thumb = createSeekBarThumb(context, accentArgb)
                            thumbOffset = thumb.intrinsicWidth / 2

                            val layer = (progressDrawable?.mutate() as? LayerDrawable)
                            if (layer != null) {
                                layer.findDrawableByLayerId(android.R.id.background)
                                    ?.mutate()?.setTint(trackAlphaArgb)
                                layer.findDrawableByLayerId(android.R.id.secondaryProgress)
                                    ?.mutate()?.setTint(
                                        com.android.internal.graphics.ColorUtils
                                            .setAlphaComponent(accentArgb, 60)
                                    )
                                val squiggle = SquigglyProgress().apply {
                                    waveLength = context.resources.getDimensionPixelSize(
                                        R.dimen.qs_media_seekbar_progress_wavelength
                                    ).toFloat()
                                    lineAmplitude = context.resources.getDimensionPixelSize(
                                        R.dimen.qs_media_seekbar_progress_amplitude
                                    ).toFloat()
                                    phaseSpeed = context.resources.getDimensionPixelSize(
                                        R.dimen.qs_media_seekbar_progress_phase
                                    ).toFloat()
                                    strokeWidth = context.resources.getDimensionPixelSize(
                                        R.dimen.qs_media_seekbar_progress_stroke_width
                                    ).toFloat()
                                    setTint(accentArgb)
                                    drawRemainingLine = false
                                    transitionEnabled = false
                                    animate = false
                                }
                                layer.setDrawableByLayerId(android.R.id.progress, squiggle)
                                progressDrawable = layer
                            }
                        }
                    },
                    update = { bar ->
                        val target = (displayFraction * 10_000f).toInt().coerceIn(0, 10_000)
                        bar.progress = target

                        (bar.thumb as? GradientDrawable)?.setColor(accentArgb)

                        val alpha = if (isPlaying) 255 else (255 * 0.55f).toInt()
                        bar.thumb?.alpha = alpha

                        val layer = bar.progressDrawable as? LayerDrawable

                        layer?.findDrawableByLayerId(android.R.id.background)
                            ?.setTint(trackAlphaArgb)
                        layer?.findDrawableByLayerId(android.R.id.secondaryProgress)
                            ?.setTint(
                                com.android.internal.graphics.ColorUtils
                                    .setAlphaComponent(accentArgb, 60)
                            )

                        val squiggle = layer
                            ?.findDrawableByLayerId(android.R.id.progress) as? SquigglyProgress
                        squiggle?.apply {
                            setTint(accentArgb)
                            setAlpha(alpha)
                            animate = isPlaying && durationMs > 0L && !isScrubbing
                        }
                        layer?.alpha = alpha
                    },
                    modifier = Modifier.fillMaxWidth().height(seekBarHeight),
                    onRelease = { bar ->
                        ((bar.progressDrawable as? LayerDrawable)
                            ?.findDrawableByLayerId(android.R.id.progress) as? SquigglyProgress)
                            ?.animate = false
                        bar.tag = null
                    },
                )
            }
        }

        Text(
            durationLabel,
            color = ArtistNameColor,
            style = MaterialTheme.typography.labelSmall,
        )
    }
}

/**
 * Creates a pill-shaped thumb drawable for the seekbar.
 */
private fun createSeekBarThumb(context: android.content.Context, tintColor: Int): GradientDrawable {
    val wPx = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, 4f, context.resources.displayMetrics
    ).toInt().coerceAtLeast(1)
    val hPx = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, 16f, context.resources.displayMetrics
    ).toInt().coerceAtLeast(1)
    val radiusPx = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, 16f, context.resources.displayMetrics
    )
    return GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setSize(wPx, hPx)
        cornerRadius = radiusPx
        setColor(tintColor)
    }
}

@Composable
private fun MediaCustomActionButton(
    event: IslandEvent.Media,
    interactor: IslandActions,
    accent: Color,
    tonalBg: Color,
) {
    if (event.customActions.isNotEmpty()) {
        val ca = event.customActions.first()
        var tapCount by remember { mutableIntStateOf(0) }
        Surface(
            onClick = {
                tapCount++
                interactor.sendCustomAction(ca.action)
            },
            shape = CircleShape,
            color = tonalBg,
            modifier = Modifier.size(ControlButtonSize).mediaTapRipple(tapCount),
        ) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                CustomActionIcon(ca, tint = accent, modifier = Modifier.size(ControlIconSize))
            }
        }
    } else {
        Surface(
            onClick = { },
            shape = CircleShape,
            color = tonalBg.copy(alpha = AlphaSubtle),
            modifier = Modifier.size(ControlButtonSize),
            enabled = false,
        ) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                Icon(
                    Icons.Filled.Shuffle, null,
                    tint = accent.copy(alpha = AlphaDisabled),
                    modifier = Modifier.size(ControlIconSize),
                )
            }
        }
    }
}

@Composable
private fun MediaEndActionButton(
    event: IslandEvent.Media,
    interactor: IslandActions,
    accent: Color,
    tonalBg: Color,
) {
    if (event.customActions.size > 1) {
        val ca = event.customActions[1]
        var tapCount by remember { mutableIntStateOf(0) }
        Surface(
            onClick = {
                tapCount++
                interactor.sendCustomAction(ca.action)
            },
            shape = CircleShape,
            color = tonalBg,
            modifier = Modifier.size(ControlButtonSize).mediaTapRipple(tapCount),
        ) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                CustomActionIcon(ca, tint = accent, modifier = Modifier.size(ControlIconSize))
            }
        }
    } else {
        Surface(
            onClick = {
                interactor.openMediaOutputSwitcher()
                interactor.collapseIsland()
            },
            shape = CircleShape,
            color = tonalBg,
            modifier = Modifier.size(ControlButtonSize),
        ) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                Icon(
                    Icons.Filled.VolumeUp, null,
                    tint = accent,
                    modifier = Modifier.size(ControlIconSize),
                )
            }
        }
    }
}

@Composable
internal fun RowScope.CompactMediaRow(
    event: IslandEvent.Media,
    interactor: IslandActions,
) {
    event.albumArt?.let {
        Image(
            bitmap = it.toScaledBitmap(SizeCompactIcon),
            null,
            modifier = Modifier.size(SizeCompactIcon).clip(ShapeCompact),
            contentScale = ContentScale.Crop,
        )
    } ?: run {
        val accent = rememberMediaColors(event).accent
        Box(
            modifier = Modifier.size(SizeCompactIcon)
                .clip(ShapeCompact)
                .background(accent.copy(alpha = AlphaIconBg)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Filled.MusicNote, null, tint = accent, modifier = Modifier.size(20.dp))
        }
    }
    Spacer(Modifier.width(SpaceLg))
    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(SpaceXxs)) {
        Text(
            event.track.ifEmpty { stringResource(R.string.ax_dynamic_bar_music) },
            color = AlbumNameColor,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (event.artist.isNotEmpty())
            Text(
                event.artist,
                color = ArtistNameColor,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
    }
    Spacer(Modifier.width(SpaceMd))
    Surface(
        onClick = { interactor.togglePlayPause() },
        shape = CircleShape,
        color = ActionBg,
        modifier = Modifier.size(36.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                if (event.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                null,
                tint = OnActionText,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

/** Draw-only feedback, with no frame callbacks when the animation is idle. */
@Composable
private fun Modifier.mediaTapRipple(tapCount: Int): Modifier {
    if (!LocalStatusBarMediaAppearance.current) return this
    val progress = remember { Animatable(1f) }
    val paint = remember { Paint(Paint.ANTI_ALIAS_FLAG) }
    LaunchedEffect(tapCount) {
        if (tapCount == 0 || !ValueAnimator.areAnimatorsEnabled()) {
            progress.snapTo(1f)
        } else {
            progress.snapTo(0f)
            progress.animateTo(
                1f,
                tween(MediaInteractionEffects.TAP_DURATION_MS, easing = LinearEasing),
            )
        }
    }
    return drawWithContent {
        drawContent()
        val t = progress.value
        if (t < 1f && ValueAnimator.areAnimatorsEnabled()) {
            drawIntoCanvas {
                MediaInteractionEffects.drawTap(
                    it.nativeCanvas, paint, center.x, center.y, size.minDimension, density, t,
                )
            }
        }
    }
}

@Composable
private fun MediaTrackWave(
    event: IslandEvent.Media,
    accent: Color,
    style: LockscreenMediaStyle,
    horizontalPadding: androidx.compose.ui.unit.Dp,
    modifier: Modifier,
) {
    val track = Triple(event.packageName, event.track, event.artist)
    var previousTrack by remember { mutableStateOf(track) }
    val progress = remember { Animatable(1f) }
    val paint = remember { Paint(Paint.ANTI_ALIAS_FLAG) }
    LaunchedEffect(track) {
        if (track == previousTrack) return@LaunchedEffect
        previousTrack = track
        if (!ValueAnimator.areAnimatorsEnabled()) {
            progress.snapTo(1f)
        } else {
            progress.snapTo(0f)
            progress.animateTo(
                1f,
                tween(MediaInteractionEffects.TRACK_DURATION_MS, easing = LinearEasing),
            )
        }
    }
    val artworkHalf = when (style) {
        LockscreenMediaStyle.ALBUM_ART -> 38.dp
        LockscreenMediaStyle.COS -> 28.dp
        LockscreenMediaStyle.ONE_UI -> 16.dp
        else -> AlbumArtSize / 2
    }
    Box(modifier.drawBehind {
        val t = progress.value
        if (t < 1f && ValueAnimator.areAnimatorsEnabled()) {
            drawIntoCanvas {
                MediaInteractionEffects.drawTrack(
                    it.nativeCanvas, paint, size.width, size.height,
                    (horizontalPadding + artworkHalf).toPx(), (10.dp + artworkHalf).toPx(),
                    density, t, accent.toArgb(),
                )
            }
        }
    })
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
