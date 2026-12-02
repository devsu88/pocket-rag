package com.pocketrag.app.ai

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

enum class AiReportReason(val label: String) {
    INACCURATE("Inaccurate or hallucinated"),
    HARMFUL_OR_OFFENSIVE("Harmful, unsafe, or offensive"),
    WRONG_CITATION("Wrong or missing citation"),
    OTHER("Other issue"),
}

data class AiReportSummary(
    val totalReports: Int = 0,
    val lastReportedAtMillis: Long = 0L,
)

/**
 * Privacy-preserving local store for Google Play AI-Generated Content in-app reports.
 * Records only anonymized category counters and timestamps — never user photos, OCR text,
 * documents, prompts, or model responses.
 */
@Singleton
class AiContentReportStore @Inject constructor(
    private val dataStore: DataStore<Preferences>,
) {
    private object Keys {
        val TOTAL_REPORTS = intPreferencesKey("ai_report_total_count")
        val LAST_REPORTED_AT = longPreferencesKey("ai_report_last_ts")
        fun reasonCountKey(reason: AiReportReason) =
            intPreferencesKey("ai_report_reason_${reason.name.lowercase()}")
    }

    suspend fun recordReport(reason: AiReportReason, timestampMillis: Long = System.currentTimeMillis()) {
        val reasonKey = Keys.reasonCountKey(reason)
        dataStore.edit { prefs ->
            prefs[Keys.TOTAL_REPORTS] = (prefs[Keys.TOTAL_REPORTS] ?: 0) + 1
            prefs[reasonKey] = (prefs[reasonKey] ?: 0) + 1
            prefs[Keys.LAST_REPORTED_AT] = timestampMillis
        }
    }

    suspend fun getSummary(): AiReportSummary {
        val prefs = dataStore.data.first()
        return AiReportSummary(
            totalReports = prefs[Keys.TOTAL_REPORTS] ?: 0,
            lastReportedAtMillis = prefs[Keys.LAST_REPORTED_AT] ?: 0L,
        )
    }

    suspend fun getCountForReason(reason: AiReportReason): Int {
        val prefs = dataStore.data.first()
        return prefs[Keys.reasonCountKey(reason)] ?: 0
    }
}
