package com.vlcxplayer.app.data.subtitle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalSubtitleMatcherTest {
    private fun score(
        video: String,
        sub: String,
        folder: String = "Movies/One title",
        subFolder: String = folder,
        language: String = "eng"
    ) = LocalSubtitleMatcher.scoreLocalSubtitle("$video.mkv", folder, "$sub.srt", subFolder, language).first

    private fun auto(video: String, sub: String) = score(video, sub) >= LocalSubtitleMatcher.AUTO_ATTACH_THRESHOLD

    @Test fun seriesReleaseYearsDoNotChangeTitleOrEpisode() {
        assertTrue(auto("The.Bear.2022.S01E01", "The.Bear.S01E01.en"))
        assertEquals(0, score("Fargo.2014.S01E01", "Fargo.1996.S01E01.en"))
        assertFalse(auto("The.Bear.2022.S01E01", "The.Bear.2023.S01E01.en"))
    }

    @Test fun dailyAndRoundIdentityMustMatch() {
        assertEquals(0, score("Daily.Show.2024.01.15", "Daily.Show.2024.01.16.en"))
        assertTrue(auto("Daily.Show.2024.01.15", "Daily Show 2024-1-15.en"))
        assertEquals(0, score("MotoGP.Round01", "MotoGP.Round02.en"))
        assertTrue(auto("MotoGP.Round01", "MotoGP Round 1.en"))
    }

    @Test fun plausibleYearMismatchesAreManualButRemakesAreNotSuggestedAsMatches() {
        assertTrue(score("Poor.Things.2023", "Poor.Things.2024.en") in 1..79)
        assertEquals(0, score("Dune.2021", "Dune.1984.en"))
        assertTrue(score("Dune.2021", "Dune.en", subFolder = "Downloads/1984") in 1..79)
    }

    @Test fun foldedAndShortTitlesSurviveNormalization() {
        assertTrue(auto("Amélie.2001", "Amelie.2001.en"))
        assertTrue(auto("Le\u0301on.1994", "Leon.1994.en"))
        assertTrue(auto("[REC].2007", "REC.2007.en"))
        assertTrue(auto("M.1931", "M.1931.en"))
        assertTrue(auto("Intolerance.1916", "Intolerance.1916.en"))
    }

    @Test fun localizedAliasesAndNonPreferredLanguagesAreRecognized() {
        assertTrue(auto("Dune.2021", "Dune.2021.en-US"))
        assertTrue(score("Dune.2021", "Dune.2021.pt-BR", language = "por") >= 80)
        assertTrue(score("Dune.2021", "Dune.2021.ur") in 1..79)
        assertTrue(score("Dune.2021", "Dune.2021.ur", language = "urd") >= 80)
        assertFalse(LocalSubtitleMatcher.matchesLanguageTag("The English Patient.srt", "eng"))
    }

    @Test fun genericLocalizedSidecarsUseOnlyDedicatedSubfolders() {
        assertTrue(score("Dune.2021", "Arabic", subFolder = "Movies/One title/Subs", language = "ara") >= 80)
        assertTrue(score("Dune.2021", "2_English", subFolder = "Movies/One title/Subs") >= 80)
        assertTrue(score("Dune.2021", "en-US", subFolder = "Movies/One title/Subs/en") >= 80)
        assertTrue(score("Dune.2021", "English (SDH)", subFolder = "Movies/One title/Subs") in 1..79)
        assertTrue(score("Show.S02E04", "English", subFolder = "Movies/One title/Subs/S02E04") >= 80)
        assertTrue(score("Show.S02E04", "English", subFolder = "Movies/One title/Subs/S02E03") in 1..79)
        assertTrue(score("Dune.2021", "English", folder = "Download", subFolder = "Download/Subs") < 80)
    }

    @Test fun aspectRatioAndEpisodeVariantsAreNotConfused() {
        for (aspect in listOf("4x3", "16x9", "16x10", "21x9", "32x9")) {
            assertFalse(MediaFilenameParser.parse("Casablanca.1942.$aspect.mkv").isSeries)
            assertTrue(auto("Casablanca.1942.$aspect", "Casablanca.1942.en"))
        }
        assertTrue(auto("Show.S01EP01", "Show.Season 1 Ep 1.en"))
        assertTrue(auto("Frieren - 01v2", "Frieren.Ep01.en"))
        assertEquals(0, score("Frieren - 01v2", "Frieren.Ep02.en"))
    }

    @Test fun editionsAndPartsAreNotInterchangeable() {
        assertEquals(0, score("Movie.2024.Part.1", "Movie.2024.Part.2.en"))
        assertEquals(0, score("Movie.2024.CD1", "Movie.2024.CD2.en"))
        assertEquals(0, score("Movie.2024.Theatrical", "Movie.2024.EXTENDED.en"))
        assertTrue(score("Movie.2024.Extended", "Movie.2024.en") in 1..79)
        assertTrue(auto("Movie.Part.II.2024", "Movie.Part.2.2024.en"))
        assertTrue(auto("John Wick Chapter 4.2023", "John Wick 4.2023.en"))
        assertTrue(auto("Movie Vol.3.2024", "Movie Volume 3.2024.en"))
        assertTrue(auto("Se7en.1995", "Seven.1995.en"))
    }

    @Test fun fullSubtitleBeatsTheExactForcedOrSdhMatch() {
        val full = score("Dune.2021", "Dune.2021.en", subFolder = "Downloads")
        for (tag in listOf("forced", "sdh")) {
            val alternate = score("Dune.2021", "Dune.2021.en.$tag")
            assertTrue(alternate in 1..79)
            assertTrue(full > alternate)
        }
    }
}
