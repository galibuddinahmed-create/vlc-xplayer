package com.vlcxplayer.app.data.subtitle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class SubtitleFilenameRegressionTest {
    private fun score(
        video: String,
        subtitle: String,
        language: String = "eng",
        videoDir: String = "Movies/Some movie",
        subDir: String = videoDir
    ): Int = LocalSubtitleMatcher.scoreLocalSubtitle("$video.mkv", videoDir, "$subtitle.srt", subDir, language).first

    private fun manual(score: Int): Boolean = score in 1 until LocalSubtitleMatcher.AUTO_ATTACH_THRESHOLD
    private fun auto(score: Int): Boolean = score >= LocalSubtitleMatcher.AUTO_ATTACH_THRESHOLD

    @Test fun underscoreLocaleAndAmbiguousHiAreNotSilentlyWrongLanguage() {
        assertTrue(manual(score("Dune.2021", "Dune.2021.pt_BR")))
        assertTrue(auto(score("Dune.2021", "Dune.2021.pt_BR", language = "por")))
        assertTrue(manual(score("Dune.2021", "Dune.2021.en.hi", language = "hin")))
        assertTrue(manual(score("Dune.2021", "Dune.2021.en_US.hi", language = "eng")))
        assertTrue(auto(score("Dune.2021", "Dune.2021.hi", language = "hin")))
        assertEquals("eng", LocalSubtitleMatcher.subtitleLanguageTag("Dune.2021.en.hi.srt"))
        assertEquals("por", LocalSubtitleMatcher.subtitleLanguageTag("Dune.2021.pt_BR.srt"))
    }

    @Test fun languageLikeMovieTitlesSurviveWhileUnknownTagsStayManual() {
        assertTrue(auto(score("It.2017", "It")))
        assertTrue(auto(score("It.2017", "It.en")))
        assertTrue(auto(score("Broken.English.2007", "Broken English")))
        assertTrue(manual(score("Dune.2021", "Dune.2021.xyz")))
        assertTrue(manual(score("Dune.2021", "Dune.2021.en.xyz")))
        assertTrue(manual(score("Dune.2021", "Dune.2021.fr.en")))
        assertEquals("It" to "eng", LocalSubtitleMatcher.archiveNameParts("It.2017.mkv", "It.en.srt"))
        assertEquals("Broken English" to null, LocalSubtitleMatcher.archiveNameParts("Broken.English.2007.mkv", "Broken English.srt"))
    }

    @Test fun conventionalTsSourceIsNotTreatedAsTsonga() {
        assertTrue(auto(score("Dune.2021", "Dune.2021.TS")))
        assertTrue(manual(score("Dune.2021", "Dune.2021.ts-ZA")))
        assertTrue(auto(score("Dune.2021", "Dune.2021.ts-ZA", language = "tso")))
    }

    @Test fun dashNumbersCanBeSequelsAndDateOnlyUncertaintyIsManual() {
        assertTrue(auto(score("Movie - 2", "Movie.2.en")))
        assertEquals(0, score("Movie - 2", "Movie.3.en"))
        assertTrue(auto(score("Frieren - 01v2", "Frieren.Ep01.en")))
        assertTrue(manual(score("Movie.2024.01.15", "Movie.2024.en")))
        assertEquals(0, score("Daily.Show.2024.01.15", "Daily.Show.2024.01.16.en"))
        assertTrue(auto(score("Daily.Show.2024.01.15", "Daily.Show.2024-01-15.en")))
    }

    @Test fun aspectRatiosAreNotEpisodesWhileYearQualifiedSeasonNotationStillWorks() {
        for (filename in listOf("Movie.9x16.mkv", "Movie.2.39x1.mkv", "Movie.3x4.mkv")) {
            assertFalse(filename, MediaFilenameParser.parse(filename).isSeries)
        }
        assertEquals(2, MediaFilenameParser.parse("The.Bear.2022.2x01.mkv").season)
        assertEquals(1, MediaFilenameParser.parse("The.Bear.2022.2x01.mkv").episode)
        assertTrue(auto(score("[Show].S01E01", "Show.S01E01.en")))
        assertTrue(auto(score("[SubsPlease] Frieren - 01", "Frieren.Ep01.en")))
    }

    @Test fun regionalSpellingsRomanNumbersAndEditionIdentityAreConservative() {
        assertTrue(auto(score("Sørensen.2000", "Sorensen.2000.en")))
        assertTrue(auto(score("Æon Flux.2005", "Aeon Flux.2005.en")))
        assertTrue(auto(score("Straße.2024", "Strasse.2024.en")))
        assertTrue(auto(score("Rocky II.1979", "Rocky 2.1979.en")))
        assertEquals(0, score("Rocky II", "Rocky 3.en"))
        assertTrue(manual(score("Movie.2024.Ultimate.Cut", "Movie.2024.en")))
        assertTrue(manual(score("Movie.2024.Remastered", "Movie.2024.en")))
        assertEquals(0, score("Movie.2024.Final.Cut", "Movie.2024.Theatrical.en"))
        assertTrue(manual(score("Dune", "Dune.en", subDir = "Downloads/Other release")))
        assertTrue(auto(score("Dune", "Dune.en")))
    }

    @Test fun directFileScanFollowsOnlyRelevantSubtitleEpisodeDirectories() {
        val root = Files.createTempDirectory("velo-sidecars").toFile()
        try {
            val good = listOf("Show.S02E04.en.srt", "Subs/S02E04/en/English.srt", "Subs/Season 2/Episode 4/English.srt")
            val others = listOf("Subs/S02E03/English.srt", "Unrelated/Show.S02E04.en.srt", "Subs/S02E04/en/readme.txt")
            for (path in good + others) root.resolve(path).apply { parentFile!!.mkdirs(); writeText("test") }
            val found = LocalSubtitleMatcher.scanSiblingSubtitleFiles(root, "Show.S02E04.mkv")
                .map { it.relativeTo(root).invariantSeparatorsPath }.toSet()
            assertEquals(good.toSet(), found)
            assertTrue(auto(score("Show.S02E04", "English", subDir = "Movies/Some movie/Subs/Season 2/Episode 4")))
        } finally {
            root.deleteRecursively()
        }
    }
}
