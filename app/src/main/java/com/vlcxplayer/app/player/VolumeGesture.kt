package com.vlcxplayer.app.player

import kotlin.math.roundToInt

internal class VolumeGesture {
    private var percent = 100f

    data class Target(val systemStep: Int, val vlcPercent: Int, val displayPercent: Int)

    fun begin(systemStep: Int, max: Int) {
        if (percent <= 100f || systemStep < max) {
            percent = (100f * systemStep / max.coerceAtLeast(1)).coerceIn(0f, 100f)
        }
    }

    fun reset(systemStep: Int, max: Int) {
        percent = 100f
        begin(systemStep, max)
    }

    fun adjust(delta: Float, max: Int): Target {
        percent = (percent + delta * 160f).coerceIn(0f, 200f)
        return Target(
            systemStep = (percent.coerceAtMost(100f) * max / 100f).roundToInt(),
            vlcPercent = percent.roundToInt().coerceAtLeast(100),
            displayPercent = percent.roundToInt()
        )
    }
}
