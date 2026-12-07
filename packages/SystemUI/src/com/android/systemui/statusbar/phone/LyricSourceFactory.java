/*
 * Copyright (C) 2026 The uwuAOSP Project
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

import android.text.TextUtils;

import java.util.ArrayList;
import java.util.List;

final class LyricSourceFactory {
    private LyricSourceFactory() {
    }

    static List<LyricSource> create(String configuredSources) {
        ArrayList<LyricSource> sources = new ArrayList<>();
        // Preserve Lunaris's existing LRCLIB default. The third-party Apple
        // Music proxy and custom HTTPS endpoints require an explicit selection.
        if (TextUtils.isEmpty(configuredSources) || "lrclib".equals(configuredSources)) {
            sources.add(new LrcLibLyricSource());
            return sources;
        }
        if ("apple_lrclib".equals(configuredSources)) {
            sources.add(new AppleMusicLyricSource());
            sources.add(new LrcLibLyricSource());
            return sources;
        }
        for (String source : configuredSources.split(";")) {
            source = source.trim();
            if (sources.size() >= 4) break;
            try {
                java.net.URI uri = new java.net.URI(source);
                if ("https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null
                        && uri.getUserInfo() == null && uri.getQuery() == null
                        && uri.getFragment() == null) {
                    sources.add(new HttpLyricSource(source));
                }
            } catch (java.net.URISyntaxException ignored) { }

        }
        // Keep the existing provider as fallback when custom endpoints fail.
        sources.add(new LrcLibLyricSource());
        return sources;
    }
}
