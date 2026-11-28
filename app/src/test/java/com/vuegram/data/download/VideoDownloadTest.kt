package com.vuegram.data.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Offline file names: safe for a file system, unique per message, and still readable. */
class VideoDownloadTest {
    @Test
    fun titleAndMessageId() {
        assertEquals("Tap_1_123.mp4", VideoDownload.fileNameFor("Tap 1", 123))
    }

    @Test
    fun vietnameseLettersKept_illegalCharsReplaced() {
        assertEquals("Phim_Tết_2026_tập_1_7.mp4", VideoDownload.fileNameFor("Phim Tết 2026: tập *1*?", 7))
    }

    @Test
    fun existingMp4SuffixNotDoubled() {
        assertEquals("Match_highlights_9.mp4", VideoDownload.fileNameFor("Match highlights.mp4", 9))
    }

    @Test
    fun blankTitleFallsBackToVideo() {
        assertEquals("video_42.mp4", VideoDownload.fileNameFor("   ", 42))
        assertEquals("video_42.mp4", VideoDownload.fileNameFor("///", 42))
    }

    @Test
    fun longTitleIsCut() {
        val name = VideoDownload.fileNameFor("a".repeat(200), 1)
        assertTrue(name.length <= 80 + "_1.mp4".length)
        assertTrue(name.endsWith("_1.mp4"))
    }
}
