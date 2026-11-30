package com.vuegram.data.stream

import org.drinkless.tdlib.TdApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The stream-reliability helpers: same-file detection and the empty-read backoff. */
class StreamReliabilityTest {

    private fun file(remoteId: String, uniqueId: String) = TdApi.File(
        1, 0L, 0L, null,
        TdApi.RemoteFile(remoteId, uniqueId, false, false, 0L)
    )

    @Test
    fun `same remote id is the same file`() {
        assertTrue(TdStreamServer.isSameRemoteFile(file("remote-1", "unique-1"), file("remote-1", "unique-2")))
    }

    @Test
    fun `same unique id is the same file when the remote id differs`() {
        assertTrue(TdStreamServer.isSameRemoteFile(file("remote-1", "unique-1"), file("remote-2", "unique-1")))
    }

    @Test
    fun `different ids are different files`() {
        assertFalse(TdStreamServer.isSameRemoteFile(file("remote-1", "unique-1"), file("remote-2", "unique-2")))
    }

    @Test
    fun `an unknown id is never a match`() {
        assertFalse(TdStreamServer.isSameRemoteFile(file("", ""), file("", "")))
        assertFalse(TdStreamServer.isSameRemoteFile(file("remote-1", ""), file("", "")))
        assertFalse(TdStreamServer.isSameRemoteFile(null, file("remote-1", "unique-1")))
        assertFalse(TdStreamServer.isSameRemoteFile(file("remote-1", "unique-1"), null))
    }

    @Test
    fun `backoff waits longer each retry, then stops`() {
        assertEquals(300L, TdStreamServer.readBackoffDelay(0))
        assertEquals(700L, TdStreamServer.readBackoffDelay(1))
        assertEquals(1_500L, TdStreamServer.readBackoffDelay(2))
        assertNull(TdStreamServer.readBackoffDelay(3))
    }
}
