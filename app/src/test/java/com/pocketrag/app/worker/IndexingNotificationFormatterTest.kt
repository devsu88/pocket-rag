package com.pocketrag.app.worker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IndexingNotificationFormatterTest {

    @Test
    fun `progressCopy formats percentage and reassures user app can be closed`() {
        val copy = IndexingNotificationFormatter.progressCopy(
            processed = 25,
            total = 100,
            stageLabel = "Indexing 25 / 100",
        )
        assertEquals("PocketRAG indexing in background", copy.title)
        assertTrue(copy.text.contains("Saved 25 of 100 items offline (25%)"))
        assertTrue(copy.text.contains("Safe to close app"))
    }

    @Test
    fun `progressCopy falls back to stage label when total is zero`() {
        val copy = IndexingNotificationFormatter.progressCopy(
            processed = 0,
            total = 0,
            stageLabel = "Checking existing index...",
        )
        assertEquals("Checking existing index...", copy.text)
    }

    @Test
    fun `completedCopy distinguishes newly indexed items from already up-to-date index`() {
        val newCopy = IndexingNotificationFormatter.completedCopy(newlyIndexed = 42, totalOffline = 1420)
        assertEquals("Offline index ready", newCopy.title)
        assertTrue(newCopy.text.contains("42 new items"))

        val upToDateCopy = IndexingNotificationFormatter.completedCopy(newlyIndexed = 0, totalOffline = 1420)
        assertTrue(upToDateCopy.text.contains("up to date"))
    }

    @Test
    fun `pausedCopy and errorCopy report preserved saved counts`() {
        val paused = IndexingNotificationFormatter.pausedCopy(savedCount = 17, totalCount = 80)
        assertEquals("Indexing paused", paused.title)
        assertTrue(paused.text.contains("Saved 17 of 80 items"))
        assertTrue(paused.text.contains("without losing progress"))

        val err = IndexingNotificationFormatter.errorCopy(savedCount = 12, reason = "Low memory")
        assertEquals("Background indexing interrupted", err.title)
        assertTrue(err.text.contains("Saved 12 items before stopping"))
        assertTrue(err.text.contains("Low memory"))
    }
}
