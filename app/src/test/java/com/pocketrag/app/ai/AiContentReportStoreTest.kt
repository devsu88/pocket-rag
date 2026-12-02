package com.pocketrag.app.ai

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AiContentReportStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `recordReport increments total and per-reason counters locally`() = runTest {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val dataStore = PreferenceDataStoreFactory.create(
                scope = scope,
                produceFile = { File(tempFolder.newFolder(), "reports.preferences_pb") },
            )
            val store = AiContentReportStore(dataStore)

            store.recordReport(AiReportReason.INACCURATE, timestampMillis = 1_700_000_000_000L)
            store.recordReport(AiReportReason.INACCURATE, timestampMillis = 1_700_000_001_000L)
            store.recordReport(AiReportReason.WRONG_CITATION, timestampMillis = 1_700_000_002_000L)

            val summary = store.getSummary()
            assertEquals(3, summary.totalReports)
            assertEquals(1_700_000_002_000L, summary.lastReportedAtMillis)
            assertEquals(2, store.getCountForReason(AiReportReason.INACCURATE))
            assertEquals(1, store.getCountForReason(AiReportReason.WRONG_CITATION))
            assertEquals(0, store.getCountForReason(AiReportReason.HARMFUL_OR_OFFENSIVE))
        } finally {
            scope.cancel()
        }
    }
}
