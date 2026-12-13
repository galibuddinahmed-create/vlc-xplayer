package com.vlcxplayer.app.data.subtitle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.File
import kotlin.random.Random

class SubtitleTimingRegressionTest {

    @Test fun adjacentSrtCuesPreserveDialogueAndMarkupOnBake() {
        val source = File.createTempFile("original_", ".srt")
        val output = File.createTempFile("adjusted_", ".srt")
        try {
            source.writeText(
                "1\n00:0:01,1000 --> 00:0:02,000 X1:10 X2:100 Y1:20 Y2:40\n" +
                    "<i>Look &amp; listen</i>\n2\n00:00:03,000 --> 00:00:04,000\n" +
                    "{\\an8}<font color=\"red\">Second cue</font>\n"
            )
            val cues = SrtParser.parseForRewrite(source)
            assertEquals(listOf("Look & listen", "Second cue"), cues.map { it.text })
            assertEquals(1100L, cues.first().startMs)
            SrtParser.writeCalibratedSrt(cues, 100L, outputFile = output)
            assertTrue(output.readText().contains("00:00:01,200 --> 00:00:02,100 X1:10"))
            assertTrue(output.readText().contains("<i>Look &amp; listen</i>"))
            assertTrue(output.readText().contains("{\\an8}<font color=\"red\">Second cue</font>"))
            assertEquals(2, SrtParser.parse(output).size)
        } finally {
            source.delete()
            output.delete()
        }
    }

    @Test fun damagedSrtAndNonSrtCannotBeSilentlyRewritten() {
        val srt = File.createTempFile("malformed_", ".srt")
        val ass = File.createTempFile("styled_", ".ass")
        try {
            srt.writeText("1\n00:00:01,000 --> 00:00:02,000\nFirst\n2\n00:00:03:12 --> 00:00:04:03\nTimecode")
            assertEquals(listOf("First"), SrtParser.parse(srt).map { it.text })
            assertThrows(IllegalArgumentException::class.java) { SrtParser.parseForRewrite(srt) }
            assertThrows(IllegalArgumentException::class.java) { SrtParser.parseForRewrite(ass) }
        } finally {
            srt.delete()
            ass.delete()
        }
    }

    @Test fun assCuesHandleCustomColumnOrderCommasAndNewlines() {
        val ass = """
            [Script Info]
            ScriptType: v4.00+
            [Events]
            Format: End, Start, Style, Text
            Dialogue: 0:01:03.75,0:01:02.35,Default,{\i1}Hi, there!\NNew line
            Comment: 0:01:04.75,0:01:03.75,Default,Do not show this
            Dialogue: 0:01:06.50,0:01:05.00,Artwork,{\p1}m 0 0 l 20 20
        """.trimIndent()
        val cue = SrtParser.parseText(ass).single()
        assertEquals(62_350L, cue.startMs)
        assertEquals(63_750L, cue.endMs)
        assertEquals("Hi, there!\nNew line", cue.text)
    }

    @Test fun assKeepsTextInMiddleColumnsAndHeaderlessEvents() {
        val reordered = "[Events]\nFormat: Start, Text, End, Style\n" +
            "Dialogue: 0:00:01.00,Hello, world!,0:00:02.00,Default"
        val headerless = "Dialogue: 0,0:00:02.00,0:00:03.00,Default,,0,0,0,,Hey"
        assertEquals("Hello, world!", SrtParser.parseText(reordered).single().text)
        assertEquals("Hey", SrtParser.parseText(headerless).single().text)
        assertEquals("Hey", SrtParser.parseText("[Script Info]\n[V4+ Styles]\nFormat: Name, Fontname, Fontsize\n" + headerless).single().text)
        val srt = "1\n00:00:01,000 --> 00:00:02,000\nDialogue: Not an ASS event."
        assertEquals("Dialogue: Not an ASS event.", SrtParser.parseText(srt).single().text)
    }

    @Test fun srtSoftBreakDisplaysAsNewlineButBakesWithoutChangingSourceText() {
        val source = File.createTempFile("original_break_", ".srt")
        val output = File.createTempFile("adjusted_break_", ".srt")
        try {
            source.writeText("1\n00:00:01,000 --> 00:00:02,000\nFirst\\NSecond")
            val cues = SrtParser.parseForRewrite(source)
            assertEquals("First\nSecond", cues.single().text)
            SrtParser.writeCalibratedSrt(cues, 100, outputFile = output)
            assertTrue(output.readText().contains("First\\NSecond"))
        } finally {
            source.delete()
            output.delete()
        }
    }

    @Test fun vttKeepsCueTextButOmitsIdentifiersAndComments() {
        val text = """
            WEBVTT

            NOTE
            0:02:00.000 --> 0:03:00.000

            first-cue-id
            61:05.1234 --> 61:08.5678 line:100%
            <v Speaker>Hello</v> &lt;everyone&gt;
        """.trimIndent()
        val cue = SrtParser.parseText(text).single()
        assertEquals(3_665_123L, cue.startMs)
        assertEquals("Hello <everyone>", cue.text)
    }

    @Test fun calibrationAlignsSpeechAndSubtitleStartsDespiteLongDisplayTimes() {
        val rng = Random(129)
        val cues = generateSequence(1100L) { it + rng.nextInt(25, 55) * 100L }
            .takeWhile { it < 170_000L }
            .mapIndexed { index, start -> SubtitleCue(index, start, start + 2300, "Dialogue") }
            .toList()
        val audio = FloatArray(1800)
        for (cue in cues) {
            val actualStart = (cue.startMs / 100).toInt() + 15
            (actualStart until actualStart + 11).forEach { audio[it] = 1f }
        }
        val subtitleEnvelope = SubtitleAutoCalibrator.buildSubtitleActivityVector(cues, 0L, audio.size)
        val (lag, confidence) = SubtitleAutoCalibrator.findBestLag(SubtitleAutoCalibrator.speechOnsets(audio), subtitleEnvelope)
        assertEquals(15, lag)
        assertTrue(confidence >= 30)
    }

    @Test fun shortTailAndIsolatedOpeningCueDoNotChoosePaddedWindow() {
        val cues = listOf(2_000L, 190_000L, 191_000L, 200_000L, 220_000L, 232_000L)
            .mapIndexed { index, start -> SubtitleCue(index, start, start + 500, "Dialogue") }
        assertEquals(175_000L, SubtitleAutoCalibrator.chooseWindowStart(cues, 0L, 400_000L))
        assertEquals(180_000L, SubtitleAutoCalibrator.chooseWindowStart(cues, 209_000L, 240_000L))
    }

    @Test fun aliasesDoNotManufactureDriftButPalAndFilmDiffer() {
        assertFalse(SubtitleAutoCalibrator.needsScaling(23.976, 24.0))
        assertFalse(SubtitleAutoCalibrator.needsScaling(29.97, 30.0))
        assertFalse(SubtitleAutoCalibrator.needsScaling(60.0, 59.94))
        assertFalse(SubtitleAutoCalibrator.needsScaling(48.0, 47.952))
        assertTrue(SubtitleAutoCalibrator.needsScaling(23.976, 25.0))
    }
}
