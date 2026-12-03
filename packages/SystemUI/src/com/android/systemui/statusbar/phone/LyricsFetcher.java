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

    private static final long POSITION_POLL_INTERVAL_MS = 1000L;
    private static volatile LyricsFetcher sInstance;

    public static synchronized LyricsFetcher getInstance(Context context) {
        if (sInstance == null) {
            sInstance = new LyricsFetcher(context.getApplicationContext());
        }
        return sInstance;
    }

    public interface Callback {
        void onSyncedLineChanged(String prevLine, String currentLine, String nextLine);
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
            dispatchPlaybackUpdate();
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
    private boolean mPolling;
    private boolean mPlainLyricsDelivered;

    private final Runnable mPollRunnable = new Runnable() {
        @Override
        public void run() {
            dispatchPlaybackUpdate();
            if (mPolling) {
                mMainHandler.postDelayed(this, POSITION_POLL_INTERVAL_MS);
            }
        }
    };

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
                if (callback.needsSyncedLineUpdates()) dispatchPlaybackUpdate();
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
                stopPolling();
                mLastActiveIndex = -1;
            }
        });
    }

    private void replayCurrentStateTo(Callback callback) {
        if (mCurrentResult != null && mActiveController != null) {
            callback.onLyricsAvailable(mActiveController.getPackageName(), mLastFetchedSong,
                    mLastFetchedArtist, mUserId, mCurrentResult);
        }
        if (!mCurrentLines.isEmpty()) {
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
        dispatchPlaybackUpdate();
    }

    private void detachActiveController() {
        if (mActiveController != null) {
            mActiveController.unregisterCallback(mControllerCallback);
            mActiveController = null;
        }
        stopPolling();
        clearLyrics();
    }

    private void clearLyrics() {
        ++mFetchGeneration;
        stopPolling();
        mWorkerHandler.removeCallbacksAndMessages(null);
        mCurrentResult = null;
        mCurrentLines = Collections.emptyList();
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
        String artist = metadata.getString(MediaMetadata.METADATA_KEY_ARTIST);
        if (TextUtils.isEmpty(song) || TextUtils.isEmpty(artist)) {
            clearLyrics();
            return;
        }
        if (TextUtils.equals(song, mLastFetchedSong) && TextUtils.equals(artist, mLastFetchedArtist)) {
            return; // already fetched / fetching this track
        }
        clearLyrics();
        mLastFetchedSong = song;
        mLastFetchedArtist = artist;
        final int generation = mFetchGeneration;

        final int userId = mUserId;
        final String packageName = mActiveController.getPackageName();
        final String mediaId = metadata.getString(MediaMetadata.METADATA_KEY_MEDIA_ID);
        final String album = metadata.getString(MediaMetadata.METADATA_KEY_ALBUM);
        final long duration = metadata.getLong(MediaMetadata.METADATA_KEY_DURATION);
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
                for (Callback cb : mCallbacks) {
                    cb.onLyricsAvailable(packageName, song, artist, userId, result);
                }
                if (!mCurrentLines.isEmpty()) {
                    dispatchPlaybackUpdate();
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

    private void startPolling() {
        if (mPolling) return;
        mPolling = true;
        mMainHandler.post(mPollRunnable);
    }

    private void stopPolling() {
        mPolling = false;
        mMainHandler.removeCallbacks(mPollRunnable);
    }

    private boolean needsLineUpdates() {
        for (Callback callback : mCallbacks) {
            if (callback.needsSyncedLineUpdates()) return true;
        }
        return false;
    }

    private void dispatchPlaybackUpdate() {
        if (!needsLineUpdates()) {
            stopPolling();
            mLastActiveIndex = -1;
            return;
        }
        if (mActiveController == null || mCurrentLines.isEmpty()) return;
        PlaybackState state = mActiveController.getPlaybackState();
        if (state == null) return;

        int playbackState = state.getState();
        boolean isPlaying = playbackState == PlaybackState.STATE_PLAYING;

        if (!isPlaying) {
            if (mLastActiveIndex != -1) {
                mLastActiveIndex = -1;
                for (Callback cb : mCallbacks) cb.onSyncedLineChanged(null, null, null);
            }
            stopPolling();
            return;
        }

        if (!mPolling) {
            startPolling();
        }

        long positionMs = state.getPosition();
        long elapsed = SystemClock.elapsedRealtime() - state.getLastPositionUpdateTime();
        positionMs += (long) (elapsed * state.getPlaybackSpeed());
        positionMs = Math.max(0, positionMs);

        int activeIndex = -1;
        for (int i = 0; i < mCurrentLines.size(); i++) {
            if (positionMs >= mCurrentLines.get(i).timestampMs) {
                activeIndex = i;
            } else {
                break;
            }
        }

        if (activeIndex != mLastActiveIndex) {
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
                cb.onSyncedLineChanged(prevOut, currentOut, nextOut);
            }
        }
    }

}
