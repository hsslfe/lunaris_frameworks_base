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
