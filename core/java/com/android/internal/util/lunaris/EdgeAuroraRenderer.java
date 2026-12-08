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

package com.android.internal.util.lunaris;

import android.graphics.BlendMode;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.util.LruCache;

import com.android.internal.util.lunaris.EdgeAuroraConfig.Profile;

public final class EdgeAuroraRenderer {
    private static final int[] MASK_COLORS = {0, Color.WHITE, Color.WHITE, 0};
    private static final float[] MASK_STOPS = {0f, .14f, .86f, 1f};
    private static final float[] BLOOM_STOPS = {0f, .16f, .42f, .72f, 1f};
    private static final float[] SPOT_STOPS = {0f, .32f, .7f, 1f};

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint spotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mask = new Paint(Paint.ANTI_ALIAS_FLAG);
    // Gradients are immutable: animate their geometry with the canvas, not their native shaders.
    // Bound all caches, including the varying alpha ramps used by pulse and ember.
    private final LruCache<Float, LinearGradient> masks = new LruCache<>(16);
    private final LruCache<Long, LinearGradient> blooms = new LruCache<>(64);
    private final LruCache<Long, RadialGradient> spots = new LruCache<>(128);
    private final LruCache<Long, LinearGradient> auroraGradients = new LruCache<>(16);
    private final LruCache<Long, LinearGradient> cometGradients = new LruCache<>(16);
    private final LruCache<Long, LinearGradient> waveGradients = new LruCache<>(16);
    private final float[] hsv = new float[3];
    private final LruCache<Integer, BlurMaskFilter> blurs = new LruCache<>(64);
    private Canvas canvas;
    private float length, depth, core, time;
    private int color, hot, hotter;

    public EdgeAuroraRenderer() {
        mask.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
        spotPaint.setBlendMode(BlendMode.PLUS);
    }

    public void draw(Canvas target, Profile p, RectF screen, float density, float seconds) {
        draw(target, p, screen, density, seconds, 255);
    }

    public void draw(Canvas target, Profile p, RectF screen, float density, float seconds,
            int opacity) {
        if (screen.isEmpty() || opacity <= 0) return;
        canvas = target;
        color = p.color;
        hot = blend(color, .42f);
        hotter = blend(color, .78f);
        core = p.thickness * density;
        float bloom = p.bloom * 1.35f * density;
        depth = bloom + Math.max(core, 3f * density);
        time = seconds + (p.id.hashCode() & 1023) / 97f;
        boolean vertical = p.edge == EdgeAuroraConfig.Edge.LEFT
                || p.edge == EdgeAuroraConfig.Edge.RIGHT;
        float span = vertical ? screen.height() : screen.width();
        length = Math.min(span, Math.max(52f * density, span * p.length) + bloom * 2f);
        float start = Math.max(0f, Math.min(span - length, span * p.position - bloom));
        int saved = canvas.save();
        switch (p.edge) {
            case TOP: canvas.translate(screen.left + start, screen.top); break;
            case BOTTOM:
                canvas.translate(screen.left + start, screen.bottom); canvas.scale(1f, -1f); break;
            case LEFT:
                canvas.translate(screen.left, screen.top + start);
                canvas.rotate(90f); canvas.scale(1f, -1f); break;
            case RIGHT:
                canvas.translate(screen.right, screen.top + start); canvas.rotate(90f); break;
        }
        int layer = canvas.saveLayerAlpha(0f, 0f, length, depth, opacity);
        switch (p.motion) {
            case BREATHE: breathe(); break;
            case AURORA: aurora(); break;
            case COMET: comet(); break;
            case PULSE: pulse(); break;
            case EMBER: ember(); break;
            case NEON: neon(); break;
            case WAVE: wave(); break;
        }
        LinearGradient maskGradient = masks.get(length);
        if (maskGradient == null) {
            maskGradient = new LinearGradient(0, 0, length, 0,
                    MASK_COLORS, MASK_STOPS, Shader.TileMode.CLAMP);
            masks.put(length, maskGradient);
        }
        mask.setShader(maskGradient);
        canvas.drawRect(0, 0, length, depth, mask);
        canvas.restoreToCount(layer);
        canvas.restoreToCount(saved);
        paint.setShader(null);
        spotPaint.setShader(null);
        canvas = null;
    }

    private void bloom(float alpha, float scale, int tint) {
        float d = Math.max(1f, depth * scale);
        int a0 = alpha(tint, alpha);
        int a1 = alpha(tint, alpha * .62f);
        int a2 = alpha(tint, alpha * .26f);
        int a3 = alpha(tint, alpha * .08f);
        long key = gradientKey(tint, a0, a1, a2, a3);
        LinearGradient gradient = blooms.get(key);
        if (gradient == null) {
            gradient = new LinearGradient(0, 0, 0, 1,
                    new int[]{a0, a1, a2, a3, alpha(tint, 0)},
                    BLOOM_STOPS, Shader.TileMode.CLAMP);
            blooms.put(key, gradient);
        }
        paint.setAlpha(255);
        paint.setShader(gradient);
        int saved = canvas.save();
        canvas.scale(1f, d);
        canvas.drawRect(0, 0, length, 1f, paint);
        canvas.restoreToCount(saved);
    }

    private void line(float alpha, int tint, float thickness, float from, float to) {
        line(alpha, tint, thickness, 0f, from, to, thickness * .9f);
    }

    private void line(float alpha, int tint, float thickness, float offset, float from, float to,
            float blur) {
        paint.setShader(null);
        paint.setColor(alpha(tint, alpha));
        int key = Math.round(blur * 2f);
        BlurMaskFilter filter = blurs.get(key);
        if (filter == null && key > 0) {
            filter = new BlurMaskFilter(key / 2f, BlurMaskFilter.Blur.NORMAL);
            blurs.put(key, filter);
        }
        paint.setMaskFilter(filter);
        canvas.drawRoundRect(from, offset, to, offset + thickness,
                thickness / 2f, thickness / 2f, paint);
        paint.setMaskFilter(null);
    }

    private void spot(float at, float radius, float opacity, int tint, float scale) {
        if (radius < .5f || opacity < .002f) return;
        int a0 = alpha(tint, opacity);
        int a1 = alpha(tint, opacity * .48f);
        int a2 = alpha(tint, opacity * .1f);
        long key = gradientKey(tint, a0, a1, a2, 0);
        RadialGradient gradient = spots.get(key);
        if (gradient == null) {
            gradient = new RadialGradient(0, 0, 1,
                    new int[]{a0, a1, a2, alpha(tint, 0)},
                    SPOT_STOPS, Shader.TileMode.CLAMP);
            spots.put(key, gradient);
        }
        spotPaint.setShader(gradient);
        int saved = canvas.save();
        canvas.scale(1f, scale, at, 0);
        canvas.translate(at, core * .5f);
        canvas.scale(radius, radius);
        float halfCore = core * .5f / radius;
        canvas.drawRect(-1f, -halfCore, 1f, 1f + halfCore, spotPaint);
        canvas.restoreToCount(saved);
    }

    private void wash(float at, float radius, float opacity, int tint) {
        spot(at, radius, opacity, tint, Math.max(.12f, Math.min(.8f, depth * 1.05f / radius)));
    }

    private void breathe() {
        float o = osc(2.1f, 0);
        float swell = .5f + .5f * o * o * (3f - 2f * o);
        bloom(.2f + .32f * swell, 1, color);
        bloom(.36f * swell, .42f, color);
        line(.55f + .42f * swell, hot, core, 0, length);
        line(.3f + .45f * swell, hotter, core * .45f, core * .12f, 0, length, core * .3f);
    }

    private void aurora() {
        int plus = hue(34f), minus = hue(-38f);
        bloom(.26f, 1, color);
        wash((.5f + .4f * sin(time * .55f)) * length, .34f * length, .42f, plus);
        wash((.5f + .42f * sin(time * .41f + 2.1f)) * length, .3f * length, .4f, minus);
        wash((.5f + .36f * sin(time * .73f + 4.2f)) * length, .26f * length, .36f, hot);
        line(.62f, color, core, 0, 0, length, core * 1.3f);
        float start = -(time * .11f % 1f) * length * 1.6f;
        float width = (start + length * 1.6f) - start;
        long key = motionGradientKey(width);
        LinearGradient gradient = auroraGradients.get(key);
        if (gradient == null) {
            gradient = new LinearGradient(0, 0, width, 0,
                    new int[]{color, plus, hotter, minus, color}, null, Shader.TileMode.MIRROR);
            auroraGradients.put(key, gradient);
        }
        movingLine(gradient, start, 0, length);
    }

    private void comet() {
        float tail = Math.min(depth * 3.4f, length * .7f);
        float track = length + tail * 1.4f;
        float head = time * depth * 6.5f % track - tail * .2f;
        bloom(.2f, 1, color);
        line(.42f, color, core, 0, length);
        line(.35f, hot, core, 0, head - tail, head, core * 1.8f);
        float start = head - tail;
        float width = head - start;
        long key = motionGradientKey(width);
        LinearGradient gradient = cometGradients.get(key);
        if (gradient == null) {
            gradient = new LinearGradient(0, 0, width, 0,
                    new int[]{alpha(hot, 0), alpha(hot, .5f), alpha(hotter, .95f)},
                    null, Shader.TileMode.CLAMP);
            cometGradients.put(key, gradient);
        }
        movingLine(gradient, start, start, head);
        wash(head - tail * .35f, tail * .55f, .28f, color);
        spot(head, depth * .7f, .75f, hotter, .7f);
        spot(head, core * 1.6f, .95f, Color.WHITE, 1f);
    }

    private void pulse() {
        float phase = time / 1.9f % 1f;
        float beat = (float) Math.exp(-phase * 5f);
        bloom(.22f + .26f * beat, 1, color);
        line(.45f + .5f * beat, hot, core, 0, length);
        for (int i = 0; i < 2; i++) {
            float p = (phase + i * .5f) % 1f;
            float offset = p * length * .56f;
            float opacity = (float) Math.pow(1f - p, 1.7f) * .7f;
            wash(length / 2f + offset, depth * (1.4f + p * 1.2f), opacity, hot);
            wash(length / 2f - offset, depth * (1.4f + p * 1.2f), opacity, hot);
        }
        wash(length / 2f, depth * 2.4f, beat * .65f, hotter);
    }

    private void ember() {
        bloom(.22f + osc(1.3f, .4f) * .07f, 1, color);
        line(.42f, color, core, 0, length);
        int count = Math.max(4, Math.min(12, (int) (length / (depth * 1.6f))));
        int emberTint = blend(hue(22), .2f);
        for (int i = 0; i < count; i++) {
            float at = ((i + .5f) / count + .35f / count * sin(i * 1.7f + time * .7f)) * length;
            float flicker = osc(5.3f + i * .21f, i * .9f) * osc(3.1f + i * .37f, i * 2.1f);
            float strength = .12f + .88f * flicker * flicker;
            wash(at, depth * (1.1f + .6f * flicker), strength * .62f,
                    i % 2 == 0 ? hot : emberTint);
            spot(at, core * 1.4f, strength * .9f, hotter, .9f);
        }
    }

    private void neon() {
        float dip = Math.max(0, Math.min(1,
                (sin(time * 19.3f) * sin(time * 7.1f) * sin(time * 2.3f) - .62f) / .38f));
        float hum = (.97f + .03f * sin(time * 48f)) * (1f - dip * .42f);
        bloom(hum * .3f, 1, color);
        bloom(hum * .48f, .36f, color);
        line(hum * .95f, hot, core, 0, 0, length, core * 1.5f);
        line(hum, hotter, core * .5f, core * .25f, 0, length, core * .12f);
    }

    private void wave() {
        float band = Math.max(length * .12f, Math.min(length * .5f, depth * 2.2f));
        float start = -(time * depth * 6.5f * .35f % (band * 2));
        bloom(.22f, 1, color);
        float width = (start + band) - start;
        long key = motionGradientKey(width);
        LinearGradient gradient = waveGradients.get(key);
        if (gradient == null) {
            gradient = new LinearGradient(0, 0, width, 0,
                    alpha(hotter, .95f), alpha(color, .12f), Shader.TileMode.MIRROR);
            waveGradients.put(key, gradient);
        }
        movingLine(gradient, start, 0, length);
        for (float at = start; at < length + band; at += band * 2) {
            if (at > -band) wash(at, band * 1.2f, .34f, hot);
        }
    }

    private void movingLine(LinearGradient gradient, float origin, float from, float to) {
        paint.setAlpha(255);
        paint.setShader(gradient);
        int saved = canvas.save();
        canvas.translate(origin, 0);
        canvas.drawRoundRect(from - origin, 0, to - origin, core,
                core / 2f, core / 2f, paint);
        canvas.restoreToCount(saved);
    }

    private long motionGradientKey(float width) {
        return ((long) color << 32) | (Float.floatToIntBits(width) & 0xffffffffL);
    }

    // Use the exact quantized alpha of each stop, not a rounded overall paint alpha.
    private static long gradientKey(int tint, int a0, int a1, int a2, int a3) {
        return ((tint & 0xffffffL) << 32)
                | ((long) (a0 >>> 24) << 24)
                | ((long) (a1 >>> 24) << 16)
                | ((long) (a2 >>> 24) << 8)
                | (a3 >>> 24);
    }

    private float osc(float speed, float phase) { return .5f + .5f * sin(time * speed + phase); }
    private static float sin(float v) { return (float) Math.sin(v); }
    private int hue(float shift) {
        Color.colorToHSV(color, hsv);
        hsv[0] = (hsv[0] + shift + 360f) % 360f;
        return Color.HSVToColor(hsv);
    }
    private static int alpha(int c, float a) {
        return (c & 0xffffff) | (Math.round(Math.max(0, Math.min(1, a)) * 255) << 24);
    }
    private static int blend(int c, float white) {
        return Color.rgb(Math.round(Color.red(c) * (1f - white) + 255f * white),
                Math.round(Color.green(c) * (1f - white) + 255f * white),
                Math.round(Color.blue(c) * (1f - white) + 255f * white));
    }
}
