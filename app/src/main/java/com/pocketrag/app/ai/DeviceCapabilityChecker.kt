package com.pocketrag.app.ai

import android.app.ActivityManager
import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

data class DeviceRamInfo(
    val totalRamBytes: Long = 0L,
    val isRecommendedForRag: Boolean = true,
) {
    fun formattedTotalRam(): String {
        if (totalRamBytes <= 0L) return "Unknown"
        val gb = totalRamBytes / (1024.0 * 1024.0 * 1024.0)
        return String.format(Locale.getDefault(), "%.1f GB", gb)
    }

    companion object {
        /**
         * Nominal 8 GB Android devices typically report ~7.1–7.8 GB of addressable totalMem
         * after kernel/GPU reservations. Devices below 7.0 GB are warned before loading Gemma 4 E2B.
         */
        const val RECOMMENDED_RAG_RAM_BYTES = 7_000_000_000L

        fun fromTotalRamBytes(totalRamBytes: Long): DeviceRamInfo = DeviceRamInfo(
            totalRamBytes = totalRamBytes,
            isRecommendedForRag = totalRamBytes <= 0L || totalRamBytes >= RECOMMENDED_RAG_RAM_BYTES,
        )
    }
}

@Singleton
class DeviceCapabilityChecker @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    fun getDeviceRamInfo(): DeviceRamInfo {
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            ?: return DeviceRamInfo()
        val memInfo = ActivityManager.MemoryInfo()
        activityManager.getMemoryInfo(memInfo)
        return DeviceRamInfo.fromTotalRamBytes(memInfo.totalMem)
    }
}
