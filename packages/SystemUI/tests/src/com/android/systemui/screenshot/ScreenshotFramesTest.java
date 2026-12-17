// SPDX-License-Identifier: Apache-2.0
package com.android.systemui.screenshot;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.testing.AndroidTestingRunner;

import androidx.test.filters.MediumTest;

import com.android.internal.util.lunaris.ScreenshotFrames;
import com.android.internal.util.lunaris.ScreenshotFrames.Frame;
import com.android.systemui.SysuiTestCase;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.HashMap;
import java.util.Map;

@RunWith(AndroidTestingRunner.class)
@MediumTest
public class ScreenshotFramesTest extends SysuiTestCase {
    @Test
    public void catalogHasUniqueIdsAndMatchingRearVariants() throws Exception {
        Map<String, Frame> catalog = new HashMap<>();
        for (Frame frame : ScreenshotFrames.catalog()) {
            assertTrue(frame.id.matches("[0-9]+"));
            assertTrue(!catalog.containsKey(frame.id));
            catalog.put(frame.id, frame);
        }
        assertNotNull(catalog.get(ScreenshotFrames.DEFAULT_ID));
        for (Frame frame : catalog.values()) {
            if (frame.hasRear()) {
                Frame rear = catalog.get("92" + frame.id.substring(2));
                assertNotNull(rear);
                assertEquals(frame.name, rear.name);
            }
        }
    }

    @Test
    public void hidingCameraOnlyChangesTheTopOfTheScreen() throws Exception {
        Frame redmi = ScreenshotFrames.catalog().stream()
                .filter(f -> f.id.equals("20208664284561632")).findFirst().get();
        Bitmap original = ScreenshotFrames.preview(redmi, false, false, 0);
        Bitmap clean = ScreenshotFrames.preview(redmi, false, false, 0, true);
        try {
            int center = original.getWidth() / 2;
            boolean changed = false;
            for (int y = 20; y < 50; y++) {
                for (int x = center - 12; x <= center + 12; x++) {
                    changed |= original.getPixel(x, y) != clean.getPixel(x, y);
                }
            }
            assertTrue(changed);
            for (int y = 0; y < original.getHeight(); y++) {
                assertEquals(original.getPixel(4, y), clean.getPixel(4, y));
                if (y < 12 || y > 220) {
                    assertEquals(original.getPixel(center, y), clean.getPixel(center, y));
                }
            }
        } finally {
            original.recycle();
            clean.recycle();
        }
    }

    @Test
    public void wallpaperIsCenterCroppedWithoutResizingPreview() throws Exception {
        Frame frame = ScreenshotFrames.catalog().stream()
                .filter(f -> f.id.equals(ScreenshotFrames.DEFAULT_ID)).findFirst().get();
        Bitmap wallpaper = Bitmap.createBitmap(800, 200, Bitmap.Config.ARGB_8888);
        wallpaper.eraseColor(Color.RED);
        // A 360x800 center crop sees only the middle 90 pixels of this panorama.
        android.graphics.Paint paint = new android.graphics.Paint();
        paint.setColor(Color.GREEN);
        new android.graphics.Canvas(wallpaper).drawRect(350, 0, 450, 200, paint);
        Bitmap plain = ScreenshotFrames.preview(frame, false, true, 0);
        Bitmap result = ScreenshotFrames.preview(frame, false, true, 0, false, wallpaper);
        try {
            assertEquals(plain.getWidth(), result.getWidth());
            assertEquals(plain.getHeight(), result.getHeight());
            assertEquals(Color.TRANSPARENT, result.getPixel(0, 0));
            int centerX = result.getWidth() / 2;
            int centerY = result.getHeight() / 2;
            assertEquals(Color.GREEN, result.getPixel(centerX - 100, centerY));
            assertEquals(Color.GREEN, result.getPixel(centerX + 100, centerY));
            assertTrue(!wallpaper.isRecycled());
        } finally {
            result.recycle();
            plain.recycle();
            wallpaper.recycle();
        }
    }

    @Test
    public void previewUsesSelectedShellAndExportOptions() throws Exception {
        Frame selected = ScreenshotFrames.catalog().stream()
                .filter(f -> f.id.equals(ScreenshotFrames.DEFAULT_ID)).findFirst().get();
        Bitmap plain = ScreenshotFrames.preview(selected, false, false, 0);
        Bitmap styled = ScreenshotFrames.preview(selected, true, true, 2);
        try {
            assertEquals(Color.TRANSPARENT, plain.getPixel(0, 0));
            assertEquals(255, Color.alpha(plain.getPixel(plain.getWidth() / 2, plain.getHeight() / 2)));
            assertEquals(Color.WHITE, styled.getPixel(0, 0));
            assertTrue(styled.getWidth() > plain.getWidth());
            assertTrue(styled.getHeight() > plain.getHeight());
        } finally {
            plain.recycle();
            styled.recycle();
        }
    }
}
