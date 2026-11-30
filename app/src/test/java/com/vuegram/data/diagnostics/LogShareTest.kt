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

    @Test
    fun realLogcatLinesPassThrough() {
        val dump = "--------- beginning of main\n" +
            "11-30 09:48:19.123  1234  1234 D VueGram : player started\n" +
            "11-30 09:48:20.456  1234  1234 W VueGram : something\n"
        assertEquals(dump, LogShare.sanitizeLogcat(dump))
    }

    @Test
    fun unreadableDumpSaysSoInsteadOfLookingLikeContent() {
        // What this Honor phone returns: one "(HKS)<hex>" line, no readable lines at all.
        val dump = "--------- beginning of (HKS)54065296E7DD4B778B857C10B377EB5(HKE)"
        assertEquals("(no readable log lines on this device)", LogShare.sanitizeLogcat(dump))
    }

    @Test
    fun blankDumpSaysTheBufferIsEmpty() {
        assertEquals("(no log lines from this app in the log buffer)", LogShare.sanitizeLogcat("   \n"))
    }

    @Test
    fun oneReadableLineAmongJunkPassesThrough() {
        val dump = "--------- beginning of (HKS)54065296E7DD4B778B857C10B377EB5(HKE)\n" +
            "11-30 09:48:19.123  1234  1234 D VueGram : player started\n"
        assertEquals(dump, LogShare.sanitizeLogcat(dump))
    }
}
