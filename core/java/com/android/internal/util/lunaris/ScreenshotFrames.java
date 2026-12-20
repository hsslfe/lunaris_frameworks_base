// SPDX-License-Identifier: Apache-2.0
package com.android.internal.util.lunaris;

import android.content.ContentResolver;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.UserHandle;
import android.provider.Settings;
import android.util.Log;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Shared offline frame renderer for Settings and SystemUI. Worker threads only. @hide */
public final class ScreenshotFrames {
    public static final String ENABLED = "lunaris_screenshot_frame_enabled";
    public static final String RECORDINGS = "lunaris_screenshot_frame_recordings";
    public static final String MODEL = "lunaris_screenshot_frame_model";
    public static final String REAR = "lunaris_screenshot_frame_rear";
    public static final String HIDE_NOTCH = "lunaris_screenshot_frame_hide_notch";
    public static final String LABEL = "lunaris_screenshot_frame_label";
    public static final String MARGIN = "lunaris_screenshot_frame_margin";
    public static final String BACKGROUND = "lunaris_screenshot_frame_background";
    public static final String DEFAULT_ID = "9100000000000015";
    private static final String DIR = "lunaris_frames/";
    private static final String TAG = "ScreenshotFrames";

    private ScreenshotFrames() {}

    /** @hide */
    public static final class Frame {
        public final String id;
        public final String name;
        private final int left, top, width, height, radius;

        private Frame(String[] fields) {
            id = fields[0];
            name = fields[1];
            left = Integer.parseInt(fields[2]);
            top = Integer.parseInt(fields[3]);
            width = Integer.parseInt(fields[4]);
            height = Integer.parseInt(fields[5]);
            radius = Integer.parseInt(fields[6]);
        }

        public boolean hasRear() {
            return id.startsWith("91");
        }
    }

    public static List<Frame> catalog() throws IOException {
        List<Frame> frames = new ArrayList<>();
        try (BufferedReader in = new BufferedReader(new InputStreamReader(
                Resources.getSystem().getAssets().open(DIR + "catalog.tsv"),
                StandardCharsets.UTF_8))) {
            String line;
            while ((line = in.readLine()) != null) {
                frames.add(new Frame(line.split("\t")));
            }
        }
        return frames;
    }

    // Callers own the returned bitmap only when it differs from the input.
    public static Bitmap apply(ContentResolver resolver, UserHandle owner, Bitmap source) {
        try {
            int user = owner.getIdentifier();
            if (Settings.Global.getInt(resolver, ENABLED, 0) != 1) return source;
            return renderSelected(resolver, user, source, null);
        } catch (IOException | RuntimeException | OutOfMemoryError e) {
            Log.w(TAG, "Saving original screenshot after frame failure", e);
        }
        return source;
    }

    /**
     * Returns a caller-owned bezel with a transparent screen for the video compositor.
     * The screen rectangle receives the opening in bitmap coordinates.
     */
    public static Bitmap recordingOverlay(ContentResolver resolver, int user, int width,
            int height, Rect screen) throws IOException {
        screen.set(0, 0, width, height);
        return renderSelected(resolver, user, null, screen);
    }

    private static Bitmap renderSelected(ContentResolver resolver, int user, Bitmap source,
            Rect screen) throws IOException {
        String id = Settings.Secure.getStringForUser(resolver, MODEL, user);
        if (id == null) id = DEFAULT_ID;
        if (id.startsWith("91") && Settings.Secure.getIntForUser(resolver, REAR, 0, user) == 1) {
            id = "92" + id.substring(2);
        }
        for (Frame frame : catalog()) {
            if (!frame.id.equals(id)) continue;
            int background = Settings.Secure.getIntForUser(resolver, BACKGROUND, 0, user);
            // MP4 has no alpha channel. Only the area for the video should be clear.
            if (screen != null && background != 2) background = 1;
            return render(frame, source,
                    Settings.Secure.getIntForUser(resolver, LABEL, 0, user) == 1,
                    Settings.Secure.getIntForUser(resolver, MARGIN, 0, user) == 1,
                    background, Settings.Secure.getIntForUser(resolver, HIDE_NOTCH, 0, user) == 1,
                    null, screen);
        }
        return source;
    }

    public static Bitmap preview(Frame frame, boolean label, boolean margin, int background)
            throws IOException {
        return preview(frame, label, margin, background, false);
    }

    public static Bitmap preview(Frame frame, boolean label, boolean margin, int background,
            boolean hideNotch) throws IOException {
        return preview(frame, label, margin, background, hideNotch, null);
    }

    /** Draw a caller-owned software wallpaper only inside the preview's screen opening. */
    public static Bitmap preview(Frame frame, boolean label, boolean margin, int background,
            boolean hideNotch, Bitmap wallpaper) throws IOException {
        return render(frame, null, label, margin, background, hideNotch, wallpaper, null);
    }

    private static synchronized Bitmap render(Frame f, Bitmap source, boolean label, boolean margin,
            int background, boolean hideNotch, Bitmap wallpaper, Rect screen) throws IOException {
        boolean preview = source == null && screen == null;
        int width = screen != null ? screen.width() : preview ? 360 : source.getWidth();
        int height = screen != null ? screen.height() : preview ? 800 : source.getHeight();
        boolean landscape = width > height;
        int w = Math.min(width, height);
        int h = Math.max(width, height);
        if (w < 100 || h > 3 * w) return source;
        // A paired back/front asset can be more than twice as wide as the
        // recording. Fit its entire canvas before allocating the GL texture.
        int sample = preview ? 4 : 1;
        if (screen != null) {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            try (InputStream stream = Resources.getSystem().getAssets().open(DIR + f.id + ".png")) {
                BitmapFactory.decodeStream(stream, null, bounds);
            }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                throw new IOException("Invalid recording frame dimensions");
            }
            float shellWidth = bounds.outWidth * ((float) w / f.width);
            float shellHeight = bounds.outHeight * ((float) h / f.height);
            int border = margin ? 2 * (w / 12) : 0;
            float outWidth = (landscape ? shellHeight : shellWidth) + border;
            float outHeight = (landscape ? shellWidth : shellHeight) + border + (label ? w / 8 : 0);
            float fit = Math.min(1f, Math.min(width / outWidth, height / outHeight));
            fit = Math.min(fit, 2048f / Math.max(outWidth, outHeight));
            w = Math.max(1, Math.round(w * fit));
            h = Math.max(1, Math.round(h * fit));
            screen.set(0, 0, landscape ? h : w, landscape ? w : h);
            while (f.width / (sample * 2) >= w && f.height / (sample * 2) >= h) {
                sample *= 2;
            }
        }
        float sx = (float) w / f.width;
        float sy = (float) h / f.height;
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inScaled = false;
        options.inSampleSize = sample;
        Bitmap shell = null;
        Bitmap pixels = source;
        Bitmap output = null;
        boolean complete = false;
        try (InputStream stream = Resources.getSystem().getAssets().open(DIR + f.id + ".png")) {
            shell = BitmapFactory.decodeStream(stream, null, options);
            if (shell == null) throw new IOException("Invalid shell");
            int fw = Math.round(shell.getWidth() * options.inSampleSize * sx);
            int fh = Math.round(shell.getHeight() * options.inSampleSize * sy);
            int pad = margin ? w / 12 : 0;
            int ow = (landscape ? fh : fw) + 2 * pad;
            int oh = (landscape ? fw : fh) + 2 * pad + (label ? w / 8 : 0);
            // Bound temporary allocations on high-resolution displays and multi-window captures.
            if ((long) ow * oh > 10000000) return source;
            if (source != null && source.getConfig() == Bitmap.Config.HARDWARE) {
                pixels = source.copy(Bitmap.Config.ARGB_8888, false);
                if (pixels == null) return source;
            }
            output = Bitmap.createBitmap(ow, oh, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(output);
            if (background == 1) canvas.drawColor(Color.BLACK);
            if (background == 2) canvas.drawColor(Color.WHITE);
            Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            canvas.save();
            canvas.translate(pad, pad);
            if (landscape) {
                canvas.translate(0, fw);
                canvas.rotate(-90);
            }
            canvas.save();
            canvas.translate(Math.round(f.left * sx), Math.round(f.top * sy));
            Path aperture = new Path();
            aperture.addRoundRect(new RectF(0, 0, w, h), (f.radius - 3) * sx,
                    (f.radius - 3) * sy, Path.Direction.CW);
            canvas.clipPath(aperture);
            if (screen != null) {
                int left = Math.round(f.left * sx);
                int top = Math.round(f.top * sy);
                screen.offsetTo(pad + (landscape ? top : left),
                        pad + (landscape ? fw - left - w : top));
                canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR);
            } else if (pixels == null && wallpaper != null) {
                float scale = Math.max((float) w / wallpaper.getWidth(),
                        (float) h / wallpaper.getHeight());
                float dx = (w - wallpaper.getWidth() * scale) / 2f;
                float dy = (h - wallpaper.getHeight() * scale) / 2f;
                canvas.drawBitmap(wallpaper, null, new RectF(dx, dy, w - dx, h - dy), paint);
            } else if (pixels == null) {
                paint.setShader(new LinearGradient(0, 0, w, h,
                        new int[]{0xff233d46, 0xff0a161a, 0xff49989e, 0xff0c2327},
                        new float[]{0f, .46f, .73f, .731f}, Shader.TileMode.CLAMP));
                canvas.drawRect(0, 0, w, h, paint);
                paint.setShader(null);
            } else {
                // Rotate the shell only. Preserve screenshot pixels at their captured resolution.
                if (landscape) {
                    canvas.translate(w, 0);
                    canvas.rotate(90);
                }
                canvas.drawBitmap(pixels, null, new RectF(0, 0, pixels.getWidth(),
                        pixels.getHeight()), paint);
            }
            canvas.restore();
            if (hideNotch) {
                // Exclude the top of the screen opening from the shell overlay. Keep the
                // screenshot (including status icons), bezel and rounded corners intact.
                Path top = new Path();
                float x = Math.round(f.left * sx);
                float y = Math.round(f.top * sy);
                float r = f.radius * sy;
                top.addRoundRect(new RectF(x, y, x + w, y + Math.max(2 * r, h * .12f)),
                        f.radius * sx, r, Path.Direction.CW);
                canvas.clipOutPath(top);
            }
            canvas.drawBitmap(shell, null, new RectF(0, 0, fw, fh), paint);
            canvas.restore();
            if (label) {
                paint.setTextAlign(Paint.Align.CENTER);
                paint.setTextSize(w * .047f);
                if (paint.measureText(f.name) > ow * .94f) {
                    paint.setTextSize(paint.getTextSize() * ow * .94f / paint.measureText(f.name));
                }
                paint.setColor(background == 2 ? Color.BLACK : Color.WHITE);
                if (background == 0) paint.setShadowLayer(w * .008f, 0, 1, Color.BLACK);
                canvas.drawText(f.name, ow / 2f, oh - pad - w * .05f, paint);
            }
            complete = true;
            return output;
        } finally {
            if (shell != null) shell.recycle();
            if (pixels != null && pixels != source) pixels.recycle();
            if (!complete && output != null) output.recycle();
        }
    }
}
