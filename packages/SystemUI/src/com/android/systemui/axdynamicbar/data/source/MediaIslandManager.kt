package com.android.systemui.axdynamicbar.data.source

import android.app.UriGrantsManager
import android.content.ContentProvider
import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.content.Intent
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.Icon as DrawableIcon
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.net.Uri
import android.media.session.MediaSessionManager as SystemMediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.os.SystemClock
import android.util.Log
import com.android.systemui.islandevents.model.IslandEvent
import com.android.systemui.islandevents.model.IslandEventOwner
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.dagger.qualifiers.Background
import com.android.systemui.dagger.qualifiers.Main
import com.android.systemui.media.MediaSessionManager
import com.android.systemui.media.NotificationMediaManager
import com.android.systemui.media.dialog.MediaOutputDialogManager
import com.android.systemui.util.concurrency.RepeatableExecutor
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Artwork taken from a single, identified media-session metadata snapshot. */
internal data class LegacyKeyguardArtwork(
    val packageName: String,
    val track: String,
    val artist: String,
    val drawable: Drawable?,
) {
    fun matches(event: IslandEvent.Media): Boolean =
        packageName == event.packageName && track == event.track && artist == event.artist
}

@SysUISingleton
class MediaIslandManager
@Inject
constructor(
    @Application private val context: Context,
    @Main private val mainHandler: Handler,
    @Background private val backgroundExecutor: RepeatableExecutor,
    private val notificationMediaManager: NotificationMediaManager,
    private val mediaOutputDialogManager: MediaOutputDialogManager,
) {
    companion object {
        private const val TAG = "MediaIslandManager"
        private const val POSITION_UPDATE_INTERVAL_MS = 1000L

        private const val UNKNOWN_DURATION = 0L
    }

    private val _mediaEvent = MutableStateFlow<IslandEvent.Media?>(null)
    val mediaEvent: StateFlow<IslandEvent.Media?> = _mediaEvent.asStateFlow()

    var activeMediaPackage: String? = null
        private set

    var onMediaSessionLost: (() -> Unit)? = null

    @Volatile private var listening = false
    @Volatile private var sessionMediaColor: Int = 0
    @Volatile private var sessionAlbumArt: Drawable? = null
    @Volatile private var sessionAlbumArtTrack: Pair<String, String>? = null
    @Volatile private var sessionAppIcon: Drawable? = null
    private val systemMediaSessionManager: SystemMediaSessionManager by lazy {
        context.getSystemService(SystemMediaSessionManager::class.java)
    }
    @Volatile private var activeMediaController: MediaController? = null

    private var mediaControllerCallback: MediaController.Callback? = null

    // Only the legacy lockscreen Dynamic Bar consumes this stream. Do not change
    // the shared mediaEvent or its Now Bar / status-bar artwork behavior.
    private val _legacyKeyguardArtwork = MutableStateFlow<LegacyKeyguardArtwork?>(null)
    internal val legacyKeyguardArtwork = _legacyKeyguardArtwork.asStateFlow()
    private var legacyArtworkActive = false

    private data class LegacyArtworkRequest(
        val token: MediaSession.Token,
        val packageName: String,
        val track: String,
        val artist: String,
        val mediaId: String?,
        val bitmap: Bitmap?,
        val bitmapGeneration: Int,
        val uris: List<String>,
    )

    @Volatile private var legacyArtworkRequest: LegacyArtworkRequest? = null

    private fun onArtworkMain(block: () -> Unit) {
        if (Looper.myLooper() == mainHandler.looper) block()
        else mainHandler.post { block() }
    }

    internal fun setLegacyKeyguardArtworkActive(active: Boolean) = onArtworkMain {
        if (legacyArtworkActive != active) {
            legacyArtworkActive = active
            if (active) refreshLegacyKeyguardArtwork()
            else clearLegacyKeyguardArtwork()
        }
    }

    private fun clearLegacyKeyguardArtwork() {
        legacyArtworkRequest = null
        _legacyKeyguardArtwork.value = null
    }

    private fun refreshLegacyKeyguardArtwork() = onArtworkMain {
        if (legacyArtworkActive && listening) {
            val controller = activeMediaController
            if (controller == null) clearLegacyKeyguardArtwork()
            else publishLegacyKeyguardArtwork(controller,
                runCatching { controller.metadata }.getOrNull())
        }
    }

    private fun publishLegacyKeyguardArtwork(controller: MediaController, metadata: MediaMetadata?) {
        if (!legacyArtworkActive || !listening || activeMediaController !== controller) return
        val key = mediaTrackKey(metadata)
        if (metadata == null || key == null || key.first.isBlank()) {
            clearLegacyKeyguardArtwork()
            return
        }
        val bitmap = (metadata.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: metadata.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: metadata.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON))
            ?.takeUnless { it.isRecycled }
        val request = LegacyArtworkRequest(
            controller.sessionToken, controller.packageName, key.first, key.second,
            metadata.getString(MediaMetadata.METADATA_KEY_MEDIA_ID), bitmap,
            bitmap?.generationId ?: 0,
            listOfNotNull(
                metadata.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI),
                metadata.getString(MediaMetadata.METADATA_KEY_ART_URI),
                metadata.getString(MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI),
            ).filter { it.isNotBlank() }.distinct(),
        )
        val previous = legacyArtworkRequest
        if (previous == request) return
        legacyArtworkRequest = request

        // Never inherit artwork from another track/session. A track with no
        // image yet has a neutral placeholder, rather than a misleading cover.
        val sameTrack = previous != null && previous.token == request.token &&
            previous.track == request.track && previous.artist == request.artist &&
            previous.mediaId == request.mediaId
        val artwork = bitmap?.let { BitmapDrawable(context.resources, it) }
            ?: _legacyKeyguardArtwork.value?.drawable?.takeIf { sameTrack && request.uris.isEmpty() }
        _legacyKeyguardArtwork.value =
            LegacyKeyguardArtwork(request.packageName, request.track, request.artist, artwork)
        if (bitmap != null || request.uris.isEmpty()) return

        // URI-only players are supported without doing image decoding on the UI
        // thread. Check the session owner's access just as the media pipeline does.
        backgroundExecutor.execute {
            if (legacyArtworkRequest !== request) return@execute
            val decoded = request.uris.firstNotNullOfOrNull { raw ->
                if (legacyArtworkRequest !== request) null
                else loadLegacyArtworkUri(request, raw)
            }
            mainHandler.post {
                if (legacyArtworkRequest === request && legacyArtworkActive && listening &&
                    activeMediaController?.sessionToken == request.token && decoded != null) {
                    _legacyKeyguardArtwork.value = LegacyKeyguardArtwork(
                        request.packageName, request.track, request.artist,
                        BitmapDrawable(context.resources, decoded),
                    )
                }
            }
        }
    }

    private fun loadLegacyArtworkUri(request: LegacyArtworkRequest, raw: String): Bitmap? {
        return try {
            val uri = Uri.parse(raw)
            val uid = request.token.uid
            val userId = UserHandle.getUserId(uid)
            // Do not read arbitrary file paths or network URLs on behalf of apps.
            if (uri.scheme != ContentResolver.SCHEME_CONTENT &&
                !(uri.scheme == ContentResolver.SCHEME_ANDROID_RESOURCE &&
                    uri.authority == request.packageName)) return null
            UriGrantsManager.getService().checkGrantUriPermission_ignoreNonSystem(
                uid, request.packageName, ContentProvider.getUriWithoutUserId(uri),
                Intent.FLAG_GRANT_READ_URI_PERMISSION, ContentProvider.getUserIdFromUri(uri, userId),
            )
            val resolver = context.createContextAsUser(UserHandle.of(userId), 0).contentResolver
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val width = info.size.width
                val height = info.size.height
                val scale = minOf(1f, 1024f / maxOf(width, height).coerceAtLeast(1))
                decoder.setTargetSize(
                    (width * scale).toInt().coerceAtLeast(1),
                    (height * scale).toInt().coerceAtLeast(1),
                )
            }
        } catch (e: Exception) {
            Log.d(TAG, "Unable to load keyguard artwork", e)
            null
        } catch (e: OutOfMemoryError) {
            Log.w(TAG, "Unable to allocate keyguard artwork", e)
            null
        }
    }

    private inner class SessionCallback : MediaController.Callback() {
        private fun isCurrent(): Boolean = listening && mediaControllerCallback === this

        override fun onPlaybackStateChanged(state: PlaybackState?) {
            if (isCurrent() && state != null) {
                updatePosition(state)
            }
        }

        override fun onMetadataChanged(metadata: MediaMetadata?) {
            if (!isCurrent()) return
            activeMediaController?.let { publishLegacyKeyguardArtwork(it, metadata) }
            if (metadata != null && _mediaEvent.value == null) {
                restorePausedSession(activeMediaController)
            }
        }

        override fun onAudioInfoChanged(info: MediaController.PlaybackInfo) {
            if (!isCurrent()) return
            _mediaEvent.update { event -> event?.copy(outputDeviceName = getOutputDeviceName()) }
        }

        override fun onSessionDestroyed() {
            if (!isCurrent()) return
            unbindController()
            onMediaSessionLost?.invoke()
        }
    }

    private val sessionChangedListener =
        SystemMediaSessionManager.OnActiveSessionsChangedListener { controllers ->
            bindController(controllers)
        }

    private val mediaSessionListener = object : MediaSessionManager.MediaDataListener {
        override fun onMediaColorsChanged(color: Int) {
            if (!listening || sessionMediaColor == color) return
            sessionMediaColor = color
            _mediaEvent.update { event -> event?.copy(mediaColor = color) }
        }

        override fun onAlbumArtChanged(drawable: Drawable?) {
            if (!listening) return
            val controllerMetadata = getActiveController()?.metadata
            // The media session bitmap is track-specific; a late background
            // artwork callback must not replace it with a prior track's cover.
            if (controllerMetadata?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) != null ||
                controllerMetadata?.getBitmap(MediaMetadata.METADATA_KEY_ART) != null) return

            val trackKey = mediaTrackKey(controllerMetadata)
                ?: _mediaEvent.value?.let { it.track to it.artist }
            if (sessionAlbumArt === drawable && sessionAlbumArtTrack == trackKey) return
            sessionAlbumArt = drawable
            sessionAlbumArtTrack = trackKey
            _mediaEvent.update { event ->
                if (event != null && trackKey == (event.track to event.artist))
                    event.copy(albumArt = drawable)
                else event
            }
        }

        override fun onAppIconChanged(drawable: Drawable) {
            if (!listening || sessionAppIcon === drawable) return
            sessionAppIcon = drawable
            _mediaEvent.update { event -> event?.copy(appIcon = drawable) }
        }

        override fun onMetadataChanged(track: String, artist: String) {
            if (!listening) return
            _mediaEvent.update { event ->
                if (event == null) return@update event
                val normalizedTrack = track.takeUnless { it == "Unknown" } ?: event.track
                val normalizedArtist = artist.takeUnless { it == "Unknown" } ?: event.artist
                if (event.track == normalizedTrack && event.artist == normalizedArtist) {
                    event
                } else {
                    val nextKey = normalizedTrack to normalizedArtist
                    // Do not carry the previous track's artwork into the new song.
                    event.copy(
                        track = normalizedTrack,
                        artist = normalizedArtist,
                        albumArt = if (sessionAlbumArtTrack == nextKey) sessionAlbumArt else null,
                    )
                }
            }
        }
    }

    private fun bindController(controllers: List<MediaController>?) {
        if (!listening) return
        val controller = controllers?.firstOrNull()
        if (controller?.sessionToken != activeMediaController?.sessionToken) {
            unbindController()
            activeMediaController = controller
            if (controller != null) {
                val callback = SessionCallback()
                mediaControllerCallback = callback
                controller.registerCallback(callback, mainHandler)
                refreshLegacyKeyguardArtwork()
                restorePausedSession(controller)
            }
        }
        activeMediaController?.playbackState?.let {
            updatePosition(it)
        }

        if (controllers.isNullOrEmpty() && _mediaEvent.value != null) {
            onMediaSessionLost?.invoke()
        }
    }

    private fun restorePausedSession(controller: MediaController?) {
        val metadata = controller?.metadata ?: return
        if (controller.playbackState?.state == PlaybackState.STATE_PAUSED) {
            mediaListener.onPrimaryMetadataOrStateChanged(metadata, PlaybackState.STATE_PAUSED)
        }
    }

    private fun unbindController() {
        val controller = activeMediaController
        val callback = mediaControllerCallback
        activeMediaController = null
        mediaControllerCallback = null
        onArtworkMain { if (activeMediaController == null) clearLegacyKeyguardArtwork() }
        if (controller != null && callback != null) {
            try {
                controller.unregisterCallback(callback)
            } catch (e: RuntimeException) {
                Log.w(TAG, "Failed to unregister media controller", e)
            }
        }
    }

    private fun isInMotion(state: PlaybackState): Boolean =
        state.state == PlaybackState.STATE_PLAYING ||
            state.state == PlaybackState.STATE_FAST_FORWARDING ||
            state.state == PlaybackState.STATE_REWINDING

    private fun computeAccuratePosition(
        state: PlaybackState,
        duration: Long = _mediaEvent.value?.duration?.takeIf { it > 0L } ?: Long.MAX_VALUE,
    ): Long {
        val maxPosition = duration.takeIf { it > 0L } ?: Long.MAX_VALUE
        val basePos = state.position.coerceAtLeast(0L)
        if (!isInMotion(state)) return basePos.coerceAtMost(maxPosition)
        val updateTime = state.lastPositionUpdateTime
        if (updateTime <= 0) return basePos.coerceAtMost(maxPosition)
        val elapsed = (SystemClock.elapsedRealtime() - updateTime).coerceAtLeast(0L)
        val speed = state.playbackSpeed.takeIf { it > 0f } ?: 1f
        return (basePos + (elapsed * speed).toLong()).coerceIn(0L, maxPosition)
    }

    private var cancelProgressPolling: Runnable? = null

    private fun tickProgress() {
        if (!listening) return
        _mediaEvent.update { event ->
            if (event == null || !event.isPlaying || event.duration <= 0L) return@update event
            val now = SystemClock.elapsedRealtime()
            val elapsed = now - event.positionUpdateTime
            val position =
                (event.position + (elapsed * event.playbackSpeed).toLong())
                    .coerceIn(0L, event.duration)
            val progress = (position.toFloat() / event.duration).coerceIn(0f, 1f)
            event.copy(progress = progress, position = position, positionUpdateTime = now)
        }
    }

    fun startProgressPolling() {
        if (!listening || cancelProgressPolling != null) return
        cancelProgressPolling = backgroundExecutor.executeRepeatedly(
            ::tickProgress, 0L, POSITION_UPDATE_INTERVAL_MS,
        )
    }

    fun stopProgressPolling() {
        cancelProgressPolling?.run()
        cancelProgressPolling = null
    }

    private fun updatePosition(state: PlaybackState) {
        val now = SystemClock.elapsedRealtime()
        val speed = state.playbackSpeed.takeIf { it > 0f } ?: 1f
        val playing = isInMotion(state)
        _mediaEvent.update { event ->
            val duration = event?.duration?.takeIf { it > 0L } ?: return@update event
            val posMs = computeAccuratePosition(state, duration)
            val progress = (posMs.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
            event.copy(
                isPlaying = playing,
                position = posMs,
                progress = progress,
                playbackSpeed = speed,
                positionUpdateTime = now,
            )
        }
    }

    private fun getActiveController(): MediaController? =
        activeMediaController ?: try {
            systemMediaSessionManager.getActiveSessions(null).firstOrNull()
        } catch (_: Exception) {
            null
        }

    private fun mediaTrackKey(metadata: MediaMetadata?): Pair<String, String>? {
        if (metadata == null) return null
        val title = metadata.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
            ?: metadata.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?: return null
        return title to (metadata.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: "")
    }

    private fun resolveAlbumArt(track: String, artist: String, metadataArt: Drawable?): Drawable? {
        // Prefer the current song's media metadata over an older session cache.
        if (metadataArt != null) return metadataArt
        val key = track to artist
        if (sessionAlbumArtTrack == key) return sessionAlbumArt
        return _mediaEvent.value?.takeIf { it.track == track && it.artist == artist }?.albumArt
    }

    private val mediaListener =
        object : NotificationMediaManager.MediaListener {
            override fun onPrimaryMetadataOrStateChanged(
                metadata: MediaMetadata?,
                @PlaybackState.State state: Int,
            ) {
                if (!listening) return
                val isPlaying = state == PlaybackState.STATE_PLAYING
                val track =
                    metadata?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
                        ?: metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)
                        ?: ""
                val artist = metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: ""
                val rawDuration = metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
                val duration = if (rawDuration > 0L) rawDuration else UNKNOWN_DURATION

                val bmp = metadata?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
                    ?: metadata?.getBitmap(MediaMetadata.METADATA_KEY_ART)
                val metadataArt = bmp?.let { BitmapDrawable(context.resources, it) }
                val resolvedAlbumArt = resolveAlbumArt(track, artist, metadataArt)

                val controller = getActiveController()
                val ps = controller?.playbackState
                val existingPos = _mediaEvent.value?.position ?: 0L
                val posMs = if (ps != null) computeAccuratePosition(ps, duration) else existingPos
                val progress =
                    if (duration > 0L) (posMs.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
                    else 0f
                val outputDevice = getOutputDeviceName()
                val pkg = controller?.packageName
                val customActions =
                    ps?.customActions?.take(2)?.mapNotNull { ca ->
                        val lbl =
                            ca.name?.toString()?.takeIf { it.isNotEmpty() }
                                ?: return@mapNotNull null
                        val act = ca.action?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                        val icon = try {
                            if (ca.icon != 0 && pkg != null) {
                                DrawableIcon.createWithResource(pkg, ca.icon)
                                    .loadDrawable(context)
                            } else null
                        } catch (_: Exception) { null }
                        IslandEvent.MediaCustomAction(label = lbl, action = act, icon = icon)
                    } ?: emptyList()
                val appIcon = sessionAppIcon

                val speed = ps?.playbackSpeed?.takeIf { it > 0f } ?: 1f
                val updateTime = SystemClock.elapsedRealtime()

                val restorePaused = state == PlaybackState.STATE_PAUSED && track.isNotBlank() &&
                    controller != null && _mediaEvent.value == null
                if (isPlaying || restorePaused) {
                    activeMediaPackage = pkg
                    _mediaEvent.value =
                        IslandEvent.Media(
                            track = track,
                            artist = artist,
                            isPlaying = isPlaying,
                            albumArt = resolvedAlbumArt,
                            progress = progress,
                            duration = duration,
                            position = posMs,
                            playbackSpeed = speed,
                            positionUpdateTime = updateTime,
                            outputDeviceName = outputDevice,
                            customActions = customActions,
                            appIcon = appIcon,
                            packageName = pkg ?: "",
                            mediaColor = sessionMediaColor,
                            owner = controller?.let {
                                IslandEventOwner(it.packageName, UserHandle.getUserId(it.sessionToken.uid))
                            },
                        )
                } else {
                    _mediaEvent.update { event ->
                        if (event == null) return@update null
                        val updatedTrack = track.ifEmpty { event.track }
                        val updatedArtist = artist.ifEmpty { event.artist }
                        val changedTrack = event.track != updatedTrack || event.artist != updatedArtist
                        event.copy(
                            track = updatedTrack,
                            artist = updatedArtist,
                            isPlaying = false,
                            albumArt = if (changedTrack) resolvedAlbumArt
                                else resolvedAlbumArt ?: event.albumArt,
                            progress = progress,
                            duration = duration.takeIf { it > 0L } ?: event.duration,
                            position = posMs,
                            playbackSpeed = speed,
                            positionUpdateTime = updateTime,
                        )
                    }
                }
            }
        }

    fun startListening() {
        if (listening) return
        listening = true
        notificationMediaManager.addCallback(mediaListener)
        MediaSessionManager.get().addListener(mediaSessionListener)
        try {
            bindController(systemMediaSessionManager.getActiveSessions(null))
            systemMediaSessionManager.addOnActiveSessionsChangedListener(
                sessionChangedListener,
                null,
                mainHandler,
            )
        } catch (e: Exception) {
            Log.w(TAG, "Failed to bind initial media sessions", e)
        }
    }

    fun stopListening() {
        if (!listening) return
        listening = false
        stopProgressPolling()
        notificationMediaManager.removeCallback(mediaListener)
        MediaSessionManager.get().removeListener(mediaSessionListener)
        try {
            systemMediaSessionManager.removeOnActiveSessionsChangedListener(sessionChangedListener)
        } catch (_: Exception) {}
        unbindController()
        _mediaEvent.value = null
        activeMediaPackage = null
        sessionMediaColor = 0
        sessionAlbumArt = null
        sessionAlbumArtTrack = null
        sessionAppIcon = null
    }

    fun clear() {
        stopProgressPolling()
        _mediaEvent.value = null
        activeMediaPackage = null
    }

    fun togglePlayPause() {
        val c = getActiveController() ?: return
        val playbackState = c.playbackState
        val playing = playbackState?.state == PlaybackState.STATE_PLAYING
        if (playing) {
            c.transportControls.pause()
        } else {
            c.transportControls.play()
        }
        val now = SystemClock.elapsedRealtime()
        _mediaEvent.update { event ->
            if (event == null) return@update null
            val duration = event.duration.takeIf { it > 0L } ?: Long.MAX_VALUE
            val position =
                playbackState?.let { computeAccuratePosition(it, duration) } ?: event.position
            event.copy(isPlaying = !playing, position = position, positionUpdateTime = now)
        }
    }

    fun skipNext() {
        getActiveController()?.transportControls?.skipToNext()
    }

    fun skipPrev() {
        getActiveController()?.transportControls?.skipToPrevious()
    }

    fun seekTo(position: Long) {
        getActiveController()?.transportControls?.seekTo(position)
    }

    fun sendCustomAction(action: String) {
        getActiveController()?.transportControls?.sendCustomAction(action, null)
    }

    fun getMediaAppIntent(): Intent? {
        val pkg = getActiveController()?.packageName ?: return null
        val intent = context.packageManager.getLaunchIntentForPackage(pkg) ?: return null
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return intent
    }

    private fun getOutputDeviceName(): String {
        val localDevice = context.getString(com.android.settingslib.R.string.media_transfer_this_device_name)
        return try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val attributes = activeMediaController?.playbackInfo?.audioAttributes
                ?: AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()
            val primary = am.getAudioDevicesForAttributes(attributes).firstOrNull()
            when (primary?.type) {
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO ->
                    primary.productName?.toString()?.takeIf { it.isNotEmpty() } ?: "Bluetooth"
                AudioDeviceInfo.TYPE_USB_HEADSET -> "USB Headset"
                AudioDeviceInfo.TYPE_USB_DEVICE -> "USB Audio"
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "Headphones"
                AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Headset"
                AudioDeviceInfo.TYPE_HDMI -> "HDMI"
                AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> localDevice
                AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "Earpiece"
                null -> localDevice
                else -> primary.productName?.toString()?.takeIf { it.isNotEmpty() } ?: localDevice
            }
        } catch (_: Exception) {
            localDevice
        }
    }

    fun openMediaOutputSwitcher() {
        val pkg = getActiveController()?.packageName ?: return
        mainHandler.post {
            try {
                mediaOutputDialogManager.createAndShow(packageName = pkg, aboveStatusBar = true)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to open media output switcher", e)
            }
        }
    }
}
