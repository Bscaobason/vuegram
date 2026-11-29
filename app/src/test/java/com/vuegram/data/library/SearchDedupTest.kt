package com.vuegram.data.library

import com.vuegram.domain.model.MediaItem
import com.vuegram.domain.model.MediaType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** Global search hides a repost: the same title, length and size in another channel is one video. */
class SearchDedupTest {

    private fun video(chatId: Long, messageId: Long, title: String, seconds: Int = 360, size: Long = 48_000_000L) =
        MediaItem(
            chatId = chatId, messageId = messageId, date = 1_700_000_000, type = MediaType.Video,
            title = title, fileId = 1, fileSizeBytes = size, durationSeconds = seconds
        )

    @Test
    fun `same video reposted in another channel has one key`() {
        val first = video(chatId = 11, messageId = 100, title = "Houthi công bố video ghi lại")
        val repost = video(chatId = 22, messageId = 57, title = "Houthi công bố video ghi lại")
        assertEquals(LibraryRepository.dedupKey(first), LibraryRepository.dedupKey(repost))
    }

    @Test
    fun `same title in another case still matches`() {
        val first = video(chatId = 11, messageId = 100, title = "Hoạt Hình Trung Quốc")
        val repost = video(chatId = 22, messageId = 57, title = "HOẠT HÌNH TRUNG QUỐC")
        assertEquals(LibraryRepository.dedupKey(first), LibraryRepository.dedupKey(repost))
    }

    @Test
    fun `different length is a different video`() {
        val first = video(chatId = 11, messageId = 100, title = "News", seconds = 360)
        val other = video(chatId = 22, messageId = 57, title = "News", seconds = 361)
        assertNotEquals(LibraryRepository.dedupKey(first), LibraryRepository.dedupKey(other))
    }

    @Test
    fun `different size is a different video`() {
        val first = video(chatId = 11, messageId = 100, title = "News", size = 48_000_000L)
        val other = video(chatId = 22, messageId = 57, title = "News", size = 48_000_001L)
        assertNotEquals(LibraryRepository.dedupKey(first), LibraryRepository.dedupKey(other))
    }

    @Test
    fun `blank titles fall back to the message itself`() {
        val first = video(chatId = 11, messageId = 100, title = "  ")
        val other = video(chatId = 22, messageId = 57, title = "")
        assertNotEquals(LibraryRepository.dedupKey(first), LibraryRepository.dedupKey(other))
        assertEquals(LibraryRepository.dedupKey(first), LibraryRepository.dedupKey(first))
    }
}
