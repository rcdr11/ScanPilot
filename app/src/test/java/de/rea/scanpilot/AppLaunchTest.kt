package de.rea.scanpilot

import de.rea.scanpilot.ui.AppLaunch
import de.rea.scanpilot.ui.KEEP_DOCUMENT_MS
import de.rea.scanpilot.ui.mayStartScan
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLaunchTest {
    private val short = AppLaunch(awayMs = 1_000)
    private val long = AppLaunch(awayMs = KEEP_DOCUMENT_MS)

    @Test
    fun startsFromHomeUnlessOccupied() {
        assertTrue(short.mayStartScan("home", homeOccupied = false))
        assertFalse(long.mayStartScan("home", homeOccupied = true))
    }

    @Test
    fun keepsRecentDocumentOpen() {
        assertFalse(short.mayStartScan("doc/{docId}", homeOccupied = false))
        assertTrue(long.mayStartScan("doc/{docId}", homeOccupied = false))
    }

    @Test
    fun neverLeavesUnfinishedWork() {
        listOf("scan?mode={mode}", "edit/{docId}/{pageId}?sign={sign}", "text/{docId}", "settings?ai={ai}", null).forEach {
            assertFalse(long.mayStartScan(it, homeOccupied = false))
        }
    }
}
