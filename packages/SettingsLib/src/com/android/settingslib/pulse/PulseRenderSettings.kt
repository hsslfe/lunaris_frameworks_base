package com.android.settingslib.pulse

/** Rendering inputs shared by SystemUI and the audio-free Settings preview. */
interface PulseRenderSettings {
    fun isPulseEnabled(): Boolean
    fun getStyleMode(): String
    fun getColorMode(): String
    fun getCustomColor(): Int
    fun getBarCount(): Int
    fun isRoundedBarsEnabled(): Boolean
    fun displayDensity(): Float
    fun getBarGapPx(): Float = 2f * displayDensity()
    fun getDivisions(): Int = 16
    fun getFilledBlockSizePx(): Float = 4f * displayDensity()
    fun getEmptyBlockSizePx(): Float = displayDensity()
}
