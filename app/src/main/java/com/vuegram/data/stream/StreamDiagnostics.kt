package com.vuegram.data.stream

/**
 * The last stream failure, in plain words, for Settings › Send log: what broke, and whether Telegram
 * was connected when it did. Set by the player and the stream server; read by [LogShare]. Nothing
 * leaves the device unless the viewer shares the log.
 */
object StreamDiagnostics {
    @Volatile var lastFailure: String? = null
        private set

    /**
     * The last loopback probe (TdStreamServer.start): whether this device lets the player reach the
     * stream server at all. Kept apart from lastFailure: a working probe is not a failure.
     */
    @Volatile var lastServerProbe: String? = null
        private set

    fun record(text: String) {
        lastFailure = text
    }

    fun recordProbe(text: String) {
        lastServerProbe = text
    }
}
