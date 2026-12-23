package com.vlcxplayer.app

import com.vlcxplayer.app.data.local.AppSettings
import com.vlcxplayer.app.data.local.PortableBackup
import com.vlcxplayer.app.data.local.PortableBackupCodec
import com.vlcxplayer.app.data.local.PortableSettings
import com.vlcxplayer.app.data.media.StreamAddress
import com.vlcxplayer.app.data.subtitle.LocalSubtitleMatcher
import com.vlcxplayer.app.data.subtitle.OnlineSubtitleSupport
import com.vlcxplayer.app.data.subtitle.SrtParser
import com.vlcxplayer.app.data.subtitle.SubtitlePack
import java.io.ByteArrayOutputStream
import java.nio.charset.Charset
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class VeloAuditRegressionTest {

    @Test fun onlineLanguageKeySupportsDisplayNamesAndIsoB() {
        assertEquals("swe", OnlineSubtitleSupport.languageKey("Swedish").let { OnlineSubtitleSupport.languageToIso3[it] })
        assertTrue(OnlineSubtitleSupport.languageMatches("Swedish", "swe"))
        assertTrue(OnlineSubtitleSupport.languageMatches("Czech", "cze"))
        assertTrue(OnlineSubtitleSupport.languageMatches("cze", "cs"))
        assertTrue(OnlineSubtitleSupport.languageMatches("Greek", "gre"))
        assertTrue(OnlineSubtitleSupport.languageMatches("Hebrew", "heb"))
        assertTrue(OnlineSubtitleSupport.languageMatches("Romanian", "rum"))
        assertTrue(OnlineSubtitleSupport.languageMatches("Persian", "per"))
        assertTrue(OnlineSubtitleSupport.languageMatches("Ukrainian", "ukr"))
        assertTrue(OnlineSubtitleSupport.languageMatches("Thai", "tha"))
        assertTrue(OnlineSubtitleSupport.languageMatches("Vietnamese", "vie"))
        assertEquals("pt-br", OnlineSubtitleSupport.languageKey("pt-BR"))
    }

    @Test fun srtParserDecodesAdditionalLegacyCodepages() {
        val polish = "1\n00:00:01,000 --> 00:00:02,000\nZażółć gęślą jaźń\n"
        assertEquals(
            polish,
            SrtParser.decodeBytesToUtf8(polish.toByteArray(Charset.forName("windows-1250")), "pol")
        )
        val hebrew = "1\n00:00:01,000 --> 00:00:02,000\nשלום עולם\n"
        assertEquals(
            hebrew,
            SrtParser.decodeBytesToUtf8(hebrew.toByteArray(Charset.forName("windows-1255")), "heb")
        )
        val ukrainian = "1\n00:00:01,000 --> 00:00:02,000\nПривіт світе\n"
        assertEquals(
            ukrainian,
            SrtParser.decodeBytesToUtf8(ukrainian.toByteArray(Charset.forName("windows-1251")), "ukr")
        )
    }

    @Test fun localSubtitleMatcherParsesBracketedAndParenthesizedLanguageTags() {
        assertEquals("eng", LocalSubtitleMatcher.subtitleLanguageTag("Movie.2020 (English).srt"))
        assertEquals("eng", LocalSubtitleMatcher.subtitleLanguageTag("Movie.2020 [eng].srt"))
        assertEquals("fra", LocalSubtitleMatcher.subtitleLanguageTag("Movie.2020 (fr).srt"))
        assertEquals("eng", LocalSubtitleMatcher.subtitleLanguageTag("Movie.2020 (en-US).srt"))
    }

    @Test fun subtitlePackHandlesNonUtf8NamesAndFolderLanguageRules() {
        val srt = "1\n00:00:01,000 --> 00:00:02,000\nHello\n".toByteArray()
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes, Charset.forName("CP437")).use { output ->
            output.putNextEntry(ZipEntry("Café.2020.en.srt"))
            output.write(srt)
            output.closeEntry()
        }
        assertArrayEquals(srt, SubtitlePack.extract(bytes.toByteArray(), "Cafe.2020.mkv", "eng"))

        val folderBytes = ByteArrayOutputStream()
        ZipOutputStream(folderBytes).use { output ->
            // "Remember It" ends with "It" (ISO-2 for Italian) and must NOT be misclassified as Italian.
            output.putNextEntry(ZipEntry("Remember It/Movie.2020.srt"))
            output.write(srt)
            output.closeEntry()
        }
        assertArrayEquals(srt, SubtitlePack.extract(folderBytes.toByteArray(), "Movie.2020.mkv", "eng"))
    }

    @Test fun turkishLocaleDoesNotBreakSubtitleLanguageMatching() {
        val previous = Locale.getDefault()
        Locale.setDefault(Locale.forLanguageTag("tr-TR"))
        try {
            assertEquals("ita", OnlineSubtitleSupport.languageKey("IT").let { OnlineSubtitleSupport.languageToIso3[it] })
            assertEquals("hin", OnlineSubtitleSupport.languageKey("HI").let { OnlineSubtitleSupport.languageToIso3[it] })
            assertEquals("eng", LocalSubtitleMatcher.subtitleLanguageTag("Movie.2020 [ENGLISH].srt"))
        } finally {
            Locale.setDefault(previous)
        }
    }

    @Test fun streamAddressAcceptsSpacesUnderscoresAndIpv6ZoneIds() {
        assertNotNull(StreamAddress.parse("https://example.com/My Movie.mp4"))
        assertNotNull(StreamAddress.parse("http://my_server:8080/live.ts"))
        assertNotNull(StreamAddress.parse("http://[fe80::1%25wlan0]:8080/a.mp4"))
        val redacted = StreamAddress.parse("https://user:pass@example.com/My Movie.mp4?token=secret")
        assertNotNull(redacted)
        assertEquals("https://example.com", redacted!!.label)
    }

    @Test fun portableBackupRoundTripsAllNewSettingsAndRejectsNullTypes() {
        val settings = PortableSettings.from(
            AppSettings(
                autoFetchOnlineSubtitles = true,
                autoFetchTitleFallback = true,
                useSeriesPlaybackDefaults = true
            )
        )
        val backup = PortableBackup(settings = settings, history = emptyList())
        val decoded = PortableBackupCodec.decode(PortableBackupCodec.encode(backup).inputStream())
        assertEquals(settings, decoded.settings)
        assertThrows(IllegalArgumentException::class.java) {
            PortableBackupCodec.decode("""{"version":2,"settings":null,"history":[]}""".byteInputStream())
        }
    }
}
