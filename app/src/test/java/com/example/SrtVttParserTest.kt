package com.example

import com.example.data.subtitle.SrtVttParser
import com.example.data.subtitle.YouTubeInnerTubeExtractor
import com.example.domain.model.SrtExportMode
import com.example.domain.model.SubtitleCue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SrtVttParserTest {

    @Test
    fun `parse SRT and export Vietnamese and Bilingual SRT accurately`() {
        val sampleSrt = """
            1
            00:00:01,000 --> 00:00:03,500
            Hello world!

            2
            00:00:04,000 --> 00:00:06,250
            Welcome to <b>VietDub</b>.
        """.trimIndent()

        val cues = SrtVttParser.parseSubtitleContent(sampleSrt)
        assertEquals(2, cues.size)
        assertEquals(1000L, cues[0].startMs)
        assertEquals(3500L, cues[0].endMs)
        assertEquals("Hello world!", cues[0].originalText)
        assertEquals("Welcome to VietDub.", cues[1].originalText)

        val translated = listOf(
            cues[0].copy(translatedText = "Xin chào thế giới!"),
            cues[1].copy(translatedText = "Chào mừng đến với VietDub."),
        )

        val viSrt = SrtVttParser.formatToSrt(translated, SrtExportMode.VIETNAMESE_ONLY)
        assertTrue(viSrt.contains("00:00:01,000 --> 00:00:03,500\nXin chào thế giới!"))
        assertTrue(!viSrt.contains("Hello world!"))

        val biSrt = SrtVttParser.formatToSrt(translated, SrtExportMode.BILINGUAL)
        assertTrue(biSrt.contains("Xin chào thế giới!\nHello world!"))
    }

    @Test
    fun `parse WebVTT strips inline cue tags and deduplicates roll-up lines`() {
        val sampleVtt = """
            WEBVTT
            Kind: captions
            Language: en

            00:00:01.000 --> 00:00:02.500 align:start position:0%
            <c>Hello everyone</c>

            00:00:02.500 --> 00:00:04.000
            Hello everyone today we learn Kotlin
        """.trimIndent()

        val cues = SrtVttParser.parseSubtitleContent(sampleVtt)
        assertEquals(2, cues.size)
        assertEquals("Hello everyone", cues[0].originalText)
        assertEquals("today we learn Kotlin", cues[1].originalText)
    }

    @Test
    fun `parse YouTube XML timedtext with HTML entities`() {
        val xml = """
            <?xml version="1.0" encoding="utf-8" ?>
            <transcript>
              <text start="1.5" dur="2.0">It&#39;s fast &amp; free</text>
              <text start="4.0" dur="3.0">Line two</text>
            </transcript>
        """.trimIndent()

        val cues = SrtVttParser.parseSubtitleContent(xml)
        assertEquals(2, cues.size)
        assertEquals("It's fast & free", cues[0].originalText)
        assertEquals(1500L, cues[0].startMs)
        assertEquals(3500L, cues[0].endMs)
    }

    @Test
    fun `extract YouTube video ID from standard, shorts, and shared text`() {
        assertEquals(
            "dQw4w9WgXcQ",
            YouTubeInnerTubeExtractor.extractVideoId("https://www.youtube.com/watch?v=dQw4w9WgXcQ&t=42s")
        )
        assertEquals(
            "dQw4w9WgXcQ",
            YouTubeInnerTubeExtractor.extractVideoId("Check out this video https://youtu.be/dQw4w9WgXcQ?si=abc")
        )
        assertEquals(
            "abcDEF123_-",
            YouTubeInnerTubeExtractor.extractVideoId("https://youtube.com/shorts/abcDEF123_-")
        )
        assertEquals(
            "https://www.tiktok.com/@user/video/1234567890",
            YouTubeInnerTubeExtractor.extractFirstUrl("Xem video hay https://www.tiktok.com/@user/video/1234567890 nha!")
        )
    }

    @Test
    fun `parse timestamped plain transcript preserves ordering`() {
        val transcript = """
            [00:05] First sentence
            [00:12] Second sentence
        """.trimIndent()

        val cues: List<SubtitleCue> = SrtVttParser.parseSubtitleContent(transcript)
        assertEquals(2, cues.size)
        assertEquals(5000L, cues[0].startMs)
        assertEquals(12000L, cues[0].startMs + (cues[1].startMs - cues[0].startMs))
        assertEquals("First sentence", cues[0].originalText)
        assertEquals("Second sentence", cues[1].originalText)
    }
}
