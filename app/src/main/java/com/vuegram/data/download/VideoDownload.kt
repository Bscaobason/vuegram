package com.vuegram.data.download

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Log
import androidx.annotation.RequiresApi
import com.vuegram.core.tdlib.client.TdLibClient
import com.vuegram.domain.model.MediaItem
import org.drinkless.tdlib.TdApi
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Downloads one video for offline viewing and saves a copy where the viewer can find it again:
 * Downloads/VueGram on Android 10 and newer, the app's own Downloads folder below that.
 *
 * The copy is the viewer's file and is never deleted by VueGram. The file TDLib itself downloaded
 * stays in TDLib's cache and still goes with the next stream or the next start, as before; only
 * the exported copy survives. One download at a time: a TV remote has no good way to manage a queue,
 * and a second full-file download would fight the stream for bandwidth.
 *
 * Progress and results arrive on the main thread, so a screen can update a dialog directly.
 */
object VideoDownload {
    private const val TAG = "VideoDownload"
    private const val POLL_MS = 400L
    private const val PRIORITY = 32
    private const val COPY_BUFFER = 1024 * 1024

    private val io = Executors.newSingleThreadExecutor { task ->
        Thread(task, "video-download").apply { isDaemon = true }
    }
    private val main by lazy { Handler(Looper.getMainLooper()) }

    @Volatile private var currentFileId = 0
    @Volatile private var cancelled = false

    /** What is downloading now, for a screen recreated mid-download (a fold, or Android ending the activity): the
     * download itself runs on [io] and survives, so the screen can show its progress again instead of losing it. */
    data class Current(val title: String, val fileId: Int, val downloadedBytes: Long, val totalBytes: Long)

    /** How the last download ended; a recreated screen shows the outcome when the download it re-attached to ends. */
    sealed interface Result {
        data class Done(val name: String, val location: String) : Result
        data class Failed(val message: String) : Result
    }

    @Volatile var current: Current? = null
        private set
    @Volatile var lastResult: Result? = null
        private set

    /** True while a download is running; the menu offers nothing else until it finishes. */
    val isDownloading: Boolean get() = currentFileId != 0

    /**
     * Downloads [item]'s whole file, then exports it. [onProgress] gets downloaded and total bytes
     * (total 0 while Telegram has not said the size yet); [onDone] gets the file's name and where it
     * was saved; [onError] gets the failure in plain words. A file already fully in TDLib's cache
     * skips the download and is exported at once.
     */
    fun download(
        context: Context,
        item: MediaItem,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit,
        onDone: (fileName: String, location: String) -> Unit,
        onError: (message: String) -> Unit
    ) {
        val fileId = item.fileId
        if (fileId == null || fileId == 0) {
            onError("This video has no file to download.")
            return
        }
        if (isDownloading) {
            onError("Another download is already running.")
            return
        }
        val app = context.applicationContext
        // Set before queueing, so a second call in the same moment sees it and is refused.
        currentFileId = fileId
        cancelled = false
        lastResult = null
        current = Current(item.title, fileId, 0, item.fileSizeBytes)
        io.execute {
            try {
                var total = item.fileSizeBytes
                var file = getFile(fileId) ?: throw IOException("Telegram could not say what this file is.")
                total = file.size.takeIf { it > 0 } ?: file.expectedSize.takeIf { it > 0 } ?: total
                var local = file.local
                if (local == null || !local.isDownloadingCompleted) {
                    // Asynchronous: the reply only starts the download; the loop below watches it.
                    call(TdApi.DownloadFile(fileId, PRIORITY, 0, 0, false), 30)
                    while (true) {
                        if (cancelled) throw IOException("Download cancelled.")
                        Thread.sleep(POLL_MS)
                        file = getFile(fileId) ?: throw IOException("Telegram stopped answering about this file.")
                        total = file.size.takeIf { it > 0 } ?: file.expectedSize.takeIf { it > 0 } ?: total
                        local = file.local ?: throw IOException("Telegram stopped answering about this file.")
                        val downloaded = local.downloadedSize
                        current = Current(item.title, fileId, downloaded, total)
                        main.post { onProgress(downloaded, total) }
                        if (local.isDownloadingCompleted) break
                        if (!local.isDownloadingActive) throw IOException("The download stopped before it finished.")
                    }
                } else {
                    current = Current(item.title, fileId, total, total)
                    main.post { onProgress(total, total) }
                }
                val path = local?.path?.takeIf { it.isNotBlank() }
                    ?: throw IOException("The downloaded file has nowhere to copy from.")
                val source = File(path)
                if (!source.exists() || source.length() <= 0) throw IOException("The downloaded file is empty.")
                if (total > 0 && source.length() < total) throw IOException("The downloaded file is incomplete.")
                val name = fileNameFor(item.title, item.messageId)
                val exported = export(app, source, name)
                lastResult = Result.Done(exported.first, exported.second)
                val location = exported.second
                main.post { onDone(name, location) }
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                lastResult = Result.Failed("Download cancelled.")
                main.post { onError("Download cancelled.") }
            } catch (e: Exception) {
                Log.w(TAG, "download $fileId failed", e)
                val message = e.message?.takeIf { it.isNotBlank() } ?: "The download failed."
                lastResult = Result.Failed(message)
                main.post { onError(message) }
            } finally {
                current = null
                currentFileId = 0
                cancelled = false
            }
        }
    }

    /** Stops the running download, if any; its partial copy is discarded by [download]'s caller. */
    fun cancel() {
        cancelled = true
        val fileId = currentFileId
        if (fileId != 0) TdLibClient.client.send(TdApi.CancelDownloadFile(fileId, false)) { }
    }

    /**
     * The exported file's name: the video's title made safe for a file name, the message id so two
     * videos with the same title never collide, and .mp4 (the container the stream already serves as).
     * The original file name is not kept: [MediaItem] does not carry it.
     */
    internal fun fileNameFor(title: String, messageId: Long): String {
        var base = title.trim()
            .replace(Regex("[^\\p{L}\\p{N}._-]+"), "_")
            .replace(Regex("_+"), "_")
            .trim('_', '.', ' ')
        if (base.lowercase().endsWith(".mp4")) base = base.dropLast(4).trimEnd('_', '.', ' ')
        if (base.length > 80) base = base.take(80).trimEnd('_', '.', ' ')
        if (base.isEmpty()) base = "video"
        return "${base}_$messageId.mp4"
    }

    /** Copies [source] out of TDLib's cache; returns the name and a location the viewer can find. */
    private fun export(context: Context, source: File, displayName: String): Pair<String, String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            exportViaMediaStore(context, source, displayName)
        } else {
            exportViaExternalFiles(context, source, displayName)
        }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun exportViaMediaStore(context: Context, source: File, displayName: String): Pair<String, String> {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/VueGram TV")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("The TV would not create the downloaded file.")
        try {
            val copied = resolver.openOutputStream(uri)?.use { out ->
                FileInputStream(source).use { input -> copy(input, out) }
            } ?: throw IOException("The downloaded file could not be written.")
            if (copied != source.length()) throw IOException("The downloaded file is incomplete.")
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
        return displayName to "Downloads/VueGram TV/$displayName"
    }

    private fun exportViaExternalFiles(context: Context, source: File, displayName: String): Pair<String, String> {
        val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "VueGram TV")
            .also { if (!it.mkdirs() && !it.isDirectory) throw IOException("The TV would not create the download folder.") }
        val dest = File(dir, displayName)
        try {
            val copied = FileOutputStream(dest).use { out ->
                FileInputStream(source).use { input -> copy(input, out) }
            }
            if (copied != source.length()) throw IOException("The downloaded file is incomplete.")
        } catch (e: Exception) {
            dest.delete()
            throw e
        }
        return displayName to dest.absolutePath
    }

    private fun copy(input: InputStream, out: OutputStream): Long {
        val buffer = ByteArray(COPY_BUFFER)
        var total = 0L
        while (true) {
            if (cancelled) throw IOException("Download cancelled.")
            val read = input.read(buffer)
            if (read < 0) return total
            out.write(buffer, 0, read)
            total += read
        }
    }

    private fun getFile(fileId: Int): TdApi.File? =
        call(TdApi.GetFile(fileId), 30) as? TdApi.File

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
}
