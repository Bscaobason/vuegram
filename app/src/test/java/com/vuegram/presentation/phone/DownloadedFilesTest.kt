package com.vuegram.presentation.phone

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The prefer-local match: only a finished export of this exact video counts as a local copy. */
class DownloadedFilesTest {
    private val name = "Tap_202_123.mp4"

    @Test
    fun exactNameAndSizeMatches() {
        assertTrue(DownloadedFiles.isCompleteCopy(name, 1_000L, false, name, 1_000L))
    }

    @Test
    fun unknownExpectedSizeSkipsTheSizeCheck() {
        assertTrue(DownloadedFiles.isCompleteCopy(name, 1_000L, false, name, 0L))
    }

    @Test
    fun wrongNameDoesNotMatch() {
        assertFalse(DownloadedFiles.isCompleteCopy("Tap_203_123.mp4", 1_000L, false, name, 1_000L))
    }

    @Test
    fun copyStillBeingWrittenDoesNotMatch() {
        assertFalse(DownloadedFiles.isCompleteCopy(name, 1_000L, true, name, 1_000L))
    }

    @Test
    fun emptyFileDoesNotMatch() {
        assertFalse(DownloadedFiles.isCompleteCopy(name, 0L, false, name, 1_000L))
    }

    @Test
    fun sameNameDifferentSizeDoesNotMatch() {
        // Message ids repeat across chats: a same-named video of another size is another video.
        assertFalse(DownloadedFiles.isCompleteCopy(name, 2_000L, false, name, 1_000L))
    }
}
