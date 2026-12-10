package com.vlcxplayer.app.data.subtitle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SubtitleEngineTest {

    @Test
    fun parsesMovieFilenameWithYearAndReleaseGroup() {
        val parsed = MediaFilenameParser.parse("Dune.Part.Two.2024.2160p.WEB-DL.DDP5.1.Atmos.H.265-FLUX.mkv")
        assertEquals("Dune Part Two", parsed.cleanTitle)
        assertEquals(2024, parsed.year)
        assertFalse(parsed.isSeries)
        assertEquals("FLUX", parsed.releaseGroup)
        assertEquals("web-dl", parsed.sourceTag)
        assertEquals("2160p", parsed.resolutionTag)
    }

    @Test
    fun parsesSeriesSeasonAndEpisode() {
        val parsed = MediaFilenameParser.parse("Breaking.Bad.S03E07.One.Minute.1080p.BluRay.x264-SPARKS.mkv")
        assertEquals("Breaking Bad", parsed.cleanTitle)
        assertTrue(parsed.isSeries)
        assertEquals(3, parsed.season)
        assertEquals(7, parsed.episode)
        assertEquals("SPARKS", parsed.releaseGroup)
        assertEquals("bluray", parsed.sourceTag)
    }

    @Test
    fun parsesAndCalibratesSrtTimestamps() {
        val sample = """
            1
            00:00:10,000 --> 00:00:12,500
            <i>Hello world!</i>

            2
            00:01:00,000 --> 00:01:03,000
            {\an8}Second line here.
        """.trimIndent()

        val cues = SrtParser.parseText(sample)
        assertEquals(2, cues.size)
        assertEquals(10_000L, cues[0].startMs)
        assertEquals("Hello world!", cues[0].text)
        assertEquals("Second line here.", cues[1].text)

        val temp = File.createTempFile("cal_test", ".srt")
        try {
            SrtParser.writeCalibratedSrt(cues, offsetMs = -2_000L, fpsScale = 1.0, outputFile = temp)
            val shifted = SrtParser.parse(temp)
            assertEquals(8_000L, shifted[0].startMs)
            assertEquals(58_000L, shifted[1].startMs)
        } finally {
            temp.delete()
        }
    }

    @Test
    fun autoMatchesExactAndFuzzyLocalSubtitlesAndRejectsWrongEpisode() {
        // 1. Exact stem + language tag
        val (exactScore, _) = LocalSubtitleMatcher.scoreLocalSubtitle(
            videoFilename = "Inception.2010.1080p.BluRay.mkv",
            videoFolderPath = "Movies/Inception/",
            subFilename = "Inception.2010.1080p.BluRay.en.srt",
            subFolderPath = "Movies/Inception/",
            preferredLanguageIso3 = "eng"
        )
        assertTrue("Exact match should auto-attach", exactScore >= LocalSubtitleMatcher.AUTO_ATTACH_THRESHOLD)

        // 2. Fuzzy TV match (S03E07 vs 3x07 in Downloads)
        val (tvScore, _) = LocalSubtitleMatcher.scoreLocalSubtitle(
            videoFilename = "Breaking.Bad.S03E07.1080p.WEB-DL.mkv",
            videoFolderPath = "Download/",
            subFilename = "Breaking Bad - 3x07 - One Minute.eng.srt",
            subFolderPath = "Download/Subtitles/",
            preferredLanguageIso3 = "eng"
        )
        assertTrue("Matching S03E07 <-> 3x07 should auto-attach", tvScore >= LocalSubtitleMatcher.AUTO_ATTACH_THRESHOLD)

        // 3. Wrong episode must be rejected
        val (wrongEpScore, _) = LocalSubtitleMatcher.scoreLocalSubtitle(
            videoFilename = "Breaking.Bad.S03E07.1080p.WEB-DL.mkv",
            videoFolderPath = "Download/",
            subFilename = "Breaking.Bad.S03E08.1080p.WEB-DL.srt",
            subFolderPath = "Download/",
            preferredLanguageIso3 = "eng"
        )
        assertEquals(0, wrongEpScore)

        // 4. Unrelated movie in same folder must be rejected
        val (unrelatedScore, _) = LocalSubtitleMatcher.scoreLocalSubtitle(
            videoFilename = "Inception.2010.1080p.mkv",
            videoFolderPath = "Download/",
            subFilename = "Interstellar.2014.1080p.srt",
            subFolderPath = "Download/",
            preferredLanguageIso3 = "eng"
        )
        assertEquals(0, unrelatedScore)
    }
}
