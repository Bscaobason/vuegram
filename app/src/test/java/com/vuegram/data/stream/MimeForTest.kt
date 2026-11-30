package com.vuegram.data.stream

import org.junit.Assert.assertEquals
import org.junit.Test

/** The stream's Content-Type, from the file's name: an MKV served as video/mp4 cannot be parsed. */
class MimeForTest {
    @Test
    fun mkvIsMatroska() {
        assertEquals("video/x-matroska", TdStreamServer.mimeFor("video.mkv"))
    }

    @Test
    fun mkvWithSuffixAfterTheExtensionIsMatroska() {
        // The display title carries the message id after the extension: "…kimngonx5.mkv_420080…".
        assertEquals(
            "video/x-matroska",
            TdStreamServer.mimeFor("A_Record_Of_A_Mortals_Journey_To_Immortality_4K_10Bit_HDR_202_TMPĐ_kimngonx5.mkv_420080")
        )
    }

    @Test
    fun mp4AndM4vAreMp4() {
        assertEquals("video/mp4", TdStreamServer.mimeFor("video.mp4"))
        assertEquals("video/mp4", TdStreamServer.mimeFor("video.m4v"))
    }

    @Test
    fun otherContainersKeepTheirType() {
        assertEquals("video/webm", TdStreamServer.mimeFor("video.webm"))
        assertEquals("video/quicktime", TdStreamServer.mimeFor("video.mov"))
        assertEquals("video/x-msvideo", TdStreamServer.mimeFor("video.avi"))
    }

    @Test
    fun extensionIsCaseInsensitive() {
        assertEquals("video/x-matroska", TdStreamServer.mimeFor("VIDEO.MKV"))
    }

    @Test
    fun unknownOrMissingExtensionFallsBackToMp4() {
        assertEquals("video/mp4", TdStreamServer.mimeFor("Family video 2024"))
        assertEquals("video/mp4", TdStreamServer.mimeFor("clip.xyz"))
        assertEquals("video/mp4", TdStreamServer.mimeFor("noext"))
    }
}
