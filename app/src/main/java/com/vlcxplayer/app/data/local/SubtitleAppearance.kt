package com.vlcxplayer.app.data.local


/** LibVLC's text renderer may not override styling authored into a subtitle track. */
data class SubtitleAppearance(
    val textScalePct: Int = 100,
    val backgroundOpacityPct: Int = 0,
    val bottomMarginPx: Int = 0
) {
    fun normalized() = SubtitleAppearance(
        textScalePct.coerceIn(75, 160),
        backgroundOpacityPct.coerceIn(0, 100),
        bottomMarginPx.coerceIn(0, 160)
    )

    fun vlcOptions(): List<String> = normalized().run {
        listOf(
            "--sub-text-scale=$textScalePct",
            "--freetype-background-color=0",
            "--freetype-background-opacity=${(backgroundOpacityPct * 255 + 50) / 100}",
            "--sub-margin=$bottomMarginPx"
        )
    }
}
