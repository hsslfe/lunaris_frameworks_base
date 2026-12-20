/*
 * Copyright (C) 2026 MistOS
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

package com.android.systemui.statusbar.notification.stack;

import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.RenderEffect;
import android.view.View;
import android.view.ViewParent;

import java.lang.ref.WeakReference;
import java.util.ArrayList;

public final class MistDropStatusBar {

    private static WeakReference<View> sView;
    private static float sAlpha = 1f;
    // Main-thread callbacks for surfaces that are drawn outside the status bar window.
    private static final ArrayList<Runnable> sAlphaListeners = new ArrayList<>();

    private MistDropStatusBar() {
    }

    public static void attach(View view) {
        sView = new WeakReference<>(view);
        sAlpha = 1f;
        dispatchAlphaChanged();
    }

    public static void detach(View view) {
        if (sView != null && sView.get() == view) {
            view.setRenderEffect(null);
            sView = null;
            sAlpha = 1f;
            dispatchAlphaChanged();
        }
    }

    /** Returns the applied Liquid Drop alpha only for descendants of the tracked status bar. */
    public static float getAlpha(View source) {
        View root = sView != null ? sView.get() : null;
        if (root == null || sAlpha == 1f) return 1f;
        if (source == root) return sAlpha;
        for (ViewParent parent = source.getParent(); parent != null; parent = parent.getParent()) {
            if (parent == root) return sAlpha;
        }
        return 1f;
    }

    public static void addAlphaListener(Runnable listener) {
        if (!sAlphaListeners.contains(listener)) sAlphaListeners.add(listener);
    }

    public static void removeAlphaListener(Runnable listener) {
        sAlphaListeners.remove(listener);
    }

    private static void dispatchAlphaChanged() {
        // All listeners and animation updates run on the UI thread.
        for (int i = 0; i < sAlphaListeners.size(); i++) {
            sAlphaListeners.get(i).run();
        }
    }

    static void setAlpha(float alpha) {
        View view = sView != null ? sView.get() : null;
        if (view == null) return;
        float a = Math.max(0f, Math.min(1f, alpha));
        if (a >= 0.996f) a = 1f;
        // Never skip the fully hidden or fully restored endpoint.
        if (a == sAlpha || (a != 0f && a != 1f && Math.abs(a - sAlpha) < 0.004f)) return;
        sAlpha = a;
        if (a == 1f) {
            view.setRenderEffect(null);
        } else {
            ColorMatrix matrix = new ColorMatrix();
            matrix.setScale(1f, 1f, 1f, a);
            view.setRenderEffect(RenderEffect.createColorFilterEffect(
                    new ColorMatrixColorFilter(matrix)));
        }
        dispatchAlphaChanged();
    }
}
