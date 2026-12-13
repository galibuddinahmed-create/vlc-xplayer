package com.vlcxplayer.app.data.local


enum class SubtitleTextColor(val label: String, val rgb: Int) {
    WHITE("White", 0xFFFFFF), WARM_WHITE("Warm white", 0xFFF3D6), YELLOW("Yellow", 0xFFFF00),
    CYAN("Cyan", 0xC8F8FF)
}

/** LibVLC's text renderer may not override styling authored into a subtitle track. */
data class SubtitleAppearance(
    val textScalePct: Int = 100,
    val backgroundOpacityPct: Int = 0,
    val bottomMarginPx: Int = 0,
    val textColor: SubtitleTextColor = SubtitleTextColor.WHITE
) {
    fun normalized() = SubtitleAppearance(
        textScalePct.coerceIn(75, 160),
        backgroundOpacityPct.coerceIn(0, 100),
        bottomMarginPx.coerceIn(0, 160),
        textColor
    )

    fun vlcOptions(): List<String> = normalized().run {
        listOf(
            "--sub-text-scale=$textScalePct",
            "--freetype-color=${textColor.rgb}",
            "--freetype-background-color=0",
            "--freetype-background-opacity=${(backgroundOpacityPct * 255 + 50) / 100}",
            "--sub-margin=$bottomMarginPx"
        )
    }
}
