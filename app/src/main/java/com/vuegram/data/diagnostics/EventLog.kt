package com.vuegram.data.diagnostics

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The app's own event log — the timeline of what the player and the stream server did, kept on the
 * device in a small ring-buffer file (last_events.txt). It exists because logcat cannot be relied on:
 * on some devices (this Honor phone) `logcat -d` returns a single unreadable line instead of log
 * lines, so a failure that left no player error also left nothing to read. The event log records the
 * attempt and the state transitions, not just the error, so the next silent close can be read
 * instead of guessed: stream started (which file), buffering before the first frame, a heartbeat
 * while it waits, the first frame, the error, the silent close.
 *
 * Nothing here leaves the device unless the viewer shares the log (Settings › Send log). The lines
 * hold file ids, error codes and timings, never chat content.
 */
class EventLogStore(private val file: File) {
    /** One timestamped line on the end; the oldest lines go once the file is over the cap. */
    fun append(line: String) {
        synchronized(lock) {
            try {
                val stamped = "${SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())} $line"
                val kept = (if (file.exists()) file.readText() else "") + stamped + "\n"
                file.writeText(
                    if (kept.length > MAX_CHARS) {
                        kept.takeLast(KEEP_CHARS).substringAfter('\n', "").ifEmpty { kept.takeLast(KEEP_CHARS) }
                    } else {
                        kept
                    }
                )
            } catch (_: Exception) {
                // Diagnostics must never break playback: a failed write is silently dropped.
            }
        }
    }

    /** The timeline so far, or null when nothing has been recorded yet. */
    fun read(): String? {
        synchronized(lock) {
            return try {
                if (!file.exists()) null else file.readText().trim().takeIf { it.isNotEmpty() }
            } catch (_: Exception) {
                null
            }
        }
    }

    companion object {
        /** The file never grows past this; the reader and the writer share one lock. */
        internal const val MAX_CHARS = 64_000
        internal const val KEEP_CHARS = 48_000
        private val lock = Any()
    }
}

/** The installed event log: one instance for the app, started at app start. */
object EventLog {
    private const val FILE = "last_events.txt"
    private var store: EventLogStore? = null

    /** Starts the event log; call once, at app start. Events before this are dropped. */
    fun install(context: Context) {
        store = EventLogStore(File(context.applicationContext.filesDir, FILE))
    }

    /** One line in the app's event timeline; never throws. */
    fun event(line: String) {
        store?.append(line)
    }

    /** The timeline so far, or null when nothing has been recorded yet. */
    fun read(context: Context): String? =
        try {
            EventLogStore(File(context.filesDir, FILE)).read()
        } catch (_: Exception) {
            null
        }
}
