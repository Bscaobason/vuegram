package com.vuegram.data.stream

import android.content.Context
import java.io.File

/**
 * The last stream failure, in plain words, for Settings › Send log: what broke, and whether Telegram
 * was connected when it did. Set by the player and the stream server; read by [LogShare]. Nothing
 * leaves the device unless the viewer shares the log.
 *
 * The values live on disk (last_stream.txt in the app's files dir) as well as in memory. The
 * in-memory copy is the live one, but a process death or restart used to wipe it, so a failure
 * recorded in one process never reached a Send log sent from the next one. Every record rewrites
 * the file at once, and [install] loads it back at app start — the log shows the last failure
 * even when the app was killed right after it happened.
 */
object StreamDiagnostics {
    private const val FILE = "last_stream.txt"

    private val lock = Any()
    private var store: DiagnosticsStore? = null

    @Volatile var lastFailure: String? = null
        private set

    /**
     * The last loopback probe (TdStreamServer.start): whether this device lets the player reach the
     * stream server at all. Kept apart from lastFailure: a working probe is not a failure.
     */
    @Volatile var lastServerProbe: String? = null
        private set

    /** Loads the saved values (if any) and starts persisting new ones. Call once, at app start. */
    fun install(context: Context) {
        synchronized(lock) {
            store = DiagnosticsStore(File(context.applicationContext.filesDir, FILE))
            val (failure, probe) = store!!.load()
            // A record made before install (or a test) wins over the saved one.
            if (lastFailure == null) lastFailure = failure
            if (lastServerProbe == null) lastServerProbe = probe
            // Flush whatever is in memory now, so a pre-install record is not lost with the process.
            store!!.save(lastFailure, lastServerProbe)
        }
    }

    fun record(text: String) {
        lastFailure = text
        persist()
    }

    fun recordProbe(text: String) {
        lastServerProbe = text
        persist()
    }

    /** Rewrites the saved file from the in-memory values; never throws. */
    private fun persist() {
        synchronized(lock) {
            store?.save(lastFailure, lastServerProbe)
        }
    }
}
