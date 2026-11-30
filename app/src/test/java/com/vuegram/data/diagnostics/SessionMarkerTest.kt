package com.vuegram.data.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Test

/** The last-event timestamp pulled from a timeline, for the unclean-shutdown line. */
class SessionMarkerTest {

    @Test
    fun `last line timestamp wins`() {
        assertEquals(
            "15:40:45",
            SessionMarker.lastEventTime(
                "15:38:52 stream started file=1\n15:40:45 stream file=1 range=0-9 served=0B\n"
            )
        )
    }

    @Test
    fun `no timeline means none`() {
        assertEquals("none", SessionMarker.lastEventTime(null))
        assertEquals("none", SessionMarker.lastEventTime(""))
        assertEquals("none", SessionMarker.lastEventTime("   \n  "))
    }

    @Test
    fun `a line without a timestamp means none`() {
        assertEquals("none", SessionMarker.lastEventTime("no timestamp here"))
    }
}
