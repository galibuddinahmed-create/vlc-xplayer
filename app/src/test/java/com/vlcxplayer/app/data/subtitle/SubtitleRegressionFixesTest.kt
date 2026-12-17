package com.vlcxplayer.app.data.subtitle

import java.io.ByteArrayOutputStream
import java.nio.charset.Charset
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleRegressionFixesTest {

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

    @Test fun palAndFilmRatesShareAFamilyWithoutScaling() {
        assertFalse(SubtitleAutoCalibrator.needsScaling(50.0, 25.0))
        assertFalse(SubtitleAutoCalibrator.needsScaling(25.0, 50.0))
        assertFalse(SubtitleAutoCalibrator.needsScaling(24.975, 25.0))
        assertFalse(SubtitleAutoCalibrator.needsScaling(49.95, 50.0))
        assertFalse(SubtitleAutoCalibrator.needsScaling(24.0, 48.0))
        assertTrue(SubtitleAutoCalibrator.needsScaling(24.0, 25.0))
        assertTrue(SubtitleAutoCalibrator.needsScaling(23.976, 25.0))
    }

    @Test fun selectedMovieAndSeriesTitlesNameDownloadedArchives() {
        assertEquals(
            "Poor Things.2024.mkv",
            OnlineSubtitleRepository.buildArchiveVideoName("Poor Things", 2024, isSeries = false, season = null, episode = null)
        )
        assertEquals(
            "Good Show.2024.S01E03.mkv",
            OnlineSubtitleRepository.buildArchiveVideoName("Good Show", 2024, isSeries = true, season = 1, episode = 3)
        )
        val readable = "1\n00:00:01,000 --> 00:00:02,000\nGood line\n".toByteArray()
        val pack = zip("Poor.Things.2024.en.srt" to readable)
        val archiveName = OnlineSubtitleRepository.buildArchiveVideoName(
            "Poor Things", 2024, isSeries = false, season = null, episode = null
        )
        assertArrayEquals(readable, SubtitlePack.extract(pack, archiveName!!, "eng"))
    }

    @Test fun legacyKoreanAndChineseEncodingsDecodeWithoutMojibake() {
        val korean = "1\n00:00:01,000 --> 00:00:02,000\n안녕하세요 자막입니다\n"
        assertEquals(
            korean,
            SrtParser.decodeBytesToUtf8(korean.toByteArray(Charset.forName("x-windows-949")), "kor")
        )
        assertEquals(
            korean,
            SrtParser.decodeBytesToUtf8(korean.toByteArray(Charset.forName("EUC-KR")), "ko")
        )
        val simplified = "1\n00:00:01,000 --> 00:00:02,000\n这是一个简体中文字幕测试\n"
        assertEquals(
            simplified,
            SrtParser.decodeBytesToUtf8(simplified.toByteArray(Charset.forName("GBK")), "chi")
        )
        val traditional = "1\n00:00:01,000 --> 00:00:02,000\n這是一個繁體中文字幕測試，我們要看看解碼是否正確。\n"
        assertEquals(
            traditional,
            SrtParser.decodeBytesToUtf8(traditional.toByteArray(Charset.forName("Big5")), "zho")
        )
    }

    @Test fun numericDialogueIsPreservedInsteadOfBeingTreatedAsCueIndex() {
        val onlyNumeric = """
            1
            00:00:01,000 --> 00:00:02,000
            2
            00:00:03,000 --> 00:00:04,000
            Second cue
        """.trimIndent()
        assertEquals(listOf("2", "Second cue"), SrtParser.parseText(onlyNumeric).map { it.text })

        val trailingNumeric = """
            1
            00:00:01,000 --> 00:00:02,000
            Channel 2
            5
            00:00:03,000 --> 00:00:04,000
            Next cue
        """.trimIndent()
        assertEquals(listOf("Channel 2\n5", "Next cue"), SrtParser.parseText(trailingNumeric).map { it.text })

        val separatedIndex = """
            1
            00:00:01,000 --> 00:00:02,000
            First cue

            2
            00:00:03,000 --> 00:00:04,000
            Second cue
        """.trimIndent()
        assertEquals(listOf("First cue", "Second cue"), SrtParser.parseText(separatedIndex).map { it.text })
    }
}
