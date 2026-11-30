package com.vuegram.data.stream

import java.io.File

/**
 * The last stream failure and loopback probe, on disk — the file behind [StreamDiagnostics]. Plain
 * JVM, so the unit tests can drive it with a temp file. One file, two sections, so a single
 * synchronous write carries both values; a torn or foreign file reads back as nothing.
 *
 * The values are diagnostics, never chat content: the failure is a player error code and a file id,
 * the probe is a port and ok/FAIL. Nothing here leaves the device unless the viewer shares the log.
 */
class DiagnosticsStore(private val file: File) {
    fun save(failure: String?, probe: String?) {
        try {
            file.writeText(buildString {
                appendLine(FAILURE_MARKER)
                if (!failure.isNullOrBlank()) appendLine(failure)
                appendLine(PROBE_MARKER)
                if (!probe.isNullOrBlank()) appendLine(probe)
            })
        } catch (_: Exception) {
            // Diagnostics must never break playback: a failed write is silently dropped.
        }
    }

    fun load(): Pair<String?, String?> {
        return try {
            if (!file.exists()) return null to null
            val lines = file.readLines()
            val failureAt = lines.indexOf(FAILURE_MARKER)
            val probeAt = lines.indexOf(PROBE_MARKER)
            if (failureAt < 0 || probeAt < 0 || probeAt <= failureAt) return null to null
            val failure = lines.subList(failureAt + 1, probeAt).joinToString("\n").trim().takeIf { it.isNotEmpty() }
            val probe = lines.subList(probeAt + 1, lines.size).joinToString("\n").trim().takeIf { it.isNotEmpty() }
            failure to probe
        } catch (_: Exception) {
            null to null
        }
    }

    companion object {
        internal const val FAILURE_MARKER = "=== failure ==="
        internal const val PROBE_MARKER = "=== probe ==="
    }
}
