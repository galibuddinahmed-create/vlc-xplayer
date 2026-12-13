package com.vlcxplayer.app.ui.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryMediaTextTest {
    @Test fun filenamesMatchSpacesPunctuationAndAccentVariants() {
        val dune = normalizeLibrarySearch("Dune.2021.WEB-DL.mkv")
        assertTrue(librarySearchMatches(dune, librarySearchWords("dune 2021")))
        assertTrue(librarySearchMatches(dune, librarySearchWords("DUNE_2021.web")))
        assertFalse(librarySearchMatches(dune, librarySearchWords("dune 1984")))
        assertTrue(librarySearchMatches(normalizeLibrarySearch("Amélie (2001)"), librarySearchWords("amelie 2001")))
    }

    @Test fun naturalSortingUsesSeasonAndEpisodeNumbersRatherThanLexicalOrPaddedOrders() {
        val unexpected = listOf("Show.S10E2.mkv", "Show.S02E10.mkv", "Show.S2E2.mkv", "Show.S1E12.mkv")
        val expected = listOf("Show.S1E12.mkv", "Show.S2E2.mkv", "Show.S02E10.mkv", "Show.S10E2.mkv")
        assertEquals(expected, unexpected.sortedWith(::compareEpisodeNames))
        assertTrue(compareEpisodeNames("clip 99999999999999999", "clip 100000000000000000") < 0)
    }
}
