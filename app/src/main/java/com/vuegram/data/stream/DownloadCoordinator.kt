package com.vuegram.data.stream

import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.drinkless.tdlib.TdApi

/**
 * Serializes TDLib downloads per file.
 *
 * TDLib cancels an in-flight DownloadFile when a second DownloadFile for the same file
 * starts ("Canceled by another downloadFile request"), so a player read and a prefetch
 * for the same video used to kill each other's download: the server then answered 206
 * with an empty body, and the player buffered forever with nothing to play. Every
 * DownloadFile for streamed video goes through here: at most one is in flight per
 * file, and a second caller for the same file waits for the one already running
 * instead of starting a competing download. The wait holds no lock, and the download
 * itself runs outside the map lock, so a waiter can never deadlock the issuer.
 */
class DownloadCoordinator(
    /**
     * Test-only hook: called when a call joins an in-flight download as a waiter,
     * right after it has registered and before it starts waiting. Null in
     * production, where the coordinator's behaviour is unchanged. It is the first
     * parameter so the trailing lambda at the production call site still binds
     * to [download].
     */
    private val onWaiterRegistered: ((fileId: Int) -> Unit)? = null,
    /** Issues one DownloadFile and blocks until it finishes; returns its result. */
    private val download: (fileId: Int, priority: Int, offset: Long, limit: Long) -> TdApi.Object?
) {
    /** What a [download] call got back: its own download, or another caller's. */
    sealed interface Outcome {
        /** This call's own download finished; holds its result. */
        data class Own(val result: TdApi.Object?) : Outcome
        /**
         * Another download for the same file finished first. The caller's range was
         * not downloaded by it — the caller checks the disk (ReadFilePart) and, if
         * its bytes are not there yet, calls [download] again to become the issuer.
         */
        object Shared : Outcome
    }

    private val lock = Any()
    /** Files with a download in flight, by local file id. Guarded by [lock]. */
    private val inFlight = HashMap<Int, Flight>()

    private class Flight {
        val done = CountDownLatch(1)
        @Volatile var result: TdApi.Object? = null
        @Volatile var failure: IOException? = null
    }

    /**
     * Downloads [limit] bytes at [offset] for [fileId], or waits for a download for
     * the same file that is already running. Returns [Outcome.Own] with the download
     * result when this call issued it, [Outcome.Shared] when it waited for another
     * caller's download. Throws when the wait times out, or when this call's own
     * download throws; a waiter's outcome is Shared even when the download it
     * waited for failed — the caller checks the disk and retries if its bytes
     * are not there.
     */
    fun download(fileId: Int, priority: Int, offset: Long, limit: Long, timeoutSeconds: Long): Outcome {
        val flight: Flight
        val mine: Boolean
        synchronized(lock) {
            val existing = inFlight[fileId]
            if (existing != null) {
                flight = existing
                mine = false
            } else {
                flight = Flight()
                inFlight[fileId] = flight
                mine = true
            }
        }
        if (!mine) {
            onWaiterRegistered?.invoke(fileId)
            if (!flight.done.await(timeoutSeconds, TimeUnit.SECONDS)) {
                throw IOException("TDLib did not answer in time")
            }
            return Outcome.Shared
        }
        try {
            flight.result = download(fileId, priority, offset, limit)
        } catch (e: IOException) {
            flight.failure = e
        } catch (e: Exception) {
            flight.failure = IOException("download failed: ${e.message}", e)
        } finally {
            synchronized(lock) { inFlight.remove(fileId) }
            flight.done.countDown()
        }
        flight.failure?.let { throw it }
        return Outcome.Own(flight.result)
    }
}
