package com.vuegram.data.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The app's own event log survives a restart and stays small: the timeline Send log shows when
 * logcat is useless, so a silent player close can be read instead of guessed.
 */
class EventLogStoreTest {

    @get:Rule val folder = TemporaryFolder()

    private fun store() = EventLogStore(folder.newFile("last_events.txt"))

    @Test
    fun appendAndReadKeepsLinesInOrder() {
        val store = store()
        store.append("stream started file=1600")
        store.append("buffering before first frame; file=1600")
        val text = store.read()!!
        assertTrue(text.contains("stream started file=1600"))
        assertTrue(text.contains("buffering before first frame; file=1600"))
        assertTrue(text.indexOf("stream started") < text.indexOf("buffering before"))
    }

    @Test
    fun linesAreTimestamped() {
        val store = store()
        store.append("stream started file=1600")
        // HH:mm:ss at the start of the first line.
        assertTrue(store.read()!!.matches(Regex("^\\d{2}:\\d{2}:\\d{2} stream started file=1600.*", RegexOption.DOT_MATCHES_ALL)))
    }

    @Test
    fun missingFileReadsAsNothing() {
        assertNull(EventLogStore(File(folder.root, "missing.txt")).read())
    }

    @Test
    fun emptyFileReadsAsNothing() {
        assertNull(store().read())
    }

    @Test
    fun oldLinesGoOnceTheFileIsOverTheCap() {
        val store = store()
        store.append("first line that must go")
        // One line far over the cap: the file keeps only its tail.
        store.append("x".repeat(EventLogStore.MAX_CHARS + 1_000))
        val text = store.read()!!
        assertTrue(text.length <= EventLogStore.MAX_CHARS)
        assertTrue(!text.contains("first line that must go"))
        assertTrue(text.contains("x".repeat(1_000)))
    }

    @Test
    fun laterAppendsDoNotWipeEarlierOnes() {
        val store = store()
        repeat(5) { store.append("event $it") }
        val text = store.read()!!
        (0..4).forEach { assertTrue(text.contains("event $it")) }
    }
}
