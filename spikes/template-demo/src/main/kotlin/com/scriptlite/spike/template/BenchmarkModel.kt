package com.scriptlite.spike.template

import java.util.Locale
import kotlin.math.ceil

data class EvalCase(
    val suite: String,
    val kind: String, // positive / negative
    val template: String,
    val screenshot: String,
    val gtX: Int?,
    val gtY: Int?,
    val tags: List<String>,
    val variantLabel: String,
)

data class RunRecord(
    val suite: String,
    val algorithm: String,
    val threshold: Double,
    val kind: String,
    val template: String,
    val screenshot: String,
    val groundTruthX: Int?,
    val groundTruthY: Int?,
    val matchedX: Int?,
    val matchedY: Int?,
    val score: Double?,
    val costMs: Double,
    val hit: Boolean,
    val falsePositive: Boolean,
    val tags: List<String>,
    val variantLabel: String,
)

data class SummaryRow(
    val suite: String,
    val algorithm: String,
    val threshold: Double,
    val positiveTotal: Int,
    val positiveHits: Int,
    val positiveHitRate: Double?,
    val negativeTotal: Int,
    val negativeFalsePositives: Int,
    val negativeFalsePositiveRate: Double?,
    val sampleCount: Int,
    val averageCostMs: Double,
    val p95CostMs: Double,
    val averagePositiveCostMs: Double?,
    val p95PositiveCostMs: Double?,
    val averageNegativeCostMs: Double?,
    val p95NegativeCostMs: Double?,
)

data class MaterialCounts(
    val screenshots: Int,
    val positiveTemplates: Int,
    val negativeTemplates: Int,
    val boundaryCases: Int,
)

data class BenchmarkResult(
    val generatedAt: String,
    val deviceInfo: String,
    val region: IntArray,
    val tolerancePx: Int,
    val thresholds: List<Double>,
    val warmupRuns: Int,
    val materialCounts: MaterialCounts,
    val suites: Map<String, String>,
    val algorithmNotes: Map<String, String>,
    val summaries: List<SummaryRow>,
    val records: List<RunRecord>,
)

object Stats {
    /** P95，最近秩法：升序排序后取 ceil(0.95*n)-1 位置。 */
    fun p95(values: List<Double>): Double {
        if (values.isEmpty()) return 0.0
        val sorted = values.sorted()
        val index = ceil(0.95 * sorted.size).toInt().coerceIn(1, sorted.size) - 1
        return sorted[index]
    }

    fun average(values: List<Double>): Double =
        if (values.isEmpty()) 0.0 else values.sum() / values.size
}

object Format {
    fun score(value: Double?): String =
        value?.let { String.format(Locale.US, "%.4f", it) } ?: "—"

    fun ms(value: Double?): String =
        value?.let { String.format(Locale.US, "%.2f", it) } ?: "—"

    fun rate(value: Double?): String =
        value?.let { String.format(Locale.US, "%.2f%%", it * 100.0) } ?: "—"
}
