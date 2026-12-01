package com.vuegram.data.stream

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.vuegram.core.tdlib.client.TdLibClient
import com.vuegram.data.diagnostics.EventLog
import com.vuegram.data.settings.AppSettings
import org.drinkless.tdlib.TdApi
import java.io.BufferedOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Streams a Telegram video straight from TDLib to a local player (mpv) over http://127.0.0.1, without a bot.
 *
 * TDLib can only download to disk, so the parts that are played land in its files directory. Only one video is
 * streamed at a time, and its file is deleted when the next one starts, when the player hands back to VueGram, and
 * (with every cached video) when VueGram opens. The server listens on 127.0.0.1 only, and each video gets a new
 * random token, so other devices can't reach it and other apps can't guess the URL.
 */
object TdStreamServer {
    private const val TAG = "TdStream"
    /**
     * One chunk is one DownloadFile + ReadFilePart round trip, so a bigger chunk means far fewer trips
     * for the same video: 2 MB instead of 512 KB. Still small enough that a seek does not wait on a
     * huge chunk it will throw away.
     */
    private const val CHUNK = 2L * 1024 * 1024
    /**
     * The first chunk of a stream is small: on a slow connection a full 2 MB chunk takes longer to
     * download than the player's read timeout, so the player gives up before a single frame arrives.
     * 512 KB arrives in a few seconds even at ~150 KB/s, and the rest stay at 2 MB.
     */
    private const val FIRST_CHUNK = 512L * 1024
    private const val DOWNLOAD_TIMEOUT_S = 120L
    /** How long the loopback probe in [start] may wait: a local connect that hangs is already broken. */
    private const val PROBE_TIMEOUT_MS = 1_000
    private const val PRIORITY = 32
    /** How much of the next video is warmed up in TDLib's cache while the current one plays. */
    private const val PREFETCH_BYTES = 8L * 1024 * 1024
    /** Below the stream's own priority, so warming the next video never starves the one playing. */
    private const val PREFETCH_PRIORITY = 16
    /**
     * With Faster streaming on, the video playing is downloaded ahead of the playhead this far, so a slow
     * connection does not stall playback: 8 chunks (16 MB). The one-chunk warm below it stays unconditional.
     */
    internal const val LOOKAHEAD_CHUNKS = 8
    internal val LOOKAHEAD_BYTES = LOOKAHEAD_CHUNKS * CHUNK
    /** Background prefetch stops while the disk has less than this usable: never fill a small TV. */
    internal const val MIN_FREE_BYTES = 500L * 1024 * 1024
    /** A player needs one or two connections at a time; anything beyond this is turned away. */
    private const val MAX_CONNECTIONS = 6
    /** How long a stream request waits for TDLib to be connected before giving up and failing fast. */
    private const val CONNECTION_WAIT_MS = 5_000L
    private const val HEADER_DEADLINE_MS = 5_000L
    /** Closes connections whose request hasn't arrived in time (see [serve]). */
    private val deadlines = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "stream-deadlines").apply { isDaemon = true }
    }
    /** How long a connection may take to send its request headers, and to accept the next part. */
    private const val SOCKET_TIMEOUT_MS = 15_000
    private const val MAX_HEADER_LINES = 50
    private const val MAX_LINE = 8192
    /** Waits before retrying an empty read, by attempt: ~2.5 s of patience in all. */
    private val READ_BACKOFF_MS = longArrayOf(300L, 700L, 1_500L)

    private var server: ServerSocket? = null
    private val readLock = Any()
    /**
     * One DownloadFile in flight per file, for streamed video: a player read and a
     * prefetch for the same video share the running download instead of starting a
     * competing one (TDLib cancels the earlier download when a second one starts,
     * 1.4.2). Every DownloadFile below goes through it — none may bypass it.
     */
    private val downloadCoordinator = DownloadCoordinator { fileId, priority, offset, limit ->
        call(TdApi.DownloadFile(fileId, priority, offset, limit, true), DOWNLOAD_TIMEOUT_S)
    }
    @Volatile private var cacheCleared = false

    /** Connection threads: a few, reused, with no queue; a connection that finds them all busy is closed. */
    private val pool = ThreadPoolExecutor(
        0, MAX_CONNECTIONS, 30, TimeUnit.SECONDS, SynchronousQueue()
    ) { runnable -> Thread(runnable, "td-stream-conn-${connectionNumber.incrementAndGet()}").apply { isDaemon = true } }
    private val connectionNumber = AtomicInteger()
    /** One thread for warming up bytes the player has not asked for yet; never on the serving path. */
    private val prefetchPool = Executors.newSingleThreadExecutor { task ->
        Thread(task, "td-stream-prefetch").apply { isDaemon = true }
    }
    /**
     * One thread for the loopback probe in [start]: a socket connect on the calling thread crashes
     * the app when that thread is the main thread (NetworkOnMainThreadException), and start() is
     * called from a tap. Kept apart from the prefetch thread so a slow download never delays it.
     */
    private val probePool = Executors.newSingleThreadExecutor { task ->
        Thread(task, "td-stream-probe").apply { isDaemon = true }
    }

    @Volatile private var currentFileId = 0
    @Volatile private var currentToken = ""
    /** The Content-Type of the stream playing, from [mimeFor]; the player picks its extractor from it. */
    @Volatile private var currentMimeType = "video/mp4"

    /** Content-Type by container extension, for [mimeFor]. */
    private val STREAM_MIME = mapOf(
        "mkv" to "video/x-matroska",
        "mp4" to "video/mp4",
        "m4v" to "video/mp4",
        "webm" to "video/webm",
        "mov" to "video/quicktime",
        "avi" to "video/x-msvideo"
    )

    /**
     * The Content-Type for a streamed file, from its name: ExoPlayer picks its extractor from it, so an MKV
     * served as video/mp4 cannot be parsed. The name is the display title, which may carry a suffix after the
     * extension ("…mkv_420080…"), so the extension is searched for, not assumed to end the string; anything
     * without a known extension is served as MP4, as before.
     */
    fun mimeFor(name: String): String {
        val extensions = Regex("(?i)\\.([a-z0-9]+)").findAll(name).map { it.groupValues[1].lowercase() }
        return extensions.lastOrNull { it in STREAM_MIME }?.let { STREAM_MIME.getValue(it) } ?: "video/mp4"
    }

    /** Where the player has got to in the video playing (end of the last part served). */
    @Volatile private var lastServedOffset = 0L
    /** The app's files dir, for the free-space gate (usable space is per partition, as TDLib's cache). */
    @Volatile private var storageDir: File? = null

    /** Returns the URL the player opens for [fileId]; the previous video's file is deleted first.
     * [height] is the video's height in pixels (0 when unknown), recorded with the stream start.
     * [mimeType] is the stream's Content-Type, from [mimeFor]. */
    @Synchronized
    fun start(context: Context, fileId: Int, height: Int = 0, mimeType: String = "video/mp4"): String {
        val socket = server ?: ServerSocket(0, 8, InetAddress.getByName("127.0.0.1")).also {
            server = it
            thread(name = "td-stream-accept", isDaemon = true) { acceptLoop(it) }
        }
        val previous = currentFileId
        deletePreviousIfDifferent(previous, fileId)
        currentFileId = fileId
        currentToken = UUID.randomUUID().toString()
        currentMimeType = mimeType
        lastServedOffset = 0L
        storageDir = context.filesDir
        // The player connects to this socket over plain HTTP. If the device itself blocks the
        // loopback connection (a proxy, a VPN, a locked-down profile), the player fails at once
        // (2001 at 0ms) and nothing in the player can say why — so prove the socket is reachable
        // from this process, with a plain socket, and record the answer for Send log. A
        // bogus token gets a 404, which is the proof: the server answered.
        //
        // The probe runs off the calling thread: start() is called from a tap on the main
        // thread, and a socket connect there crashes the app (NetworkOnMainThreadException —
        // 1.3.3 did exactly that). The result lands in Send log a moment after playback starts
        // instead of before it. The probe must never be able to break playback again, so a
        // failure of any kind is recorded as a probe failure, never thrown.
        val port = socket.localPort
        // The attempt itself, on record before anything can fail silently: which file, and whether
        // Telegram was connected when it started. A player that closes without ever playing used
        // to leave a log that did not even say which video was tapped.
        StreamDiagnostics.record(
            "stream started file=$fileId; height=$height; TDLib=${TdLibClient.connection}; fastStreaming=${AppSettings.fastStreaming}"
        )
        EventLog.event("stream started file=$fileId; height=$height; TDLib=${TdLibClient.connection}; fastStreaming=${AppSettings.fastStreaming}")
        // A trace that start() ran, written before the async probe: if the app dies in the moments
        // after start(), the log still shows the stream was started and the probe never answered.
        StreamDiagnostics.recordProbe("port=$port probe=pending")
        try {
            probePool.execute { StreamDiagnostics.recordProbe("port=$port probe=${probe(port)}") }
        } catch (e: Exception) {
            StreamDiagnostics.recordProbe("port=$port probe=FAIL ${e.javaClass.simpleName}: ${e.message}")
        }
        // The keep-alive service is NOT started here: it runs only while an external player has
        // the screen, and Player.play starts it at tap time for an external route, before the
        // player setup — starting it here, for every playback including the built-in player,
        // crashed the slow TV (its onCreate waited behind player setup and missed its
        // startForeground window, 1.3.9). release() still stops it when the player closes.
        return "http://127.0.0.1:${socket.localPort}/stream/$currentToken"
    }

    /**
     * A plain-socket HEAD against our own server: it answers 404 to a bogus token, which proves the
     * socket is listening and reachable from this process. Returns "ok" or the failure in plain words.
     * Only ever called off the main thread (from the probe thread in [start]): a socket connect on
     * the main thread throws NetworkOnMainThreadException and would crash the app.
     */
    private fun probe(port: Int): String {
        return try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress("127.0.0.1", port), PROBE_TIMEOUT_MS)
                socket.soTimeout = PROBE_TIMEOUT_MS
                socket.getOutputStream().write(
                    "HEAD /stream/probe HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n"
                        .toByteArray(Charsets.US_ASCII)
                )
                val firstLine = socket.getInputStream().bufferedReader(Charsets.US_ASCII).readLine()
                if (firstLine?.startsWith("HTTP/1.1 404") == true) "ok" else "unexpected reply: $firstLine"
            }
        } catch (e: Exception) {
            // Any failure, including NetworkOnMainThreadException if this ever ran on the main
            // thread again, is a probe result, never a crash: the caller records it and plays on.
            "FAIL ${e.javaClass.simpleName}: ${e.message}"
        }
    }

    /** The player is gone: stop serving and delete what was downloaded. */
    @Synchronized
    fun release(context: Context, onlyFor: String? = null) {
        // [onlyFor]: a player closing late releases the stream only if it is still the one it played, not the next.
        if (onlyFor != null && (currentToken.isEmpty() || !onlyFor.endsWith("/stream/$currentToken"))) return
        val fileId = currentFileId
        currentFileId = 0
        currentToken = ""
        lastServedOffset = 0L
        StreamKeepAliveService.stop(context)
        if (fileId != 0) deleteFile(fileId)
    }

    /**
     * Warms up the first [PREFETCH_BYTES] of the next video in TDLib's cache, on the prefetch thread, so
     * starting it does not wait on the first bytes. A no-op for the video already playing (its own chunks
     * are warmed by [readPart] instead), for a null id, and once that video has become current. The warmed
     * bytes are still TDLib's cache, not storage: they go with the next [start] / [release], as before.
     */
    fun prefetchFirst(fileId: Int?) {
        if (fileId == null || fileId == 0 || fileId == currentFileId) return
        prefetchPool.execute {
            if (fileId == currentFileId) return@execute
            try {
                downloadCoordinator.download(fileId, PREFETCH_PRIORITY, 0, PREFETCH_BYTES, DOWNLOAD_TIMEOUT_S)
            } catch (e: Exception) {
                Log.d(TAG, "prefetch $fileId failed: ${e.message}")
            }
        }
    }

    /**
     * Warms up the chunk after the one just served, so the player rarely waits on a download. With Faster
     * streaming on, the warm chains on: each warmed chunk queues the next one, up to [LOOKAHEAD_BYTES] ahead
     * of the playhead, so the video playing is downloaded progressively into TDLib's cache while it plays.
     * The chain stops when the video is released, the player seeks (a fresh read starts a new chain), the
     * disk runs low, or the window is full. The warmed bytes are still TDLib's cache, not storage: they go
     * with the next [start] / [release], as before.
     */
    private fun prefetchChunk(fileId: Int, offset: Long) {
        if (fileId == 0 || fileId != currentFileId) return
        prefetchPool.execute {
            if (fileId != currentFileId) return@execute
            try {
                downloadCoordinator.download(fileId, PRIORITY, offset, CHUNK, DOWNLOAD_TIMEOUT_S)
            } catch (e: Exception) {
                Log.d(TAG, "prefetch chunk $fileId@$offset failed: ${e.message}")
                return@execute
            }
            if (AppSettings.fastStreaming) chainPrefetch(fileId, offset + CHUNK)
        }
    }

    /** Queues the next chunk of the chain, unless the window is full or the disk is low. */
    private fun chainPrefetch(fileId: Int, nextOffset: Long) {
        if (fileId != currentFileId) return
        val served = lastServedOffset
        // The player sought ahead of this chain: stop it; a read at the new position starts a fresh one.
        if (nextOffset < served) return
        val free = storageDir?.usableSpace ?: Long.MAX_VALUE
        if (!shouldPrefetchAhead(free, nextOffset - served)) return
        prefetchChunk(fileId, nextOffset)
    }

    /** True while there is room to download [aheadBytes] further ahead of playback. */
    internal fun shouldPrefetchAhead(freeBytes: Long, aheadBytes: Long): Boolean =
        freeBytes >= MIN_FREE_BYTES && aheadBytes < LOOKAHEAD_BYTES

    /**
     * Deletes every cached video, document and animation, once per process: at the first start, and also when
     * Android brings VueGram back after killing it in the background. Thumbnails and photos stay (TDLib's storage
     * optimizer trims those).
     */
    fun clearVideoCacheOnce() {
        if (cacheCleared) return
        cacheCleared = true
        clearVideoCache()
    }

    private fun clearVideoCache() {
        val types = arrayOf<TdApi.FileType>(
            TdApi.FileTypeVideo(), TdApi.FileTypeDocument(), TdApi.FileTypeVideoNote(), TdApi.FileTypeAnimation()
        )
        TdLibClient.client.send(TdApi.OptimizeStorage(0, 0, 0, 0, types, null, null, false, 0)) { result ->
            if (result is TdApi.Error) Log.w(TAG, "clearing cached videos failed: ${result.message}")
        }
    }

    private fun deleteFile(fileId: Int) {
        TdLibClient.client.send(TdApi.CancelDownloadFile(fileId, false)) { }
        TdLibClient.client.send(TdApi.DeleteFile(fileId)) { result ->
            if (result is TdApi.Error) Log.w(TAG, "delete $fileId failed: ${result.message}")
        }
    }

    /**
     * Deletes the previous stream's file, unless it is the same Telegram file as the new one.
     * TDLib hands out a new local id for the same remote file when a message is re-fetched (or the
     * process restarts), so comparing local ids alone wipes a download that was already underway
     * and the new stream starts from nothing — the tail is never ready. The check runs off the
     * calling thread: the delete itself is fire-and-forget, and a lookup must never stall a tap.
     * A lookup that fails keeps the old behaviour (delete): streams are not storage. A file that
     * has become current again in the meantime is never deleted.
     */
    private fun deletePreviousIfDifferent(previous: Int, fileId: Int) {
        if (previous == 0 || previous == fileId) return
        prefetchPool.execute {
            try {
                val previousFile = call(TdApi.GetFile(previous), 30) as? TdApi.File
                val nextFile = call(TdApi.GetFile(fileId), 30) as? TdApi.File
                if (previous == currentFileId) return@execute
                if (isSameRemoteFile(previousFile, nextFile)) {
                    // Same remote file under a new local id: keep the bytes already downloaded.
                    EventLog.event("stream kept previous download; file=$previous same remote file as $fileId")
                    return@execute
                }
                deleteFile(previous)
            } catch (e: Exception) {
                Log.d(TAG, "remote-id lookup failed, deleting previous file $previous: ${e.message}")
                deleteFile(previous)
            }
        }
    }

    /**
     * True when [previous] and [next] are the same Telegram file under different local ids. The
     * remote id is the primary key; the unique id is the persistent fallback — TDLib notes a file
     * can carry several valid remote ids, while the unique id stays the same for the same file.
     * An empty or unknown id on either side is never a match: two unknowns are not the same file.
     */
    internal fun isSameRemoteFile(previous: TdApi.File?, next: TdApi.File?): Boolean {
        val previousRemote = previous?.remote ?: return false
        val nextRemote = next?.remote ?: return false
        val remoteMatch = previousRemote.id.isNotBlank() && previousRemote.id == nextRemote.id
        val uniqueMatch = previousRemote.uniqueId.isNotBlank() && previousRemote.uniqueId == nextRemote.uniqueId
        return remoteMatch || uniqueMatch
    }

    private fun acceptLoop(socket: ServerSocket) {
        var failures = 0
        while (!socket.isClosed) {
            val client = try {
                socket.accept().also { failures = 0 }
            } catch (e: IOException) {
                // Back off instead of spinning when accept keeps failing (for example, out of file descriptors).
                Log.w(TAG, "accept failed", e)
                Thread.sleep((100L shl minOf(++failures, 6)).coerceAtMost(5_000L))
                continue
            }
            try {
                pool.execute { serve(client) }
            } catch (e: RejectedExecutionException) {
                Log.w(TAG, "too many stream connections; closing one")
                try { client.close() } catch (_: IOException) { }
            }
        }
    }

    /** Never lets anything a connection does (or a client resetting it) escape: an uncaught error would end VueGram. */
    private fun serve(client: Socket) {
        // The request and its headers must arrive within a few seconds of connecting (the video itself may take as
        // long as it takes): another app dripping bytes can't hold the few connections the player needs.
        val headerDeadline = deadlines.schedule({ closeQuietly(client) }, HEADER_DEADLINE_MS, TimeUnit.MILLISECONDS)
        try {
            client.use {
                it.soTimeout = SOCKET_TIMEOUT_MS
                handle(it) { headerDeadline.cancel(false) }
            }
        } catch (e: Exception) {
            Log.d(TAG, "stream connection ended: ${e.javaClass.simpleName}: ${e.message}")
        } finally {
            headerDeadline.cancel(false)
        }
    }

    private fun closeQuietly(socket: Socket) {
        try { socket.close() } catch (_: IOException) { }
    }

    private fun handle(socket: Socket, headersRead: () -> Unit) {
        // When this request arrived: the first body byte waits on Telegram (connection, GetFile,
        // the first download), so the latency the player feels is measured from here, not from
        // the serving loop below.
        val requestStartMs = SystemClock.elapsedRealtime()
        val input = socket.getInputStream()
        val requestLine = readLine(input) ?: return
        // A request for anything but this stream ends here, before its headers.
        if (!requestLine.startsWith("GET /stream/") && !requestLine.startsWith("HEAD /stream/")) return
        var range: String? = null
        var userAgent: String? = null
        var lines = 0
        while (true) {
            val header = readLine(input) ?: return
            if (header.isEmpty()) break
            if (++lines > MAX_HEADER_LINES) return
            if (header.startsWith("Range:", ignoreCase = true)) range = header.substringAfter(':').trim()
            if (header.startsWith("User-Agent:", ignoreCase = true)) userAgent = header.substringAfter(':').trim()
        }
        headersRead()
        val parts = requestLine.split(' ')
        val method = parts.getOrNull(0).orEmpty()
        val token = parts.getOrNull(1).orEmpty().removePrefix("/stream/")
        val out = BufferedOutputStream(socket.getOutputStream(), 64 * 1024)
        // One line per request in the event log, so Send log shows which player asked and what it got.
        val ua = userAgent?.takeIf { it.isNotBlank() } ?: "-"
        val elapsedMs: () -> Long = { SystemClock.elapsedRealtime() - requestStartMs }

        val fileId = currentFileId
        // Constant-time comparison: another app on the TV must not be able to guess the token byte by byte.
        val tokenOk = MessageDigest.isEqual(token.toByteArray(), currentToken.toByteArray()) && currentToken.isNotEmpty()
        if (fileId == 0 || !tokenOk || (method != "GET" && method != "HEAD")) {
            out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
            out.flush()
            EventLog.event("stream file=$fileId status=404 ua=$ua; lived=${elapsedMs()}ms")
            return
        }
        // Telegram unreachable: wait a moment for TDLib to reconnect, then fail fast (503) instead of stalling
        // the player past its own timeout on every range it asks for.
        if (!awaitConnection(CONNECTION_WAIT_MS)) {
            StreamDiagnostics.record("TdStreamServer 503: Telegram not connected (TDLib=${TdLibClient.connection}) after ${CONNECTION_WAIT_MS}ms")
            out.write("HTTP/1.1 503 Service Unavailable\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
            out.flush()
            EventLog.event("stream file=$fileId status=503 ua=$ua; lived=${elapsedMs()}ms")
            return
        }
        val file = call(TdApi.GetFile(fileId), 30) as? TdApi.File
        val size = file?.let { if (it.size > 0) it.size else it.expectedSize } ?: 0L
        if (size <= 0L) {
            StreamDiagnostics.record("TdStreamServer 500: no size for file $fileId")
            out.write("HTTP/1.1 500 Internal Server Error\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
            out.flush()
            EventLog.event("stream file=$fileId status=500 ua=$ua; lived=${elapsedMs()}ms")
            return
        }

        var start = 0L
        var end = size - 1
        val bytes = range?.removePrefix("bytes=")?.split('-')
        if (bytes != null && bytes.size == 2) {
            if (bytes[0].isNotBlank()) {
                start = bytes[0].trim().toLongOrNull() ?: 0L
                bytes[1].trim().toLongOrNull()?.let { end = minOf(it, size - 1) }
            } else {
                // "bytes=-N": the last N bytes
                start = maxOf(0L, size - (bytes[1].trim().toLongOrNull() ?: 0L))
            }
        }
        if (start >= size || start > end) {
            out.write("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */$size\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
            out.flush()
            EventLog.event("stream file=$fileId range=$start-$end status=416 ua=$ua; lived=${elapsedMs()}ms")
            return
        }

        val status = if (range != null) 206 else 200
        val header = StringBuilder()
        header.append(if (range != null) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
        header.append("Content-Type: $currentMimeType\r\n")
        header.append("Accept-Ranges: bytes\r\n")
        header.append("Content-Length: ${end - start + 1}\r\n")
        if (range != null) header.append("Content-Range: bytes $start-$end/$size\r\n")
        header.append("Connection: close\r\n\r\n")
        if (method == "HEAD") {
            out.write(header.toString().toByteArray())
            out.flush()
            EventLog.event("stream file=$fileId range=$start-$end served=0B (HEAD); status=$status ua=$ua; lived=${elapsedMs()}ms")
            return
        }

        // The first part is read before the headers go out: a first read that fails
        // must not leave the player with a 206 and an empty body — it buffers forever
        // with nothing to play and no player error. A failure here answers 503
        // instead, which the player retries; with the download coordinator the retry
        // finds the bytes instead of cancelling the download that has them.
        val firstData: ByteArray
        try {
            firstData = readPart(fileId, start, minOf(FIRST_CHUNK, end - start + 1))
        } catch (e: IOException) {
            out.write("HTTP/1.1 503 Service Unavailable\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
            out.flush()
            EventLog.event("stream file=$fileId range=$start-$end served=0B before headers; status=503 ua=$ua; lived=${elapsedMs()}ms; reason=${e.message}")
            return
        }
        if (firstData.isEmpty()) {
            // readPart never returns empty; defensive, same 503 as a failed first read.
            out.write("HTTP/1.1 503 Service Unavailable\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
            out.flush()
            EventLog.event("stream file=$fileId range=$start-$end served=0B before headers; status=503 ua=$ua; lived=${elapsedMs()}ms; reason=empty first part")
            return
        }
        out.write(header.toString().toByteArray())

        // What the player actually got on this connection, for Send log: how long the first body
        // byte took, and how many bytes followed. Headers with no body bytes at all are the player
        // buffering forever with nothing to play — a close that leaves no player error. When that
        // happens, the reason the read failed goes on the line too: the exception itself only
        // reached logcat, which is unreadable on this device.
        var bytesServed = 0L
        var firstByteMs: Long? = null
        var readError: String? = null
        var pos = start
        try {
            firstByteMs = SystemClock.elapsedRealtime() - requestStartMs
            out.write(firstData)
            pos += firstData.size
            bytesServed += firstData.size
            while (pos <= end && fileId == currentFileId) {
                val data = readPart(fileId, pos, minOf(CHUNK, end - pos + 1))
                if (data.isEmpty()) break
                out.write(data)
                pos += data.size
                bytesServed += data.size
            }
            out.flush()
        } catch (e: IOException) {
            // The player closed this connection, usually to seek; it opens a new one at the new position.
            // The same catch also holds a read that failed, which is the reason a 0-byte line needs.
            readError = e.message
            Log.d(TAG, "stream $fileId stopped at $pos: ${e.message}")
        }
        val livedMs = SystemClock.elapsedRealtime() - requestStartMs
        EventLog.event(
            if (bytesServed == 0L) {
                "stream file=$fileId range=$start-$end served=0B after headers (no body bytes); status=$status ua=$ua; lived=${livedMs}ms; reason=${readError ?: "unknown"}"
            } else {
                "stream file=$fileId range=$start-$end served=${bytesServed}B firstByte=${firstByteMs}ms status=$status ua=$ua; lived=${livedMs}ms"
            }
        )
    }

    /**
     * Downloads [count] bytes at [offset] (if they are not on disk yet) and reads them back. Stops as soon as the
     * video is released, so a player that has gone never makes TDLib download (and keep) parts of a deleted file.
     */
    private fun readPart(fileId: Int, offset: Long, count: Long): ByteArray = synchronized(readLock) {
        // Mid-stream, Telegram dropped: wait briefly for it to come back, then fail fast instead of holding
        // this connection (and the read lock) for the whole download timeout while the player has given up.
        if (!awaitConnection(CONNECTION_WAIT_MS)) throw IOException("Telegram is not connected")
        // The bytes are not on disk yet: TDLib's download can lag the request, and a part asked for a
        // moment too early comes back empty. Three instant retries all failed within milliseconds,
        // so wait briefly between attempts and let the bytes arrive; a download that is really dead
        // still fails after a few seconds, not after a whole download timeout.
        for (attempt in 0..3) {
            if (fileId != currentFileId) throw IOException("the video was released")
            // Through the coordinator: a prefetch for this video may already have a
            // download in flight, and a second DownloadFile would cancel it (and be
            // cancelled by the next prefetch in turn). A Shared outcome means another
            // download for this file finished — the bytes below are checked on disk,
            // and a retry issues our own download if they are not there yet.
            val outcome = downloadCoordinator.download(fileId, PRIORITY, offset, count, DOWNLOAD_TIMEOUT_S)
            if (fileId != currentFileId) throw IOException("the video was released")
            if (outcome is DownloadCoordinator.Outcome.Own && outcome.result is TdApi.Error) {
                throw IOException("download failed: ${outcome.result.message}")
            }
            val part = call(TdApi.ReadFilePart(fileId, offset, count), 30)
            if (part is TdApi.Data && part.data.isNotEmpty()) {
                lastServedOffset = offset + part.data.size
                // Warm the next chunk now, while the player plays this one, instead of waiting
                // for it to ask. Submitting only queues the work; the prefetch thread does it.
                prefetchChunk(fileId, offset + part.data.size)
                return part.data
            }
            val backoff = readBackoffDelay(attempt)
                ?: throw IOException("could not read $count bytes at $offset")
            try {
                Thread.sleep(backoff)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                throw IOException("could not read $count bytes at $offset")
            }
        }
        throw IOException("could not read $count bytes at $offset")
    }

    /** The wait before retrying an empty read, by attempt (0 first); null when out of retries. */
    internal fun readBackoffDelay(attempt: Int): Long? = READ_BACKOFF_MS.getOrNull(attempt)

    private fun call(query: TdApi.Function<*>, timeoutSeconds: Long): TdApi.Object? {
        val latch = CountDownLatch(1)
        var result: TdApi.Object? = null
        TdLibClient.client.send(query) {
            result = it
            latch.countDown()
        }
        if (!latch.await(timeoutSeconds, TimeUnit.SECONDS)) throw IOException("TDLib did not answer in time")
        return result
    }

    /**
     * Waits up to [timeoutMs] for TDLib to be connected (Ready, or Updating — downloads still work there);
     * true when it is. A stream request that waits on Telegram forever stalls the player past its own
     * timeout, so the wait is bounded and the caller fails fast instead.
     */
    private fun awaitConnection(timeoutMs: Long): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (true) {
            when (TdLibClient.connection) {
                TdLibClient.Connection.Ready, TdLibClient.Connection.Updating -> return true
                else -> Unit
            }
            if (SystemClock.uptimeMillis() >= deadline) return false
            try {
                Thread.sleep(250)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return false
            }
        }
    }

    private fun readLine(input: InputStream): String? {
        val line = StringBuilder()
        while (true) {
            val c = input.read()
            if (c == -1) return if (line.isEmpty()) null else line.toString()
            if (c == '\n'.code) return line.toString().trimEnd('\r')
            if (line.length > MAX_LINE) return null
            line.append(c.toChar())
        }
    }
}
