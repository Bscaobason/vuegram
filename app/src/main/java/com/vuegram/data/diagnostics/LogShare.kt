package com.vuegram.data.diagnostics

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import com.vuegram.BuildConfig
import com.vuegram.data.stream.StreamDiagnostics
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The app's log, collected only when the viewer asks for it (Settings › Send log) and sent only where they
 * choose: the file is handed to Android's share sheet, and nothing leaves the device by itself. No analytics,
 * no crash reporting service, no automatic upload — the report stays on the device until the viewer shares it.
 *
 * The report holds the app and Android version, the device model and the time, the saved crash report if there
 * is one, the last stream failure and loopback probe (both kept on disk, so they survive a restart), and this
 * app's own logcat. Logcat from an app needs no permission; Android already restricts the dump to this app's
 * own UID, so no other app's logs can slip in — and lines from before a restart are kept, since the failure
 * usually happened in the previous process.
 */
object LogShare {
    private const val TAG = "VueGram"
    private const val LOG_DIR = "logs"
    private const val MAX_LOGCAT_CHARS = 64_000

    /** The log file's name for [timeMs], e.g. vuegram-log-20261129-094022.txt. */
    fun fileName(timeMs: Long = System.currentTimeMillis()): String =
        "vuegram-log-${SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(timeMs))}.txt"

    /** This app's logcat, oldest first, capped so the file stays small. */
    fun collectLogcat(): String = try {
        val process = Runtime.getRuntime().exec(arrayOf("logcat", "-d", "-v", "threadtime"))
        // Android already restricts an app's logcat dump to its own UID, so there is no pid filter:
        // after a restart the new process's pid has almost no lines, and the lines around the
        // failure — from the previous process — would be thrown away.
        val text = process.inputStream.bufferedReader().readText().takeLast(MAX_LOGCAT_CHARS)
        sanitizeLogcat(text)
    } catch (e: Exception) {
        Log.w(TAG, "could not read logcat", e)
        "(logcat unavailable: ${e.message})"
    }

    /**
     * What Send log shows for a logcat dump: the dump itself when it holds readable lines, else an
     * explicit note. Some devices return a single unreadable line instead of log lines (this Honor
     * phone: one "(HKS)<hex>" line), which used to look like the log had content when it had none.
     */
    fun sanitizeLogcat(text: String): String {
        if (text.isBlank()) return "(no log lines from this app in the log buffer)"
        val readable = text.lineSequence().any { LOGCAT_LINE.matches(it) }
        return if (readable) text else "(no readable log lines on this device)"
    }

    /** A real logcat line in threadtime format ("11-30 09:48:19.123  1234  1234 D Tag : ..."). */
    private val LOGCAT_LINE = Regex("^\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}\\.\\d{3} .*")

    /** The whole report: header, the saved crash report if any, then this process's logcat. */
    fun buildReport(context: Context, logcat: String): String = buildString {
        appendLine("${BuildConfig.APP_LABEL} ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}, ${BuildConfig.BUILD_TYPE})")
        appendLine("Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}), ${Build.MANUFACTURER} ${Build.MODEL}")
        appendLine("Time: ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date())}")
        appendLine()
        CrashLog.read()?.let { crash ->
            appendLine("=== Last crash ===")
            appendLine(crash)
            appendLine()
        }
        StreamDiagnostics.lastFailure?.let { failure ->
            appendLine("=== Last stream failure ===")
            appendLine(failure)
            appendLine()
        }
        StreamDiagnostics.lastServerProbe?.let { probe ->
            appendLine("=== Stream server probe ===")
            appendLine(probe)
            appendLine()
        }
        appendLine("=== App event log ===")
        appendLine(EventLog.read(context) ?: "(no app events recorded yet)")
        appendLine()
        appendLine("=== Logcat (this app only) ===")
        append(logcat)
    }

    /** Writes the report to the app's cache (shared with the share sheet through the FileProvider). */
    fun saveToCache(context: Context): File {
        val dir = File(context.cacheDir, LOG_DIR).also { it.mkdirs() }
        return File(dir, fileName()).also { it.writeText(buildReport(context, collectLogcat())) }
    }

    /**
     * Copies [source] to Downloads/VueGram TV, where the viewer can find it with a file manager: the fallback
     * when no app can take the share sheet (a TV). Returns where it was saved, for the dialog.
     */
    fun saveToDownloads(context: Context, source: File): String {
        val displayName = source.name
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
                put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
                put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/VueGram TV")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("Could not create the log file.")
            try {
                resolver.openOutputStream(uri)?.use { out ->
                    FileInputStream(source).use { input -> input.copyTo(out) }
                } ?: throw IOException("Could not write the log file.")
                resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
                throw e
            }
            return "Downloads/VueGram TV/$displayName"
        }
        val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "VueGram TV")
            .also { if (!it.mkdirs() && !it.isDirectory) throw IOException("Could not create the log folder.") }
        val dest = File(dir, displayName)
        FileOutputStream(dest).use { out -> FileInputStream(source).use { input -> input.copyTo(out) } }
        return dest.absolutePath
    }
}
