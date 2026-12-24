// SPDX-License-Identifier: Apache-2.0
package com.android.settingslib.backarrow

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BackArrowWaveTest {
    private val wave = ArrowOptions(style = BackArrowStyle.WAVE, indicatorColor = Color.RED)

    @Test
    fun preservesLegacyFormatsAndStyleSwitches() {
        val base = "wave:auto:100:OFF:accent:2:100"
        for (raw in listOf(base, "$base:${Color.RED}")) {
            val original = ArrowOptions.parse(raw)
            assertEquals(raw, original.encode())
            assertEquals(100, original.waveHeight)
            assertEquals(100, original.waveWidth)
            val edited = original.copy(waveHeight = 120, waveWidth = 50)
            val other = edited.copy(style = BackArrowStyle.RING)
            assertEquals(edited, ArrowOptions.parse(other.encode()).copy(style = BackArrowStyle.WAVE))
        }
        val bounded = ArrowOptions.parse("$base:auto:999:-1")
        assertEquals(180, bounded.waveHeight)
        assertEquals(50, bounded.waveWidth)
    }

    @Test
    fun monetUsesTheThemeAccentAndPreservesWaveDimensions() {
        val monet = wave.copy(indicatorColor = null, monetIndicator = true)
        for (value in listOf(monet, monet.copy(waveHeight = 125, waveWidth = 75))) {
            assertEquals(value, ArrowOptions.parse(value.encode()))
            val custom = value.copy(monetIndicator = false, indicatorColor = Color.WHITE)
            assertTrue(render(custom).sameAs(render(value)))
        }
    }

    @Test
    fun independentAxesAndArrowSize() {
        val narrow = render(wave.copy(waveWidth = 50))
        val wide = render(wave.copy(waveWidth = 180))
        val tall = render(wave.copy(waveHeight = 180, waveWidth = 50))
        val large = render(wave.copy(size = 130, waveWidth = 50))
        // At the center row only width affects reach. Near the edge only the tall
        // wave should reach 90 dp above and below the gesture.
        assertEquals(0, narrow.getPixel(50, 160))
        assertTrue(wide.getPixel(50, 160) != 0)
        assertEquals(0, tall.getPixel(50, 160))
        for (y in listOf(70, 250)) {
            assertEquals(0, wide.getPixel(1, y))
            assertTrue(tall.getPixel(1, y) != 0)
        }
        var regularPixels = 0
        var largePixels = 0
        for (y in 0 until narrow.height) {
            for (x in 0 until narrow.width) {
                val a = narrow.getPixel(x, y)
                val b = large.getPixel(x, y)
                assertEquals(Color.alpha(a), Color.alpha(b))
                if (Color.red(a) > 128) regularPixels++
                if (Color.red(b) > 128) largePixels++
            }
        }
        assertTrue(regularPixels > 0)
        assertTrue(largePixels > regularPixels)
    }

    private fun render(options: ArrowOptions): Bitmap {
        val bitmap = Bitmap.createBitmap(128, 320, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.translate(0f, 160f)
        val frame = BackArrowFrame().apply {
            width = 80f
            pull = 200f
            alpha = 1f
            arrowAlpha = 1f
        }
        val renderer = BackArrowRenderer()
        renderer.configure(options, Color.WHITE, true)
        renderer.setBackgroundOpacity(100)
        renderer.draw(canvas, options.style, frame, BackArrowPalette(), true)
        return bitmap
    }
}
