package com.vuegram.data.stream

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The loopback proxy bypass must send only this device direct, and nothing else. */
class LoopbackProxyTest {

    @Test
    fun loopbackHostsGoDirect() {
        assertTrue(LoopbackProxy.directFor("127.0.0.1"))
        assertTrue(LoopbackProxy.directFor("localhost"))
    }

    @Test
    fun otherHostsKeepTheDefault() {
        assertFalse(LoopbackProxy.directFor("example.com"))
        assertFalse(LoopbackProxy.directFor("192.168.1.2"))
        assertFalse(LoopbackProxy.directFor(null))
    }
}
