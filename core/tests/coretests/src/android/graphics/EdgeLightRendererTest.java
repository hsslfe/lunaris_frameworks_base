/*
 * Copyright (C) 2026 Lunaris AOSP
 * SPDX-License-Identifier: Apache-2.0
 */
package android.graphics;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.SmallTest;

import com.android.internal.graphics.EdgeLightRenderer;

import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
@SmallTest
public class EdgeLightRendererTest {
    private static final int WIDTH = 120;
    private static final int HEIGHT = 240;
    private static final float[] RADII = {16, 16, 20, 20, 12, 12, 18, 18};
    private static final String[] EFFECTS = {
            "none", "breathing", "wave", "sparkle", "chase", "comet"
    };
    private static final String[] SIDES = {"both", "left", "right"};
    private static final float[] PHASES = {0f, 0.13f, 0.33f, 0.63f, 0.87f};
    private static final String[] DESIGNS = {
            "chase_around", "mirror_rain", "corner_out", "fire_dance",
            "side_ripples", "flat_ripples", "flat_bars", "side_bars", "flat_streaks",
            "side_streaks", "side_flutter", "flat_flutter", "flat_waves", "side_waves",
            "waves_around", "lights_around", "bars_around", "side_braids", "side_lights",
            "serial_lights", "serials_around", "snow_particles", "bubble_particles",
            "dot_particles", "strings_around"
    };

    @Test
    public void defaultEffectsRespectSideSelection() {
        EdgeLightRenderer renderer = new EdgeLightRenderer();
        for (String effect : EFFECTS) {
            for (String side : SIDES) {
                for (float phase : PHASES) {
                    Bitmap bitmap = render(renderer, "default", effect, side, phase);
                    String description = effect + "/" + side + "/" + phase;
                    assertEquals(description + " left", !"right".equals(side),
                            hasPixels(bitmap, false));
                    assertEquals(description + " right", !"left".equals(side),
                            hasPixels(bitmap, true));
                    bitmap.recycle();
                }
            }
        }
    }

    @Test
    public void animatedHighlightSurvivesOnEachSelectedSide() {
        EdgeLightRenderer renderer = new EdgeLightRenderer();
        for (String effect : new String[]{"chase", "comet"}) {
            for (String side : SIDES) {
                for (float phase : PHASES) {
                    Bitmap bitmap = render(renderer, "default", effect, side, phase);
                    for (int edge = 0; edge < 2; edge++) {
                        int x = edge == 0 ? 3 : WIDTH - 3;
                        boolean hasHighlight = false;
                        for (int y = 0; y < HEIGHT; y++) {
                            // The background track is translucent. Only the head is opaque.
                            if (Color.alpha(bitmap.getPixel(x, y)) == 255) {
                                hasHighlight = true;
                                break;
                            }
                        }
                        assertEquals(effect + "/" + side + "/" + phase + "/" + edge,
                                "both".equals(side) || (edge == 0) == "left".equals(side),
                                hasHighlight);
                    }
                    bitmap.recycle();
                }
            }
        }
    }

    @Test
    public void frameAndDesignsIgnoreDefaultSideSelection() {
        EdgeLightRenderer renderer = new EdgeLightRenderer();
        for (String effect : EFFECTS) {
            assertSideIndependent(renderer, "rounded", effect);
        }
        for (String style : DESIGNS) {
            assertSideIndependent(renderer, style, "none");
        }
    }

    @Test
    public void invalidOrMissingSideFallsBackToBoth() {
        EdgeLightRenderer renderer = new EdgeLightRenderer();
        for (String side : new String[]{null, "", "invalid"}) {
            Bitmap bitmap = render(renderer, "default", "none", side, 0.5f);
            assertTrue(hasPixels(bitmap, false));
            assertTrue(hasPixels(bitmap, true));
            bitmap.recycle();
        }
    }

    private static void assertSideIndependent(EdgeLightRenderer renderer, String style,
            String effect) {
        Bitmap both = render(renderer, style, effect, "both", 0.37f);
        for (String side : new String[]{"left", "right"}) {
            Bitmap single = render(renderer, style, effect, side, 0.37f);
            assertTrue(style + "/" + effect + "/" + side, both.sameAs(single));
            single.recycle();
        }
        both.recycle();
    }

    private static Bitmap render(EdgeLightRenderer renderer, String style, String effect,
            String side, float phase) {
        Bitmap bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888);
        renderer.configure(style, effect, 6f, 35, 30, 50, 0, 0.15f, 0.5f);
        renderer.setSide(side);
        renderer.setColor(Color.WHITE, false);
        renderer.setBounds(WIDTH, HEIGHT, RADII);
        renderer.draw(new Canvas(bitmap), phase);
        return bitmap;
    }

    private static boolean hasPixels(Bitmap bitmap, boolean right) {
        int startX = right ? WIDTH / 2 : 0;
        int endX = right ? WIDTH : WIDTH / 2;
        for (int y = 24; y < HEIGHT - 24; y++) {
            for (int x = startX; x < endX; x++) {
                if (Color.alpha(bitmap.getPixel(x, y)) > 0) return true;
            }
        }
        return false;
    }
}
