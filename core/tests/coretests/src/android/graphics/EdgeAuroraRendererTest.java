/*
 * Copyright (C) 2026 Lunaris AOSP
 * SPDX-License-Identifier: Apache-2.0
 */
package android.graphics;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.SmallTest;

import com.android.internal.util.lunaris.EdgeAuroraConfig.Edge;
import com.android.internal.util.lunaris.EdgeAuroraConfig.Motion;
import com.android.internal.util.lunaris.EdgeAuroraConfig.Profile;
import com.android.internal.util.lunaris.EdgeAuroraRenderer;

import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
@SmallTest
public class EdgeAuroraRendererTest {
    @Test
    public void cachedGradientsMatchFreshAcrossProfilesAndMotion() {
        EdgeAuroraRenderer renderer = new EdgeAuroraRenderer();
        Profile profile = new Profile("test");
        for (int pass = 0; pass < 2; pass++) {
            for (Motion motion : Motion.values()) {
                for (Edge edge : Edge.values()) {
                    profile.motion = motion;
                    profile.edge = edge;
                    profile.color = pass == 0 ? Color.CYAN : Color.MAGENTA;
                    profile.thickness = pass == 0 ? 5f : 11f;
                    profile.bloom = pass == 0 ? 12f : 24f;
                    profile.position = pass == 0 ? .15f : .36f;
                    profile.length = pass == 0 ? .35f : .48f;
                    int width = pass == 0 ? 180 : 220;
                    int height = pass == 0 ? 320 : 360;
                    for (float phase : new float[]{.23f, 1.31f, .23f}) {
                        Bitmap cached = render(renderer, profile, width, height, phase, 173);
                        Bitmap fresh = render(new EdgeAuroraRenderer(), profile,
                                width, height, phase, 173);
                        String description = motion + "/" + edge + "/" + pass + "/" + phase;
                        assertTrue(description, cached.sameAs(fresh));
                        assertTrue(description + " visible", hasPixels(cached));
                        cached.recycle();
                        fresh.recycle();
                    }
                }
            }
        }
    }

    @Test
    public void zeroOpacityDoesNotDrawOrDisturbCachedGradients() {
        EdgeAuroraRenderer renderer = new EdgeAuroraRenderer();
        Profile profile = new Profile("test");
        profile.motion = Motion.AURORA;
        Bitmap before = render(renderer, profile, 180, 320, .75f, 255);
        Bitmap hidden = render(renderer, profile, 180, 320, 1.25f, 0);
        Bitmap after = render(renderer, profile, 180, 320, .75f, 255);
        assertEquals(false, hasPixels(hidden));
        assertTrue(before.sameAs(after));
        before.recycle();
        hidden.recycle();
        after.recycle();
    }

    private static Bitmap render(EdgeAuroraRenderer renderer, Profile profile,
            int width, int height, float phase, int opacity) {
        Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        renderer.draw(new Canvas(bitmap), profile, new RectF(0, 0, width, height),
                1f, phase, opacity);
        return bitmap;
    }

    private static boolean hasPixels(Bitmap bitmap) {
        for (int y = 0; y < bitmap.getHeight(); y++) {
            for (int x = 0; x < bitmap.getWidth(); x++) {
                if (Color.alpha(bitmap.getPixel(x, y)) != 0) return true;
            }
        }
        return false;
    }
}
