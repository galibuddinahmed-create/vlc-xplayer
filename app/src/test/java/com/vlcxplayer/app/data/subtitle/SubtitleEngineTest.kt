package com.vlcxplayer.app.data.subtitle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SubtitleEngineTest {

    private fun choose(files: List<Pair<String, String>>): String? {
        val ranked = files.map { (name, dir) ->
            name to LocalSubtitleMatcher.scoreLocalSubtitle("Dune.2021.mkv", "Movies/Dune", name, dir).first
        }.sortedByDescending { it.second }
        return LocalSubtitleMatcher.singleAutoMatch(ranked) { it.second }?.first
    }

    @Test fun sevenSidecarsSelectOnePreferredFullSubtitle() {
        val files = listOf("Dune.2021.ar", "Dune.2021.en.forced", "Dune.2021.en", "Dune.2021",
            "Dune.2021.hi", "Dune.1984", "Dune.2021.es").map { "$it.srt" to "Movies/Dune" }
        for (i in files.indices) assertEquals("Dune.2021.en.srt", choose(files.drop(i) + files.take(i)))
    }

    @Test fun equalRankedCopiesRequireManualChoice() {
        assertEquals(null, choose((1..7).map { "Dune.2021.en.srt" to "Download/$it" }))
    }

    @Test fun sharedFoldersDoNotAutoSelectGenericSubtitles() {
        for (folder in listOf("Movies/Dune", "Movies/Dune/Season1/Subs", "Movies/Dune/Season2")) {
            assertEquals(null, choose(listOf("English.srt" to folder)))
        }
    }

    @Test fun wrongLanguageOrNoSidecarsLeavesPlayerAlone() {
        assertEquals(null, choose(emptyList()))
        for (tag in listOf("nl", "id", "hi", "pl", "ar", "es", "ko")) {
            assertEquals(null, choose(listOf("Dune.2021.$tag.srt" to "Movies/Dune")))
        }
    }

    @Test fun matchingYearSourceAndGroupAreInsufficient() {
        assertEquals(0, LocalSubtitleMatcher.scoreLocalSubtitle("Dune.2021.BluRay-GRP.mkv",
            "Movies", "Other.2021.BluRay-GRP.en.srt", "Movies").first)
    }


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

    @Test fun rejectsConflictingTitlesYearsAndMediaKinds() {
        for ((video, sub) in listOf(
            "Friends.S01E01" to "Lost.S01E01",
            "Dune.1984" to "Dune.2021",
            "Fargo.1996" to "Fargo.S01E02",
            "Lost_S01E01" to "Lost_S01E02",
            "Friends.S01E01" to "Friends.S01E02"
        )) assertEquals(sub, 0, LocalSubtitleMatcher.scoreLocalSubtitle(
            "$video.mkv", "Download", "$sub.en.srt", "Download").first)
    }

    @Test fun matchesStackedTagsAndUnderscoreEpisodes() {
        assertEquals(12, MediaFilenameParser.parse("A_Show_S02E12_HD.mkv").episode)
        val forced = LocalSubtitleMatcher.scoreLocalSubtitle("Up.mkv", "", "Up.en.forced.sdh.srt", "").first
        assertTrue("Forced/SDH tracks remain available manually", forced in 1 until 80)
    }

    @Test fun webVttCrossesHourAndHandlesWhitespaceSeparators() {
        val cues = SrtParser.parseText("WEBVTT\n\n59:59.200 --> 01:00:01.500 align:start\nA\n \t\n01:00:02.000 --> 01:00:03.000\nB")
        assertEquals(listOf("A", "B"), cues.map { it.text })
        assertEquals(3599200L, cues.first().startMs)
        assertEquals(3601500L, cues.first().endMs)
    }

    @Test fun invalidTimesAreRejected() {
        for (bad in listOf("00:60:01", "00:00:60", "00:01:90")) {
            assertTrue(SrtParser.parseText("$bad.000 --> 02:00:00.000\nbad").isEmpty())
        }
    }

    @Test fun negativeShiftDropsExpiredCuesAndPreservesShortOnes() {
        val out = File.createTempFile("shift", ".srt")
        try {
            SrtParser.writeCalibratedSrt(listOf(
                SubtitleCue(1, 0, 100, "expired"),
                SubtitleCue(2, 400, 550, "partial"),
                SubtitleCue(3, 600, 700, "short")
            ), -500, outputFile = out)
            assertEquals(listOf(SubtitleCue(1, 0, 50, "partial"), SubtitleCue(2, 100, 200, "short")), SrtParser.parse(out))
        } finally { out.delete() }
    }

    @Test fun timestampsUseAsciiInEveryLocale() {
        val previous = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.forLanguageTag("ar-EG"))
            assertEquals("01:02:03,045", SrtParser.formatSrtTime(3723045))
        } finally { java.util.Locale.setDefault(previous) }
    }

    @Test fun capsSubtitleReadsBeforeDecoding() {
        val data = ByteArray(8193)
        org.junit.Assert.assertArrayEquals(data, SrtParser.readSubtitle(data.inputStream(), data.size))
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            SrtParser.readSubtitle(data.inputStream(), data.size - 1)
        }
    }

    @Test fun unicodeAndBomDecodingPreserveDialogue() {
        val text = "00:01.123 --> 00:03.000\nHello \u0633\u0644\u0627\u0645"
        for (charset in listOf(Charsets.UTF_8, Charsets.UTF_16LE, Charsets.UTF_16BE)) {
            val bytes = ("\uFEFF" + text).toByteArray(charset)
            assertEquals(text, SrtParser.decodeBytesToUtf8(bytes))
        }
    }

    @Test fun timingRoundTripsAcrossLongVideos() {
        val random = kotlin.random.Random(721)
        repeat(500) {
            val start = random.nextLong(0, 360000000L)
            val line = SrtParser.formatSrtTime(start) + " --> " + SrtParser.formatSrtTime(start + 1)
            val cue = SrtParser.parseText(line + "\nx").single()
            assertEquals(start, cue.startMs)
            assertEquals(start + 1, cue.endMs)
        }
    }

    @Test fun rejectsNoiseSilenceAndAmbiguousPeaks() {
        val rng = kotlin.random.Random(73)
        val sub = FloatArray(1800) { if (it % 30 < 14) 1f else 0f }
        assertEquals(0 to 0, SubtitleAutoCalibrator.findBestLag(FloatArray(1800), sub))
        assertEquals(0 to 0, SubtitleAutoCalibrator.findBestLag(sub, sub))
        repeat(30) {
            assertEquals(0 to 0, SubtitleAutoCalibrator.findBestLag(FloatArray(1800) { rng.nextFloat() }, sub))
        }
    }

    @Test fun detectsSignedLagAndFractionalRateDrift() {
        val rng = kotlin.random.Random(318)
        val sub = FloatArray(1800) { rng.nextInt(2).toFloat() }
        for (lag in listOf(-123, 0, 92)) {
            val audio = FloatArray(1800) { sub.getOrElse(it - lag) { 0f } }
            val match = SubtitleAutoCalibrator.findBestLag(audio, sub)
            assertEquals(lag, match.first)
            assertTrue(match.second >= 99)
        }
        assertFalse(SubtitleAutoCalibrator.needsScaling(23.976, 24.0))
        assertFalse(SubtitleAutoCalibrator.needsScaling(29.97, 30.0))
        assertFalse(SubtitleAutoCalibrator.needsScaling(23.976, 23.97602))
    }

    @Test fun sequelsAndLanguageTagsAreDistinct() {
        assertEquals(0, LocalSubtitleMatcher.scoreLocalSubtitle("Iron Man 2.mkv", "Movies", "Iron Man 3.en.srt", "Movies").first)
        assertFalse(LocalSubtitleMatcher.matchesLanguageTag("The English Patient.srt", "eng"))
        assertTrue(LocalSubtitleMatcher.matchesLanguageTag("Movie.en.forced.sdh.srt", "eng"))
        assertTrue(LocalSubtitleMatcher.scoreLocalSubtitle("Up.mkv", "/storage/emulated/0/Movies/Up", "English.srt", "Movies/Up/Subs").first >= 80)
    }

    @Test fun filenameEdgeCases() {
        assertEquals(1000, MediaFilenameParser.parse("Show.S01E1000.mkv").episode)
        assertEquals(1, MediaFilenameParser.parse("Show.S01E01E02.mkv").episode)
        assertFalse(MediaFilenameParser.parse("Movie.16x9.2024.mkv").isSeries)
        assertEquals("Web of Lies", MediaFilenameParser.parse("Web.of.Lies.2024.mkv").cleanTitle)
    }

    @Test fun languageHintsAndUnmarkedUtf16() {
        for ((name, iso, text) in listOf(
            Triple("windows-1256", "ara", "\u0645\u0631\u062d\u0628\u0627"),
            Triple("windows-1251", "rus", "\u041f\u0440\u0438\u0432\u0435\u0442"),
            Triple("Shift_JIS", "jpn", "\u3053\u3093\u306b\u3061\u306f")
        )) assertEquals(text, SrtParser.decodeBytesToUtf8(text.toByteArray(charset(name)), iso))
        val sample = "00:01.000 --> 00:02.000\n5 < 10 and 10 > 5"
        for (encoding in listOf(Charsets.UTF_16BE, Charsets.UTF_16LE)) {
            val raw = SrtParser.decodeBytesToUtf8(sample.toByteArray(encoding))
            assertEquals(sample, raw)
            assertEquals("5 < 10 and 10 > 5", SrtParser.parseText(raw).single().text)
        }
    }

    @Test fun seasonPacksRespectEpisodeLanguageAndCountLimit() {
        fun pack(names: List<String>): ByteArray {
            val out = java.io.ByteArrayOutputStream()
            java.util.zip.ZipOutputStream(out).use { zip ->
                for (name in names) {
                    zip.putNextEntry(java.util.zip.ZipEntry(name))
                    zip.write(name.toByteArray())
                    zip.closeEntry()
                }
            }
            return out.toByteArray()
        }
        val target = "Show.S02E03.en.srt"
        val data = pack(listOf("Show.S02E01.en.srt", "Show.S02E03.fr.srt", target))
        assertEquals(target, SubtitlePack.extract(data, "Show.S02E03.mkv", "eng").decodeToString())
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            SubtitlePack.extract(pack(List(1025) { "$it.srt" }), "Movie.mkv", "eng")
        }
    }
}
