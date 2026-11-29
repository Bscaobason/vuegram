package com.vuegram.data.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

class LogShareTest {
    @Test
    fun fileNameIsTimestampedAndSafe() {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        // 2026-11-29 09:40:22 UTC.
        assertEquals("vuegram-log-20261129-094022.txt", LogShare.fileName(1795945222000L))
    }

    @Test
    fun fileNameHasNoSpacesOrColons() {
        val name = LogShare.fileName()
        assertTrue(name.startsWith("vuegram-log-"))
        assertTrue(name.endsWith(".txt"))
        assertTrue(name.none { it == ' ' || it == ':' })
    }
}
