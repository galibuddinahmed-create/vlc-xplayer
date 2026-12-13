package com.vlcxplayer.app.data.subtitle

import com.vlcxplayer.app.data.local.AppSettings
import com.vlcxplayer.app.data.local.SubtitleAppearance
import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SubtitleDailyUseTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun settingsDefaultToNoOnlineRequestsAndAppearanceRemainsBounded() {
        assertFalse(AppSettings().autoFetchOnlineSubtitles)
        assertEquals(
            listOf("--sub-text-scale=160", "--freetype-color=16777215", "--freetype-background-color=0", "--freetype-background-opacity=128", "--sub-margin=0"),
            SubtitleAppearance(1000, 50, -10).vlcOptions()
        )
        assertEquals("--freetype-background-opacity=255", SubtitleAppearance(backgroundOpacityPct = 200).vlcOptions()[3])
    }

    @Test fun automaticSelectionRequiresAnUnambiguousExactHashAndExpectedLanguage() {
        val exact = OnlineSubtitleCandidate("1", "Provider", "Series.en.srt", "Normal", "eng", "https://example.test/1", isHashMatch = true)
        val other = exact.copy(id = "2", fileName = "Series.Alternate.en.srt")
        val wrongLanguage = exact.copy(id = "3", language = "spa")
        val forced = exact.copy(id = "4", releaseName = "Release FORCED")
        val weak = exact.copy(id = "5", isHashMatch = false)
        assertEquals(exact, OnlineSubtitleSupport.chooseAutomaticCandidate(listOf(exact, wrongLanguage, forced, weak), "en"))
        assertNull(OnlineSubtitleSupport.chooseAutomaticCandidate(listOf(exact, other), "eng"))
        assertNull(OnlineSubtitleSupport.chooseAutomaticCandidate(listOf(exact, exact.copy(id = "different-file")), "eng"))
        assertNull(OnlineSubtitleSupport.chooseAutomaticCandidate(listOf(exact.copy(language = "")), "eng"))
        assertNull(OnlineSubtitleSupport.chooseAutomaticCandidate(listOf(weak, wrongLanguage), "eng"))
        assertNull(OnlineSubtitleSupport.chooseAutomaticCandidate(listOf(exact), "all"))
    }

    @Test fun manualDownloadsAreDurableDeduplicatedAndRepairAtomically() {
        val files = temp.newFolder("assets")
        val store = SubtitleAssetStore(files)
        val text = "1\n00:00:01,100 --> 00:00:02,100\nDialogue"
        val first = store.saveDownload(text, ".srt", persistent = true)
        assertEquals("subtitle_downloads", first.parentFile?.name)
        assertEquals(first, SubtitleAssetStore(files).saveDownload(text, "srt", persistent = true))
        assertEquals(first.canonicalFile, store.exportSource(first.absolutePath))
        val outside = temp.newFile("unmanaged.srt").apply { writeText(text) }
        assertNull(store.exportSource(outside.absolutePath))
        first.writeText("damaged")
        assertEquals(text, store.saveDownload(text, "srt", persistent = true).readText())
        val working = store.saveDownload(text, ".srt", persistent = false)
        assertEquals("subtitles", working.parentFile?.name)
        assertNotEquals(first, working)
    }

    @Test fun pruneSkipsSavedRecentDurableAndUnknownUserFiles() {
        val files = temp.newFolder("asset-prune")
        val store = SubtitleAssetStore(files)
        val now = System.currentTimeMillis()
        val aged = now - TimeUnit.DAYS.toMillis(100)
        val saved = store.saveDownload("saved", ".srt", persistent = false).apply { check(setLastModified(aged)) }
        val unreferenced = store.saveDownload("old auto", ".srt", persistent = false).apply { check(setLastModified(aged)) }
        val manual = store.saveDownload("manual", ".srt", persistent = true).apply { check(setLastModified(aged)) }
        val recent = store.saveDownload("recent auto", ".srt", persistent = false)
        val working = requireNotNull(saved.parentFile)
        val user = File(working, "collection.srt").apply { writeText("personal"); check(setLastModified(aged)) }
        val elsewhere = File(files, "local_3.srt").apply { writeText("elsewhere"); check(setLastModified(aged)) }
        val generated = File(working, "local_1.srt").apply { writeText("copy"); check(setLastModified(aged)) }
        assertEquals(2, store.pruneUnreferencedWorkingFiles(listOf(saved.absolutePath), now))
        assertFalse(unreferenced.exists())
        assertFalse(generated.exists())
        listOf(saved, manual, recent, user, elsewhere).forEach { assertTrue(it.exists()) }
    }
}
