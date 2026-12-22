package com.scriptlite.spike.quickjs

import android.content.Context
import android.os.Build

/** Baseline 对照包：不依赖 quickjs-kt，用于 APK 体积对比。 */
object SpikeEngine {
    const val LIBRARY_VERSION: String = "none"
    const val AVAILABLE: Boolean = false

    suspend fun run(context: Context): SpikeReport {
        return SpikeReport(
            available = false,
            device = "${Build.MANUFACTURER} ${Build.MODEL}",
            androidSdk = Build.VERSION.SDK_INT,
            abi = Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown",
            libraryVersion = LIBRARY_VERSION,
            quickJsVersion = "-",
            passed = false,
            cases = emptyList(),
            note = "baseline 对照包不含 QuickJS，仅用于测量 APK 体积差。",
        )
    }
}
