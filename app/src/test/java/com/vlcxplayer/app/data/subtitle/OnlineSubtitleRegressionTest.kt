package com.vlcxplayer.app.data.subtitle

import java.io.ByteArrayOutputStream
import java.util.Random
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Test

class OnlineSubtitleRegressionTest {
    private val readable = "1\n00:00:01,000 --> 00:00:02,000\nGood line\n".toByteArray()

    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { output ->
            for ((name, payload) in entries) {
                output.putNextEntry(ZipEntry(name))
                output.write(payload)
                output.closeEntry()
            }
        }
        return bytes.toByteArray()
    }

    @Test fun archiveCanBeLargerThanPlainSubtitleAndSkipsNonSubtitle() {
        val font = ByteArray(9 * 1024 * 1024).also { Random(9183).nextBytes(it) }
        val pack = zip("assets/font.ttf" to font, "Show.S01E05.en.srt" to readable)
        val download = SubtitlePack.readDownload(pack.inputStream())
        assertArrayEquals(readable, SubtitlePack.extract(download, "Show.S01E05.mkv", "eng"))
        assertThrows(IllegalArgumentException::class.java) {
            SubtitlePack.readDownload(font.inputStream())
        }
    }

    @Test fun unreadableTopRankedFileAndUnrelatedEpisodeDoNotHideTheUsableFallback() {
        val pack = zip(
            "Wrong.Show.S01E05.en.srt" to "wrong".toByteArray(),
            "Show.S01E05.en.srt" to "not subtitle text".toByteArray(),
            "English.srt" to readable
        )
        assertNull(SubtitlePack.rankEntry("Show.S01E05.mkv", "Wrong.Show.S01E05.en.srt", "eng"))
        val picked = SubtitlePack.extract(pack, "Show.S01E05.mkv", "eng") {
            OnlineSubtitleSupport.normalizeDownload(it, "eng") != null
        }
        assertArrayEquals(readable, picked)
    }

    @Test fun seasonAndEpisodeMustBothBeKnownBeforeUsingAnEpisodeIdentifier() {
        assertEquals("tt123", OnlineSubtitleSupport.stremioId("tt123", null, null))
        assertEquals("tt123", OnlineSubtitleSupport.stremioId("tt123", 1, null))
        assertEquals("tt123:0:2", OnlineSubtitleSupport.stremioId("tt123", 0, 2))
    }

    @Test fun providerAliasesAndTitleTypesAreNormalized() {
        assertTrue(OnlineSubtitleSupport.languageMatches("pob", "por"))
        assertTrue(OnlineSubtitleSupport.languageMatches("Brazilian Portuguese", "pt-BR"))
        assertFalse(OnlineSubtitleSupport.languageMatches("pt", "pt-BR"))
        assertTrue(OnlineSubtitleSupport.imdbIsSeries("tvMiniSeries"))
        assertFalse(OnlineSubtitleSupport.imdbIsSeries("tvMovie"))
        assertFalse(OnlineSubtitleSupport.imdbIsSeries("tvEpisode"))
    }

    @Test fun namesAndReleaseTokensAreNotConfusedWithSubstrings() {
        assertEquals("A & B 'C'", OnlineSubtitleSupport.decodeHtml("A &amp; B &#39;C&#39;"))
        assertEquals("Release.SRT", OnlineSubtitleSupport.normalizeFileName("Release.SRT"))
        assertFalse(OnlineSubtitleSupport.hasReleaseToken("Camelot.DTS", "cam"))
        assertFalse(OnlineSubtitleSupport.hasReleaseToken("Camelot.DTS", "ts"))
        assertTrue(OnlineSubtitleSupport.hasReleaseToken("Movie.720p.CAM-GRP", "cam"))
    }

    @Test fun onlyStrongestCopyOfSameNamedReleaseRemainsAndVariantsStayAvailable() {
        val low = OnlineSubtitleCandidate("1", "one", "Movie.2024.en.srt", "Movie 2024", "eng", "", matchScore = 10)
        val same = low.copy(id = "2", provider = "two", language = "en", matchScore = 80)
        val variant = same.copy(id = "3", forced = true, matchScore = 40)
        assertEquals(listOf(same, variant), OnlineSubtitleSupport.rankAndDeduplicate(listOf(low, same, variant)))
    }

    @Test fun normalizesSbvAndRecognizesOtherSupportedTextFormats() {
        val sbv = "0:00:01.250,0:00:02.500\nHello\n\n".toByteArray()
        val (srt, extension) = OnlineSubtitleSupport.normalizeDownload(sbv, "eng")!!
        assertEquals(".srt", extension)
        assertEquals(1250, SrtParser.parseText(srt).single().startMs.toInt())
        assertEquals(".sub", OnlineSubtitleSupport.normalizeDownload("{24}{48}Hello".toByteArray(), "eng")?.second)
        val ttml = """<tt xmlns="http://www.w3.org/ns/ttml"><body><div><p begin="00:00:01.000" end="00:00:02.000">Hi</p></div></body></tt>"""
        assertEquals(".ttml", OnlineSubtitleSupport.normalizeDownload(ttml.toByteArray(), "eng")?.second)
    }
}
