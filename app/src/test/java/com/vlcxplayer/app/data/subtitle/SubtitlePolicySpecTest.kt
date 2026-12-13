package com.vlcxplayer.app.data.subtitle

import com.vlcxplayer.app.data.local.SeriesPlaybackKey
import com.vlcxplayer.app.data.local.SeriesPlaybackDefaults
import com.vlcxplayer.app.data.local.SubtitleAppearance
import com.vlcxplayer.app.data.local.SubtitleTextColor
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SubtitlePolicySpecTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun clearReleaseCanWinButWrongEpisodeOrTieCannot() {
        val video = "Good.Show.S01E03.1080p.WEB-DL-GROUP.mkv"
        fun candidate(id: String, name: String) = OnlineSubtitleCandidate(id, "provider", "$name.en.srt",
            name, "eng", "https://example.test/$id")
        val correct = candidate("a", "Good.Show.S01E03.1080p.WEB-DL-GROUP")
        val wrongEp = candidate("b", "Good.Show.S01E04.1080p.WEB-DL-GROUP")
        val unknown = candidate("c", "Good.Show.1080p.WEB-DL-GROUP")
        assertEquals(correct, OnlineSubtitleSupport.chooseAutomaticCandidate(listOf(wrongEp, unknown, correct), "eng", video))
        assertNull(OnlineSubtitleSupport.chooseAutomaticCandidate(listOf(correct, correct.copy(id = "d")), "eng", video))
        assertNull(OnlineSubtitleSupport.chooseAutomaticCandidate(listOf(wrongEp, unknown), "eng", video))
    }

    @Test fun automaticDownloadsAreReusableOnlyForTheirFingerprintAndLanguage() {
        val store = SubtitleAssetStore(tmp.newFolder())
        val key = SubtitleAssetStore.automaticMatchKey("00000123456789ab", "en")
        val file = store.saveDownload("captions", "srt", persistent = false, automaticKey = key)
        assertEquals("subtitle_downloads", file.parentFile?.name)
        assertEquals(file, store.reuseAutomatic(key))
        assertNull(store.reuseAutomatic(SubtitleAssetStore.automaticMatchKey("00000123456789ab", "es")))
        assertNull(store.reuseAutomatic(SubtitleAssetStore.automaticMatchKey("00000123456789af", "en")))
    }

    @Test fun seriesDefaultsHaveAnExplicitSeasonAndKeepSettingsBounded() {
        val episode = SeriesPlaybackKey.fromFilename("Good.Show.S01E03.mkv")
        assertNotNull(episode)
        assertEquals(episode, SeriesPlaybackKey.fromFilename("Good Show S01E04.mkv"))
        assertNotEquals(episode, SeriesPlaybackKey.fromFilename("Good Show S02E04.mkv"))
        assertNotEquals(episode, SeriesPlaybackKey.fromFilename("Other Show S01E04.mkv"))
        assertNull(SeriesPlaybackKey.fromFilename("Good Show Ep04.mkv"))
        val original = SeriesPlaybackDefaults("eng", 350L, 1.2f, "English | Commentary")
        assertEquals(original, SeriesPlaybackDefaults.decode(original.encode(10)))
        assertNull(SeriesPlaybackDefaults.decode("broken-record"))
    }

    @Test fun rendererColorAndProviderErrorsAreExplicit() {
        assertTrue("--freetype-color=16776960" in SubtitleAppearance(textColor = SubtitleTextColor.YELLOW).vlcOptions())
        assertEquals(SubtitleProviderFailure.AUTHENTICATION, SubtitleProviderFailure.fromHttp(403))
        assertEquals(SubtitleProviderFailure.QUOTA, SubtitleProviderFailure.fromHttp(429))
        assertEquals(SubtitleProviderFailure.EMPTY, SubtitleProviderFailure.fromHttp(404))
    }
}
