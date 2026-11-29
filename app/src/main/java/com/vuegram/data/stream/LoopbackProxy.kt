package com.vuegram.data.stream

import android.util.Log
import java.io.IOException
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Keeps the player's connection to the stream server off any proxy.
 *
 * The server is this device (TdStreamServer on 127.0.0.1), but the player reaches it through
 * HttpURLConnection, which honours the system proxy: a carrier or VPN proxy that tries to reach
 * 127.0.0.1 from outside fails at once (2001 at 0ms), while TDLib's raw sockets work fine — so
 * downloads work and online playback does not. Media3's HTTP source offers no hook to change how
 * it opens the connection (its only constructor is private), so the bypass lives one level down:
 * the process-wide [ProxySelector], which HttpURLConnection consults for every connection. Only
 * this device's hosts go direct; everything else is delegated to the selector that was there
 * before, so no other connection changes. Installed once, at app start.
 */
object LoopbackProxy {
    private const val TAG = "TdStream"
    private val installed = AtomicBoolean(false)

    /** Whether a host is this device: the only hosts that must never go near a proxy. */
    internal fun directFor(host: String?): Boolean =
        host == "127.0.0.1" || host == "localhost"

    fun install() {
        if (!installed.compareAndSet(false, true)) return
        try {
            val delegate = ProxySelector.getDefault()
            ProxySelector.setDefault(object : ProxySelector() {
                override fun select(uri: URI): List<Proxy> {
                    return if (directFor(uri.host)) listOf(Proxy.NO_PROXY)
                    else delegate?.select(uri) ?: listOf(Proxy.NO_PROXY)
                }

                override fun connectFailed(uri: URI, sa: SocketAddress, ioe: IOException) {
                    delegate?.connectFailed(uri, sa, ioe)
                }
            })
        } catch (e: Exception) {
            // Streaming still tries without the bypass; the probe in TdStreamServer.start() and the
            // player error in Send log will show whether the connection itself is the problem.
            Log.w(TAG, "could not install the loopback proxy bypass", e)
        }
    }
}
