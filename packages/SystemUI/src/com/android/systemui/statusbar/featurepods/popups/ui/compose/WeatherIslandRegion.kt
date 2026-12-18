// SPDX-License-Identifier: Apache-2.0
package com.android.systemui.statusbar.featurepods.popups.ui.compose

import android.graphics.RectF
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalView

/** Main-thread screen coordinates shared by the status bar and its separate popup windows. */
internal class WeatherIslandRegion(private val host: View) {
    private var first: Rect? = null
    private var second: Rect? = null
    private var reduced = false
    private var speed = 1f

    fun update(primary: Rect?, companion: Rect?, reducedMotion: Boolean, animationSpeed: Float) {
        if (primary == first && companion == second && reduced == reducedMotion &&
            animationSpeed == speed) return
        first = primary
        second = companion
        reduced = reducedMotion
        speed = animationSpeed
        if (primary == null && companion == null) regions.remove(this) else regions.add(this)
        listeners.forEach { it(reducedMotion, animationSpeed) }
    }

    fun clear() = update(null, null, reduced, speed)

    companion object {
        private val regions = mutableSetOf<WeatherIslandRegion>()
        private val listeners = mutableSetOf<(Boolean, Float) -> Unit>()

        fun observe(callback: (Boolean, Float) -> Unit) {
            listeners.add(callback)
            regions.firstOrNull()?.let { callback(it.reduced, it.speed) }
        }

        fun remove(callback: (Boolean, Float) -> Unit) {
            listeners.remove(callback)
        }

        fun active(display: Int) = regions.any { it.host.display?.displayId == display }

        fun covers(display: Int, bounds: RectF, margin: Float): Boolean {
            if (bounds.isEmpty) return false
            fun hits(rect: Rect?) = rect != null && !rect.isEmpty &&
                bounds.right >= rect.left - margin && bounds.left <= rect.right + margin &&
                bounds.bottom >= rect.top - margin && bounds.top <= rect.bottom + margin
            return regions.any {
                it.host.display?.displayId == display && it.host.isShown &&
                    (hits(it.first) || hits(it.second))
            }
        }
    }
}

@Composable
internal fun rememberWeatherRegion(): WeatherIslandRegion {
    val view = LocalView.current
    val region = remember(view) { WeatherIslandRegion(view) }
    DisposableEffect(region) { onDispose { region.clear() } }
    return region
}
