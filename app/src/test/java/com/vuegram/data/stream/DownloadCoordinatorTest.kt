package com.vuegram.data.stream

import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.drinkless.tdlib.TdApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** The download coordinator: one in-flight download per file, never a competing one. */
class DownloadCoordinatorTest {

    private fun coordinator(
        calls: AtomicInteger,
        started: CountDownLatch? = null,
        release: CountDownLatch? = null,
        failWith: IOException? = null
    ) = DownloadCoordinator { _, _, _, _ ->
        calls.incrementAndGet()
        started?.countDown()
        if (release != null) assertTrue(release.await(10, TimeUnit.SECONDS))
        failWith?.let { throw it }
        TdApi.Ok()
    }

    @Test
    fun `a second download for the same file waits instead of starting another`() {
        val calls = AtomicInteger(0)
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val coordinator = coordinator(calls, started, release)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val first = pool.submit { coordinator.download(7, 32, 0, 512, 30) }
            assertTrue(started.await(10, TimeUnit.SECONDS))
            val second = pool.submit { coordinator.download(7, 32, 512, 512, 30) }
            Thread.sleep(300)
            assertEquals("the waiter must not start a second download", 1, calls.get())
            release.countDown()
            assertTrue(first.get(10, TimeUnit.SECONDS) is DownloadCoordinator.Outcome.Own)
            assertEquals(DownloadCoordinator.Outcome.Shared, second.get(10, TimeUnit.SECONDS))
            assertEquals(1, calls.get())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `downloads for different files run at the same time`() {
        val calls = AtomicInteger(0)
        val started = CountDownLatch(2)
        val release = CountDownLatch(1)
        val coordinator = coordinator(calls, started, release)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val first = pool.submit { coordinator.download(7, 32, 0, 512, 30) }
            val second = pool.submit { coordinator.download(8, 32, 0, 512, 30) }
            assertTrue(started.await(10, TimeUnit.SECONDS))
            assertEquals(2, calls.get())
            release.countDown()
            assertTrue(first.get(10, TimeUnit.SECONDS) is DownloadCoordinator.Outcome.Own)
            assertTrue(second.get(10, TimeUnit.SECONDS) is DownloadCoordinator.Outcome.Own)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `a download after the previous one finished starts its own`() {
        val calls = AtomicInteger(0)
        val coordinator = coordinator(calls)
        assertTrue(coordinator.download(7, 32, 0, 512, 30) is DownloadCoordinator.Outcome.Own)
        assertTrue(coordinator.download(7, 32, 512, 512, 30) is DownloadCoordinator.Outcome.Own)
        assertEquals(2, calls.get())
    }

    @Test
    fun `a waiter gets Shared even when the in-flight download fails`() {
        val calls = AtomicInteger(0)
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val coordinator = coordinator(calls, started, release, IOException("download failed: gone"))
        val pool = Executors.newFixedThreadPool(2)
        try {
            val first = pool.submit { coordinator.download(7, 32, 0, 512, 30) }
            assertTrue(started.await(10, TimeUnit.SECONDS))
            val second = pool.submit { coordinator.download(7, 32, 512, 512, 30) }
            Thread.sleep(300)
            release.countDown()
            try {
                first.get(10, TimeUnit.SECONDS)
                fail("the issuer must see its own download fail")
            } catch (e: Exception) {
                assertTrue(e.cause is IOException)
            }
            assertEquals(DownloadCoordinator.Outcome.Shared, second.get(10, TimeUnit.SECONDS))
            assertEquals(1, calls.get())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `a failed download does not poison the next one for the same file`() {
        val calls = AtomicInteger(0)
        val failNext = AtomicBoolean(true)
        val coordinator = DownloadCoordinator { _, _, _, _ ->
            calls.incrementAndGet()
            if (failNext.getAndSet(false)) throw IOException("download failed: gone")
            TdApi.Ok()
        }
        try {
            coordinator.download(7, 32, 0, 512, 30)
            fail("the first download must throw")
        } catch (_: IOException) {
            // expected
        }
        assertEquals(1, calls.get())
        assertTrue(coordinator.download(7, 32, 0, 512, 30) is DownloadCoordinator.Outcome.Own)
        assertEquals(2, calls.get())
    }
}
