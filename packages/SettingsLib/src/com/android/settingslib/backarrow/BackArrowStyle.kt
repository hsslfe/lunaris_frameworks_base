/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.settingslib.backarrow

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color

object BackArrowSettings {
    const val KEY = "lunaris_back_arrow"
    const val BACKGROUND_OPACITY = "lunaris_back_arrow_background_opacity"
    const val ORIGINAL_OPACITY = 80
    const val MIN_WAVE = 50
    const val MAX_WAVE = 180
    const val DEFAULT_SIZE = 100
    const val MIN_SIZE = 80
    const val MAX_SIZE = 130

    fun size(size: Int): Int = size.coerceIn(MIN_SIZE, MAX_SIZE)

    // Midpoint of the glass gradient, including its optional accent wash.
    fun glassOpacity(tinted: Boolean): Int = if (tinted) 47 else 20

    fun defaultOpacity(options: ArrowOptions): Int {
        val mono = options.style.tint(options.tint) == BackArrowTint.MONO
        return when {
            options.style == BackArrowStyle.GLASS -> glassOpacity(!mono)
            options.style == BackArrowStyle.RING -> 100
            mono -> 94
            else -> 100
        }
    }
}

enum class BackArrowTint(val id: String) {
    AUTO("auto"),
    THEME("theme"),
    MONO("mono"),
    RR("rr");

    companion object {
        fun of(id: String?): BackArrowTint = entries.firstOrNull { it.id == id } ?: AUTO
    }
}

enum class BackArrowStyle(
    val id: String,
    val tint: BackArrowTint,
) {
    STOCK("stock", BackArrowTint.THEME),
    CLASSIC("classic", BackArrowTint.MONO),
    RING("ring", BackArrowTint.THEME),
    WAVE("wave", BackArrowTint.THEME),
    GLASS("glass", BackArrowTint.MONO),
    NEON("neon", BackArrowTint.THEME),
    ARROW("arrow", BackArrowTint.THEME),
    WEDGE("wedge", BackArrowTint.THEME),
    DOTS("dots", BackArrowTint.MONO),
    NONE("none", BackArrowTint.MONO);

    fun tint(picked: BackArrowTint): BackArrowTint =
        if (picked == BackArrowTint.AUTO) tint else picked

    val hasBackground: Boolean
        get() = this == STOCK || this == RING || this == WAVE || this == GLASS || this == ARROW

    companion object {
        fun of(id: String?): BackArrowStyle = entries.firstOrNull { it.id == id } ?: STOCK
    }
}

class BackArrowFrame {
    var translation = 0f
    var scale = 1f
    var arrowLength = 0f
    var arrowHeight = 0f
    var arrowAlpha = 0f
    var width = 0f
    var height = 0f
    var edgeRadius = 0f
    var farRadius = 0f
    var alpha = 0f
    var arm = 0f
    var pull = 0f
    var out = 0f
    var room = 105f
    var twin = false
}

class BackArrowPalette {
    var bubble = 0
        private set

    var on = 0
        private set

    var line = 0
        private set

    var accent = 0
        private set

    var onAccent = 0
        private set

    var mono = 0
        private set

    var dark = true
        private set

    var tinted = true
        private set

    fun set(context: Context, style: BackArrowStyle, picked: BackArrowTint, backdropDark: Boolean) {
        val tint = style.tint(picked)
        val inverse = if (backdropDark) INK else Color.WHITE
        dark = backdropDark
        mono = if (backdropDark) Color.WHITE else INK
        tinted = tint != BackArrowTint.MONO
        when (tint) {
            BackArrowTint.MONO -> {
                bubble = if (backdropDark) 0xF0FFFFFF.toInt() else 0xEB17121A.toInt()
                on = inverse
                line = mono
                accent = mono
                onAccent = inverse
            }
            BackArrowTint.RR -> {
                bubble = 0xFF840009.toInt()
                on = Color.WHITE
                line = RED
                accent = RED
                onAccent = Color.WHITE
            }
            else -> {
                val night =
                    context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
                        Configuration.UI_MODE_NIGHT_YES
                bubble =
                    context.getColor(
                        if (night) {
                            com.android.internal.R.color.materialColorSecondaryContainer
                        } else {
                            com.android.internal.R.color.materialColorSecondaryFixedDim
                        }
                    )
                on =
                    context.getColor(
                        if (night) {
                            com.android.internal.R.color.materialColorOnSecondaryContainer
                        } else {
                            com.android.internal.R.color.materialColorOnSecondaryFixed
                        }
                    )
                accent = context.getColor(com.android.internal.R.color.materialColorPrimary)
                onAccent = context.getColor(com.android.internal.R.color.materialColorOnPrimary)
                line = accent
            }
        }
    }

    companion object {
        const val INK = 0xFF17121A.toInt()
        const val RED = 0xFFFF003F.toInt()
    }
}

enum class Rim { OFF, SOLID, DASHED, DOTTED }

// Publish a single snapshot so the panel cannot see half-applied style changes.
data class ArrowOptions(
    val style: BackArrowStyle = BackArrowStyle.STOCK,
    val tint: BackArrowTint = BackArrowTint.AUTO,
    val size: Int = 100,
    val rim: Rim = Rim.OFF,
    val color: Int? = null,
    val speed: Int = 100,
    val width: Int = 2, // half-dp units
    val indicatorColor: Int? = null,
    val waveHeight: Int = 100,
    val waveWidth: Int = 100,
    val monetIndicator: Boolean = false,
) {
    fun encode(): String {
        // Preserve the original seven fields byte-for-byte for Automatic.
        val base = listOf(style.id, tint.id, size, rim.name, color ?: "accent", width, speed)
            .joinToString(":")
        val indicator = if (monetIndicator) "monet" else indicatorColor?.toString()
        if (waveHeight != 100 || waveWidth != 100) {
            return "$base:${indicator ?: "auto"}:$waveHeight:$waveWidth"
        }
        return if (indicator == null) base else "$base:$indicator"
    }

    companion object {
        fun parse(raw: String?): ArrowOptions {
            val fields = raw?.split(':', limit = 11) ?: return ArrowOptions()
            if (fields.size !in 7..8 && fields.size != 10) return ArrowOptions()
            fun wavePercent(index: Int) = fields.getOrNull(index)?.toIntOrNull()
                ?.coerceIn(BackArrowSettings.MIN_WAVE, BackArrowSettings.MAX_WAVE) ?: 100
            return ArrowOptions(
                BackArrowStyle.of(fields[0]),
                BackArrowTint.of(fields[1]),
                BackArrowSettings.size(fields[2].toIntOrNull() ?: 100),
                Rim.entries.firstOrNull { it.name == fields[3] } ?: Rim.OFF,
                fields[4].toIntOrNull()?.or(Color.BLACK),
                fields[6].toIntOrNull()?.takeIf { it == 80 || it == 120 } ?: 100,
                (fields[5].toIntOrNull() ?: 2).coerceIn(1, 8),
                indicatorColor = fields.getOrNull(7)?.toIntOrNull()?.or(Color.BLACK),
                waveHeight = wavePercent(8),
                waveWidth = wavePercent(9),
                monetIndicator = fields.getOrNull(7) == "monet",
            )
        }
    }
}
