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

package com.android.systemui.statusbar.phone;

import android.app.ActivityManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.ContentObserver;
import android.os.UserHandle;
import android.provider.Settings;
import android.content.Context;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.Log;


import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;

public class LyricsFetcher {

    private static final String TAG = "LyricsFetcher";

    private static volatile LyricsFetcher sInstance;

    public static synchronized LyricsFetcher getInstance(Context context) {
        if (sInstance == null) {
            sInstance = new LyricsFetcher(context.getApplicationContext());
        }
        return sInstance;
    }

    public static class LyricLine {
        public final long timestampMs;
        public final String text;

        public LyricLine(long timestampMs, String text) {
            this.timestampMs = timestampMs;
            this.text = text;
        }
    }

    private List<LyricLine> mDisplayLines = Collections.emptyList();

    public interface Callback {
        default void onLyricPosition(List<LyricLine> lines, int index, boolean advance) {}
        default void onSyncedLineChanged(String prevLine, String currentLine, String nextLine) {}
        void onPlainLyricsAvailable(String plainLyrics);
        void onLyricsCleared();

        // Full, immutable track result for consumers with their own playback timeline.
        default void onLyricsAvailable(String packageName, String title, String artist,
                int userId, StatusBarLyricFetcher.Result result) { }

        default boolean needsSyncedLineUpdates() { return true; }
    }

    private final Context mContext;
    private final MediaSessionManager mMediaSessionManager;
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());
    private final HandlerThread mWorkerThread;
    private final Handler mWorkerHandler;

    private final Set<Callback> mCallbacks = new CopyOnWriteArraySet<>();
    private boolean mStarted;
    private int mUserId;
    private StatusBarLyricFetcher.Result mCurrentResult;
    private final ContentObserver mSettingsObserver = new ContentObserver(mMainHandler) {
        @Override
        public void onChange(boolean selfChange) {
            if (!mStarted) return;
            clearLyrics();
            maybeFetchForCurrentMetadata();
        }
    };
    private final BroadcastReceiver mUserReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (!mStarted || !Intent.ACTION_USER_SWITCHED.equals(intent.getAction())) return;
            int user = ActivityManager.getCurrentUser();
            if (user == mUserId) return;
            mMediaSessionManager.removeOnActiveSessionsChangedListener(mSessionsChangedListener);
            detachActiveController();
            mUserId = user;
            registerSessions();
        }
    };

    private MediaController mActiveController;
    public MediaController getActiveController() {
        return mActiveController;
    }
    private final MediaController.Callback mControllerCallback = new MediaController.Callback() {
        @Override
        public void onPlaybackStateChanged(PlaybackState state) {
            dispatchPlaybackUpdate(false);
        }

        @Override
        public void onMetadataChanged(MediaMetadata metadata) {
            maybeFetchForCurrentMetadata();
        }

        @Override
        public void onSessionDestroyed() {
            detachActiveController();
        }
    };

    private final MediaSessionManager.OnActiveSessionsChangedListener mSessionsChangedListener =
            controllers -> attachBestController(controllers);

    private List<StatusBarLyricFetcher.TimedLine> mCurrentLines = Collections.emptyList();
    private String mLastFetchedSong;
    private String mLastFetchedArtist;
    private String mLastPlainLyrics;
    private volatile int mFetchGeneration = 0;
    private int mLastActiveIndex = -1;
    private long mLastDurationMs;
    private boolean mPlainLyricsDelivered;

    private final Runnable mLineUpdate = () -> dispatchPlaybackUpdate(true);

    private LyricsFetcher(Context context) {
        mContext = context.getApplicationContext();
        mMediaSessionManager = mContext.getSystemService(MediaSessionManager.class);
        mWorkerThread = new HandlerThread("LyricsFetcher-worker", Process.THREAD_PRIORITY_BACKGROUND);
        mWorkerThread.start();
        mWorkerHandler = new Handler(mWorkerThread.getLooper());
    }

    public void addCallback(Callback callback) {
        mMainHandler.post(() -> {
            mCallbacks.add(callback);
            if (!mStarted) {
                mStarted = true;
                startInternal();
            } else {
                replayCurrentStateTo(callback);
                if (callback.needsSyncedLineUpdates()) dispatchPlaybackUpdate(false);
            }
        });
    }


    public void removeCallback(Callback callback) {
        mMainHandler.post(() -> {
            mCallbacks.remove(callback);
            if (mCallbacks.isEmpty() && mStarted) {
                mStarted = false;
                stopInternal();
            } else if (!needsLineUpdates()) {
                cancelLineUpdate();
                mLastActiveIndex = -1;
            }
        });
    }

    public void syncSession(MediaController controller, Callback callback) {
        if (!mCallbacks.contains(callback)) return;
        if (controller == null) {
            detachActiveController();
            return;
        }
        if (mActiveController == null
                || !controller.getSessionToken().equals(mActiveController.getSessionToken())) {
            attachBestController(Collections.singletonList(controller));
        } else {
            maybeFetchForCurrentMetadata();
            replayCurrentStateTo(callback);
        }
    }

    public boolean matchesTrack(MediaController controller, String title, String artist) {
        return controller != null && mActiveController != null
                && controller.getSessionToken().equals(mActiveController.getSessionToken())
                && TextUtils.equals(title, mLastFetchedSong)
                && TextUtils.equals(artist, mLastFetchedArtist);
    }

    public boolean isTracking(String packageName) {
        return mActiveController != null
                && TextUtils.equals(packageName, mActiveController.getPackageName());
    }

    public void syncPackage(String packageName, Callback callback) {
        if (mMediaSessionManager == null || !mCallbacks.contains(callback)
                || isTracking(packageName) || isPlaying(mActiveController)) {
            return;
        }
        ComponentName listenerComponent =
                new ComponentName(mContext, com.android.systemui.statusbar.NotificationListener.class);
        try {
            for (MediaController controller
                    : mMediaSessionManager.getActiveSessionsForUser(listenerComponent, UserHandle.of(mUserId))) {
                if (TextUtils.equals(packageName, controller.getPackageName())
                        && isPlaying(controller)) {
                    attachBestController(Collections.singletonList(controller));
                    return;
                }
            }
        } catch (SecurityException e) {
            Log.e(TAG, "Missing notification listener access", e);
        }
    }

    private static boolean isPlaying(MediaController controller) {
        PlaybackState state = controller != null ? controller.getPlaybackState() : null;
        return state != null && state.getState() == PlaybackState.STATE_PLAYING;
    }

    private void replayCurrentStateTo(Callback callback) {
        if (mCurrentResult != null && mActiveController != null) {
            callback.onLyricsAvailable(mActiveController.getPackageName(), mLastFetchedSong,
                    mLastFetchedArtist, mUserId, mCurrentResult);
        }
        if (!mCurrentLines.isEmpty()) {
            callback.onLyricPosition(mDisplayLines, mLastActiveIndex, false);
            if (mLastActiveIndex >= 0) {
                String prev = mLastActiveIndex > 0
                        ? displayLine(mLastActiveIndex - 1) : null;
                String current = displayLine(mLastActiveIndex);
                String next = mLastActiveIndex + 1 < mCurrentLines.size()
                        ? displayLine(mLastActiveIndex + 1) : null;
                callback.onSyncedLineChanged(prev, current, next);
            }
        } else if (mPlainLyricsDelivered && mLastPlainLyrics != null) {
            callback.onPlainLyricsAvailable(mLastPlainLyrics);
        }
    }

    private void startInternal() {
        if (mMediaSessionManager == null) return;
        mUserId = ActivityManager.getCurrentUser();
        for (String key : StatusBarLyricFetcher.SETTINGS) {
            mContext.getContentResolver().registerContentObserver(
                    Settings.Secure.getUriFor(key), false, mSettingsObserver, UserHandle.USER_ALL);
        }
        mContext.registerReceiver(mUserReceiver, new IntentFilter(Intent.ACTION_USER_SWITCHED),
                Context.RECEIVER_EXPORTED);
        registerSessions();
    }

    private void registerSessions() {
        ComponentName listenerComponent =
                new ComponentName(mContext, com.android.systemui.statusbar.NotificationListener.class);
        try {
            UserHandle user = UserHandle.of(mUserId);
            mMediaSessionManager.addOnActiveSessionsChangedListener(
                    listenerComponent, user, mContext.getMainExecutor(), mSessionsChangedListener);
            attachBestController(mMediaSessionManager.getActiveSessionsForUser(listenerComponent, user));
        } catch (SecurityException e) {
            Log.e(TAG, "Missing notification listener access", e);
        }
    }

    private void stopInternal() {
        if (mMediaSessionManager != null) {
            mMediaSessionManager.removeOnActiveSessionsChangedListener(mSessionsChangedListener);
            mContext.getContentResolver().unregisterContentObserver(mSettingsObserver);
            mContext.unregisterReceiver(mUserReceiver);
        }
        detachActiveController();
    }

    private void attachBestController(List<MediaController> controllers) {
        MediaController best = null;
        if (controllers != null) {
            for (MediaController c : controllers) {
                PlaybackState state = c.getPlaybackState();
                if (state != null && state.getState() == PlaybackState.STATE_PLAYING) {
                    best = c;
                    break;
                }
                if (best == null && state != null) {
                    best = c;
                }
            }
        }

        if (best == null) {
            detachActiveController();
            return;
        }
        if (mActiveController != null
                && TextUtils.equals(mActiveController.getPackageName(), best.getPackageName())
                && mActiveController.getSessionToken().equals(best.getSessionToken())) {
            return;
        }

        detachActiveController();
        mActiveController = best;
        mActiveController.registerCallback(mControllerCallback, mMainHandler);
        maybeFetchForCurrentMetadata();
        dispatchPlaybackUpdate(false);
    }

    private void detachActiveController() {
        if (mActiveController != null) {
            mActiveController.unregisterCallback(mControllerCallback);
            mActiveController = null;
        }
        cancelLineUpdate();
        clearLyrics();
    }

    private void clearLyrics() {
        ++mFetchGeneration;
        cancelLineUpdate();
        mWorkerHandler.removeCallbacksAndMessages(null);
        mCurrentResult = null;
        mCurrentLines = Collections.emptyList();
        mDisplayLines = Collections.emptyList();
        mLastFetchedSong = null;
        mLastFetchedArtist = null;
        mLastPlainLyrics = null;
        mLastActiveIndex = -1;
        mPlainLyricsDelivered = false;
        for (Callback cb : mCallbacks) cb.onLyricsCleared();
    }

    private void maybeFetchForCurrentMetadata() {
        if (mActiveController == null) return;
        MediaMetadata metadata = mActiveController.getMetadata();
        if (metadata == null) {
            clearLyrics();
            return;
        }
        String song = metadata.getString(MediaMetadata.METADATA_KEY_TITLE);
        String trackArtist = metadata.getString(MediaMetadata.METADATA_KEY_ARTIST);
        String artist = trackArtist != null ? trackArtist : metadata.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST);
        final long duration = metadata.getLong(MediaMetadata.METADATA_KEY_DURATION);
        if (TextUtils.isEmpty(song) || TextUtils.isEmpty(artist)) {
            clearLyrics();
            return;
        }
        if (TextUtils.equals(song, mLastFetchedSong) && TextUtils.equals(artist, mLastFetchedArtist) && duration == mLastDurationMs) {
            return; // already fetched / fetching this track
        }
        clearLyrics();
        mLastDurationMs = duration;
        mLastFetchedSong = song;
        mLastFetchedArtist = artist;
        final int generation = mFetchGeneration;

        final int userId = mUserId;
        final String packageName = mActiveController.getPackageName();
        final String mediaId = metadata.getString(MediaMetadata.METADATA_KEY_MEDIA_ID);
        final String album = metadata.getString(MediaMetadata.METADATA_KEY_ALBUM);
        mWorkerHandler.post(() -> {
            if (generation != mFetchGeneration) return;
            StatusBarLyricFetcher.Result result = StatusBarLyricFetcher.fetch(
                    mContext, userId, packageName, mediaId, song, artist, album, duration);
            mMainHandler.post(() -> {
                if (generation != mFetchGeneration || userId != mUserId || !mStarted) return;
                if (result == null) {
                    for (Callback cb : mCallbacks) cb.onLyricsCleared();
                    return;
                }
                mCurrentResult = result;
                mCurrentLines = result.lines;
                java.util.ArrayList<LyricLine> lines = new java.util.ArrayList<>(mCurrentLines.size());
                for (int i = 0; i < mCurrentLines.size(); i++) {
                    lines.add(new LyricLine(mCurrentLines.get(i).timestampMs, displayLine(i)));
                }
                mDisplayLines = Collections.unmodifiableList(lines);
                for (Callback cb : mCallbacks) {
                    cb.onLyricsAvailable(packageName, song, artist, userId, result);
                }
                if (!mCurrentLines.isEmpty()) {
                    dispatchPlaybackUpdate(false);
                } else if (!TextUtils.isEmpty(result.plainLyrics)) {
                    mPlainLyricsDelivered = true;
                    mLastPlainLyrics = result.plainLyrics;
                    for (Callback cb : mCallbacks) cb.onPlainLyricsAvailable(result.plainLyrics);
                }
            });
        });
    }

    // Compact consumers use the selected language when a translation exists,
    // while the full Island card can show both original and translated text.
    private String displayLine(int index) {
        StatusBarLyricFetcher.TimedLine line = mCurrentLines.get(index);
        return TextUtils.isEmpty(line.translation) ? line.text : line.translation;
    }

    private void cancelLineUpdate() {
        mMainHandler.removeCallbacks(mLineUpdate);
    }

    private boolean needsLineUpdates() {
        for (Callback callback : mCallbacks) {
            if (callback.needsSyncedLineUpdates()) return true;
        }
        return false;
    }

    private void dispatchPlaybackUpdate(boolean tick) {
        cancelLineUpdate();
        if (!needsLineUpdates()) return;
        if (mActiveController == null || mCurrentLines.isEmpty()) return;
        PlaybackState state = mActiveController.getPlaybackState();
        if (state == null) return;

        int playbackState = state.getState();
        boolean isPlaying = playbackState == PlaybackState.STATE_PLAYING;
        if (!isPlaying) {
            if (mLastActiveIndex != -1) {
                mLastActiveIndex = -1;
                for (Callback cb : mCallbacks) {
                    cb.onLyricPosition(mDisplayLines, -1, false);
                    cb.onSyncedLineChanged(null, null, null);
                }
            }
            return;
        }

        long positionMs = state.getPosition();
        long elapsed = SystemClock.elapsedRealtime() - state.getLastPositionUpdateTime();
        float speed = state.getPlaybackSpeed();
        if (state.getLastPositionUpdateTime() > 0) positionMs += (long) (elapsed * speed);
        positionMs = Math.max(0, positionMs);

        int low = 0;
        int high = mCurrentLines.size();
        while (low < high) {
            int mid = (low + high) >>> 1;
            if (mCurrentLines.get(mid).timestampMs <= positionMs) low = mid + 1;
            else high = mid;
        }
        int activeIndex = low - 1;
        if (state.getLastPositionUpdateTime() > 0) {
            if (speed > 0 && low < mCurrentLines.size()
                    && (mLastDurationMs <= 0 || mCurrentLines.get(low).timestampMs <= mLastDurationMs)) {
                long delta = mCurrentLines.get(low).timestampMs - positionMs;
                mMainHandler.postDelayed(mLineUpdate, Math.max(1L, (long) Math.ceil(delta / speed)));
            } else if (speed < 0 && activeIndex >= 0 && positionMs > 0) {
                long delta = positionMs - mCurrentLines.get(activeIndex).timestampMs + 1;
                mMainHandler.postDelayed(mLineUpdate, Math.max(1L, (long) Math.ceil(delta / -speed)));
            }
        }

        if (activeIndex != mLastActiveIndex) {
            boolean advance = tick && mLastActiveIndex >= 0 && activeIndex == mLastActiveIndex + 1;
            mLastActiveIndex = activeIndex;
            String prev = activeIndex > 0
                    ? displayLine(activeIndex - 1) : null;
            String current = activeIndex >= 0
                    ? displayLine(activeIndex) : null;
            String next = activeIndex >= 0 && activeIndex + 1 < mCurrentLines.size()
                    ? displayLine(activeIndex + 1) : null;
            String prevOut = TextUtils.isEmpty(prev) ? null : prev;
            String currentOut = TextUtils.isEmpty(current) ? null : current;
            String nextOut = TextUtils.isEmpty(next) ? null : next;
            for (Callback cb : mCallbacks) {
                cb.onLyricPosition(mDisplayLines, activeIndex, advance);
                cb.onSyncedLineChanged(prevOut, currentOut, nextOut);
            }
        }
    }

}
