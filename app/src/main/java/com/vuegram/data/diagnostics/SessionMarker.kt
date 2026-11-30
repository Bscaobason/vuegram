package com.vuegram.data.diagnostics

import android.content.Context
import com.vuegram.data.stream.StreamDiagnostics
import java.io.File

/**
 * One tiny file that says "a VueGram process started and has not finished yet". It exists because
 * a death leaves no other trace on this device: CrashLog only catches Java exceptions (a native
 * death in the media stack or TDLib leaves no crash report), and logcat returns no readable lines
 * on the Honor phone — so a crash used to leave the next Send log with nothing to say about it.
 *
 * [install] runs at app start, after the event log: a marker left by the previous session means
 * that session never got to a clean exit, so the event log (and the last-failure slot Send log
 * prints) gains one line saying so, with the timestamp of the last event recorded — the last event
 * is what tells a death mid-buffering from a normal close. Worded neutrally on purpose: swiping
 * the app away also skips the clean exit, so "did not close cleanly" is the honest claim, never
 * "crashed". [clear] is best-effort, from a launcher activity finishing; it never deletes
 * anything else, and the marker holds no video data.
 */
object SessionMarker {
    private const val FILE = "session.marker"

    /** Checks for a marker from the previous session, records it, and leaves a fresh marker. */
    fun install(context: Context) {
        val filesDir = context.applicationContext.filesDir
        val marker = File(filesDir, FILE)
        if (marker.exists()) {
            val line = "previous session did not close cleanly; last event ${lastEventTime(EventLog.read(context))}"
            EventLog.event(line)
            StreamDiagnostics.record(line)
        }
        try {
            marker.writeText(System.currentTimeMillis().toString())
        } catch (_: Exception) {
            // Diagnostics must never break startup: a missing marker just means no death is recorded.
        }
    }

    /** Removes the marker: this session is ending cleanly. Best-effort; never throws. */
    fun clear(context: Context) {
        try {
            File(context.applicationContext.filesDir, FILE).delete()
        } catch (_: Exception) {
        }
    }

    /** The timestamp (HH:mm:ss) of the last line of [timeline], or "none" when there is none. */
    internal fun lastEventTime(timeline: String?): String {
        val last = timeline?.trim()?.lines()?.lastOrNull { it.isNotBlank() } ?: return "none"
        val time = last.take(8)
        return if (time.length == 8 && time[2] == ':' && time[5] == ':') time else "none"
    }
}
