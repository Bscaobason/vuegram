package com.vuegram.data.stream

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The progressive cache's gate: how far ahead of playback it may download, and when the disk is too low. */
class StreamCacheTest {

    private val oneGb = 1024L * 1024 * 1024

    @Test
    fun `plenty of space and nothing ahead prefetches`() {
        assertTrue(TdStreamServer.shouldPrefetchAhead(oneGb, 0))
    }

    @Test
    fun `under the 16 MB window prefetches`() {
        assertTrue(TdStreamServer.shouldPrefetchAhead(oneGb, TdStreamServer.LOOKAHEAD_BYTES - 1))
    }

    @Test
    fun `at the 16 MB window stops`() {
        assertFalse(TdStreamServer.shouldPrefetchAhead(oneGb, TdStreamServer.LOOKAHEAD_BYTES))
    }

    @Test
    fun `below 500 MB free stops even with nothing ahead`() {
        assertFalse(TdStreamServer.shouldPrefetchAhead(TdStreamServer.MIN_FREE_BYTES - 1, 0))
    }

    @Test
    fun `exactly 500 MB free still prefetches`() {
        assertTrue(TdStreamServer.shouldPrefetchAhead(TdStreamServer.MIN_FREE_BYTES, 0))
    }
}
