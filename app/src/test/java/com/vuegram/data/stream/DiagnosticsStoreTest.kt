package com.vuegram.data.stream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The last stream failure and probe survive a restart: they are written to disk on every record
 * and read back at app start, so a Send log sent from a fresh process still shows them.
 */
class DiagnosticsStoreTest {

    @get:Rule val folder = TemporaryFolder()

    private fun store() = DiagnosticsStore(folder.newFile("last_stream.txt"))

    @Test
    fun roundTripKeepsBothValues() {
        val store = store()
        store.save("player ERROR_CODE_IO_NETWORK_CONNECTION_FAILED (2001) at 0ms", "port=43210 probe=ok")
        val (failure, probe) = store.load()
        assertEquals("player ERROR_CODE_IO_NETWORK_CONNECTION_FAILED (2001) at 0ms", failure)
        assertEquals("port=43210 probe=ok", probe)
    }

    @Test
    fun missingFileReadsAsNothing() {
        val (failure, probe) = DiagnosticsStore(File(folder.root, "missing.txt")).load()
        assertNull(failure)
        assertNull(probe)
    }

    @Test
    fun oneValueWithoutTheOther() {
        val store = store()
        store.save(null, "port=43210 probe=pending")
        val (failure, probe) = store.load()
        assertNull(failure)
        assertEquals("port=43210 probe=pending", probe)
    }

    @Test
    fun laterSaveOverwritesTheEarlierOne() {
        val store = store()
        store.save("first failure", "port=1 probe=ok")
        store.save("second failure", null)
        val (failure, probe) = store.load()
        assertEquals("second failure", failure)
        assertNull(probe)
    }

    @Test
    fun tornFileReadsAsNothing() {
        val file = folder.newFile("last_stream.txt")
        file.writeText("half a line, no markers at all\n")
        val (failure, probe) = DiagnosticsStore(file).load()
        assertNull(failure)
        assertNull(probe)
    }
}
