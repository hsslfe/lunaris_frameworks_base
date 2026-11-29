/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-FileCopyrightText: DerpFest AOSP
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.statusbar.phone;

import android.content.Context;
import android.provider.Settings;
import android.text.TextUtils;

import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Resolves a track to line lyrics using the same sources and preference order as the status-bar
 * lyric view.
 */
public final class StatusBarLyricFetcher {
    public static final String WORD_TIMING = "status_bar_lyric_word_timing";
    public static final String SOURCES = "status_bar_lyric_sources";
    public static final String CUSTOM_SOURCES = "status_bar_lyric_custom_sources";
    public static final String SHOW_TRANSLATION = "status_bar_lyric_show_translation";
    public static final String TRANSLATION_TARGET = "status_bar_lyric_translation_target";
    public static final String TRANSLATION_WIFI_ONLY = "status_bar_lyric_translation_wifi_only";
    public static final String TRANSLATION_ONLINE = "status_bar_lyric_translation_online";

    static final String[] SETTINGS = {WORD_TIMING, SOURCES, CUSTOM_SOURCES, SHOW_TRANSLATION,
            TRANSLATION_TARGET, TRANSLATION_WIFI_ONLY, TRANSLATION_ONLINE};
    public static final class TimedWord {
        public final long beginMs;
        public final long endMs;
        public final String text;

        public TimedWord(long beginMs, long endMs, String text) {
            this.beginMs = beginMs;
            this.endMs = endMs;
            this.text = text;
        }
    }

    public static final class TimedLine {
        public final long timestampMs;
        public final String text;
        public final List<TimedWord> words;
        public final String translation;

        public TimedLine(long timestampMs, String text, List<TimedWord> words) {
            this(timestampMs, text, words, null);
        }

        public TimedLine(long timestampMs, String text, List<TimedWord> words, String translation) {
            this.timestampMs = timestampMs;
            this.text = text;
            this.words = words == null ? Collections.emptyList() : List.copyOf(words);
            this.translation = translation;
        }
    }

    public static final class Result {
        public final String plainLyrics;
        public final String syncedLyrics;
        public final List<TimedLine> lines;

        public Result(String plainLyrics, String syncedLyrics) {
            this(plainLyrics, syncedLyrics, Collections.emptyList());
        }

        public Result(String plainLyrics, String syncedLyrics, List<TimedLine> lines) {
            this.plainLyrics = plainLyrics;
            this.syncedLyrics = syncedLyrics;
            this.lines = lines == null ? Collections.emptyList() : List.copyOf(lines);
        }
    }

    private StatusBarLyricFetcher() {
    }

    /** Fetches lyrics for one track. Returns null when no source has a usable lyric. */
    @Nullable
    public static Result fetch(
            Context context,
            int userId,
            @Nullable String packageName,
            @Nullable String mediaId,
            @Nullable String title,
            @Nullable String artist,
            @Nullable String album,
            long durationMs) {
        if (context == null || TextUtils.isEmpty(title)) {
            return null;
        }
        boolean wordTimingEnabled = Settings.Secure.getIntForUser(
                context.getContentResolver(),
                WORD_TIMING,
                0,
                userId) != 0;
        String sourceSetting = Settings.Secure.getStringForUser(
                context.getContentResolver(),
                SOURCES,
                userId);
        if ("custom".equals(sourceSetting)) {
            sourceSetting = Settings.Secure.getStringForUser(
                    context.getContentResolver(), CUSTOM_SOURCES, userId);
        }
        LyricSource.Track track = new LyricSource.Track(
                packageName, mediaId, title, artist, album, durationMs);
        try {
            LyricSource.Lyrics lyrics = null;
            List<LyricSource> sources = LyricSourceFactory.create(sourceSetting);
            if (wordTimingEnabled) {
                for (LyricSource source : sources) {
                    if (Thread.currentThread().isInterrupted()) {
                        return null;
                    }
                    LyricSource.Lyrics enhancedLyrics = source.fetchEnhanced(track);
                    if (enhancedLyrics != null && enhancedLyrics.hasWordTiming()) {
                        lyrics = enhancedLyrics;
                        break;
                    }
                }
            }
            if (lyrics == null) {
                for (LyricSource source : sources) {
                    if (Thread.currentThread().isInterrupted()) {
                        return null;
                    }
                    lyrics = source.fetch(track);
                    if (lyrics != null) {
                        break;
                    }
                }
            }
            boolean translate = showTranslation(context, userId);
            if (lyrics != null && translate
                    && !Thread.currentThread().isInterrupted()) {
                try {
                    lyrics = LyricTranslator.apply(
                            context, userId, lyrics, translationTarget(context, userId),
                            translationWifiOnly(context, userId),
                            Settings.Secure.getIntForUser(context.getContentResolver(),
                                    TRANSLATION_ONLINE, 0, userId) != 0);
                } catch (RuntimeException e) {
                    // A missing or failing translation service must not discard the lyric.
                    translate = false;
                    android.util.Log.w("StatusBarLyricFetcher", "Translation unavailable", e);
                }
            }
            return toResult(lyrics, wordTimingEnabled, translate);
        } catch (Exception e) {
            if (Thread.currentThread().isInterrupted()) {
                Thread.currentThread().interrupt();
            }
            return null;
        }
    }

    @Nullable
    private static Result toResult(@Nullable LyricSource.Lyrics lyrics,
            boolean wordTimingEnabled, boolean translate) {
        if (lyrics == null) {
            return null;
        }
        StringBuilder plain = new StringBuilder();
        StringBuilder synced = new StringBuilder();
        List<TimedLine> lines = new ArrayList<>();
        for (LyricSource.Cue cue : lyrics.getCues()) {
            if (cue == null || (TextUtils.isEmpty(cue.text) && lines.isEmpty())) {
                continue;
            }
            if (plain.length() > 0) {
                plain.append('\n');
            }
            plain.append(cue.text == null ? "" : cue.text);
            if (synced.length() > 0) {
                synced.append('\n');
            }
            synced.append(formatLrcTimestamp(cue.timestampMs))
                    .append(cue.text == null ? "" : cue.text);
            lines.add(new TimedLine(
                    cue.timestampMs, cue.text,
                    wordTimingEnabled ? timedWords(cue) : Collections.emptyList(),
                    translate ? cue.translatedText : null));
        }
        if (plain.length() == 0) {
            String unsynced = lyrics.getUnsyncedLyrics();
            if (TextUtils.isEmpty(unsynced)) {
                return null;
            }
            return new Result(unsynced, null, Collections.emptyList());
        }
        return new Result(plain.toString(), synced.toString(), lines);
    }

    private static boolean showTranslation(Context context, int userId) {
        return Settings.Secure.getIntForUser(
                context.getContentResolver(),
                SHOW_TRANSLATION,
                0,
                userId) != 0;
    }

    private static String translationTarget(Context context, int userId) {
        return Settings.Secure.getStringForUser(
                context.getContentResolver(),
                TRANSLATION_TARGET,
                userId);
    }

    private static boolean translationWifiOnly(Context context, int userId) {
        return Settings.Secure.getIntForUser(
                context.getContentResolver(),
                TRANSLATION_WIFI_ONLY,
                1,
                userId) != 0;
    }

    private static List<TimedWord> timedWords(LyricSource.Cue cue) {
        if (cue.words == null || cue.words.isEmpty()) {
            return Collections.emptyList();
        }
        List<TimedWord> words = new ArrayList<>();
        for (LyricSource.Word word : cue.words) {
            if (word == null || TextUtils.isEmpty(word.text)) {
                continue;
            }
            words.add(new TimedWord(word.beginMs, word.endMs, word.text));
        }
        return words;
    }

    private static String formatLrcTimestamp(long timestampMs) {
        long clamped = Math.max(0, timestampMs);
        long minutes = clamped / 60000L;
        long seconds = (clamped % 60000L) / 1000L;
        long centiseconds = (clamped % 1000L) / 10L;
        return String.format(Locale.US, "[%02d:%02d.%02d]", minutes, seconds, centiseconds);
    }
}
