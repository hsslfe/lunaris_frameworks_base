/*
 * Copyright (C) 2026 The Lunaris Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.keyguard;

import static android.provider.Settings.System.LOCKSCREEN_SOUNDS_ENABLED;

import android.content.ContentResolver;
import android.content.Context;
import android.database.ContentObserver;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.SoundPool;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;

import com.android.systemui.user.domain.interactor.SelectedUserInteractor;
import com.android.systemui.util.settings.SystemSettings;

import java.io.File;
import java.util.EnumMap;
import java.util.concurrent.Executor;

/** Process-lifetime chimes. All pool and request state lives on the serial UI background executor. */
final class KeyguardSoundPlayer {
    private static final String TAG = "KeyguardSoundPlayer";
    private static final long MAX_DELAY_MS = 500;
    private static final String ASUS_LOCK = "/product/media/audio/ui/Asus_Zenfon_Max_Lock.ogg";
    private static final String ASUS_LEGACY = "/product/media/audio/ui/Asus_Zenfone_Max_Lock.ogg";

    enum Sound {
        LOCK(Settings.Global.LOCK_SOUND, "lock_sound_volume"),
        UNLOCK(Settings.Global.UNLOCK_SOUND, "unlock_sound_volume"),
        TRUSTED(Settings.Global.TRUSTED_SOUND, null);

        final String setting;
        final String volume;

        Sound(String setting, String volume) {
            this.setting = setting;
            this.volume = volume;
        }
    }

    private final ContentResolver mResolver;
    private final SystemSettings mSettings;
    private final SelectedUserInteractor mUsers;
    private final Executor mExecutor;
    private final AudioManager mAudio;
    private final float mTrustedGain;
    private Route mMedia;
    private Route mSystem;
    private SoundPool mPlayingPool;
    private int mStream;
    private Request mPending;

    private record Request(Sound sound, int user, long time) {}

    KeyguardSoundPlayer(Context context, SystemSettings settings, SelectedUserInteractor users,
            Executor executor) {
        mResolver = context.getContentResolver();
        mSettings = settings;
        mUsers = users;
        mExecutor = executor;
        mAudio = context.getSystemService(AudioManager.class);
        int db = context.getResources().getInteger(
                com.android.internal.R.integer.config_lockSoundVolumeDb);
        mTrustedGain = (float) Math.pow(10, db / 20.0);
        mExecutor.execute(this::initialize);
    }

    private void initialize() {
        mMedia = new Route(AudioAttributes.USAGE_MEDIA);
        mSystem = new Route(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION);
        for (Sound sound : Sound.values()) {
            mResolver.registerContentObserver(Settings.Global.getUriFor(sound.setting), false,
                    new ContentObserver(null) {
                        @Override
                        public void onChange(boolean selfChange) {
                            mExecutor.execute(() -> reload(sound));
                        }
                    });
            reload(sound);
        }
    }

    private void reload(Sound sound) {
        if (mPending != null && mPending.sound() == sound) mPending = null;
        String path = Settings.Global.getString(mResolver, sound.setting);
        // Old selections include the missing 'e' in the shipped Zenfon filename.
        if (ASUS_LEGACY.equals(path) && !new File(path).isFile()) {
            path = ASUS_LOCK;
        } else if (ASUS_LOCK.equals(path) && !new File(path).isFile()) {
            path = ASUS_LEGACY;
        }
        mSystem.replace(sound, path);
        if (sound != Sound.TRUSTED) mMedia.replace(sound, path);
    }

    void play(Sound sound) {
        Request request = new Request(sound, mUsers.getSelectedUserId(), SystemClock.elapsedRealtime());
        mExecutor.execute(() -> playIfReady(request));
    }

    private void playIfReady(Request request) {
        mPending = null;
        int user = request.user();
        if (mAudio == null || user != mUsers.getSelectedUserId()
                || SystemClock.elapsedRealtime() - request.time() > MAX_DELAY_MS
                || mSettings.getIntForUser(LOCKSCREEN_SOUNDS_ENABLED, 1, user) != 1) return;

        Sound sound = request.sound();
        boolean trusted = sound == Sound.TRUSTED;
        boolean media = !trusted && mSettings.getIntForUser("lock_sound_follow_media", 1, user) != 0;
        if (mAudio.isStreamMute(mAudio.getUiSoundsStreamType())
                || (!trusted && mAudio.isStreamMute(AudioManager.STREAM_SYSTEM))
                || (media && mAudio.isStreamMute(AudioManager.STREAM_MUSIC))) return;

        Route route = media ? mMedia : mSystem;
        Sample sample = route.samples.get(sound);
        if (sample == null) return;
        if (!sample.ready) {
            // Only the most recent event may play after decoding. Recheck policy on completion.
            mPending = request;
            return;
        }
        float gain = trusted ? mTrustedGain : 1f;
        if (!trusted && !media) {
            int percent = mSettings.getIntForUser(sound.volume, 50, user);
            gain = Math.max(0, Math.min(100, percent)) / 100f;
        }
        if (gain == 0f) return;
        if (mStream != 0) mPlayingPool.stop(mStream);
        mPlayingPool = route.pool;
        mStream = route.pool.play(sample.id, gain, gain, 1, 0, 1f);
        if (mStream == 0) {
            Log.w(TAG, "Cannot play " + sound);
        } else if (Log.isLoggable(TAG, Log.DEBUG)) {
            Log.d(TAG, "Played " + sound + " stream=" + mStream
                    + " route=" + (media ? "media" : "system"));
        }
    }

    private static final class Sample {
        final int id;
        boolean ready;

        Sample(int id) {
            this.id = id;
        }
    }

    private final class Route {
        final SoundPool pool;
        final EnumMap<Sound, Sample> samples = new EnumMap<>(Sound.class);

        Route(int usage) {
            pool = new SoundPool.Builder().setMaxStreams(1)
                    .setAudioAttributes(new AudioAttributes.Builder().setUsage(usage)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                    .build();
            pool.setOnLoadCompleteListener((source, id, status) ->
                    mExecutor.execute(() -> onLoaded(id, status)));
        }

        void replace(Sound sound, String path) {
            Sample old = samples.remove(sound);
            if (old != null) pool.unload(old.id);
            if (path == null || path.isEmpty() || "silent".equals(path)) return;
            int id = pool.load(path, 1);
            if (id == 0) {
                Log.w(TAG, "Cannot load " + sound);
                return;
            }
            samples.put(sound, new Sample(id));
        }

        private void onLoaded(int id, int status) {
            for (Sound sound : Sound.values()) {
                Sample sample = samples.get(sound);
                if (sample == null || sample.id != id) continue;
                if (status == 0) {
                    sample.ready = true;
                } else {
                    samples.remove(sound);
                    pool.unload(id);
                    Log.w(TAG, "Cannot decode " + sound + ": " + status);
                }
                if (mPending != null && mPending.sound() == sound) playIfReady(mPending);
                return;
            }
        }
    }
}
