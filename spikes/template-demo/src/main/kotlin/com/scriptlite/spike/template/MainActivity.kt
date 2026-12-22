package com.scriptlite.spike.template

import android.app.Activity
import android.content.res.AssetManager
import android.content.pm.ApplicationInfo
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Spike 2 可运行 demo：启动后在后台单线程复制素材、跑完 NCC/SAD 基准，
 * 界面与 logcat 显示进度/汇总，完整 JSON / CSV / Markdown 写入应用外部私有目录。
 */
class MainActivity : Activity() {
    private val executor = Executors.newSingleThreadExecutor()
    private lateinit var output: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val padding = (18 * resources.displayMetrics.density).toInt()
        output = TextView(this).apply {
            text = "Spike Template 准备素材中…"
            textSize = 12.5f
            setTextColor(Color.rgb(24, 32, 48))
            setTextIsSelectable(true)
            setPadding(padding, padding, padding, padding)
        }
        setContentView(ScrollView(this).apply { addView(output) })

        executor.execute {
            try {
                val materials = File(filesDir, "spike-materials")
                if (materials.exists()) materials.deleteRecursively()
                copyAssetDir(assets, "materials", materials)
                val outDir = File(getExternalFilesDir(null) ?: filesDir, "spike-template-output")
                progress("素材已复制，开始预热与基准测试…")
                val benchmark = TemplateMatchingBenchmark()
                val result = benchmark.run(materials, outDir, deviceInfo()) { message -> progress(message) }
                val summary = buildTextSummary(result, outDir)
                runOnUiThread { output.text = summary }
                Log.i(TAG, summary)
                Log.i(
                    TAG,
                    "SPIKE_TEMPLATE_DONE records=${result.records.size} out=${outDir.absolutePath}",
                )
            } catch (t: Throwable) {
                Log.e(TAG, "SPIKE_TEMPLATE_FAILED", t)
                runOnUiThread { output.text = "基准测试失败：${t::class.java.name}: ${t.message}" }
            }
        }
    }

    private fun progress(message: String) {
        runOnUiThread { output.text = message }
    }

    override fun onDestroy() {
        executor.shutdownNow()
        super.onDestroy()
    }

    private fun deviceInfo(): String {
        val debuggable = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        val abi = Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown"
        val soc = if (Build.VERSION.SDK_INT >= 31) Build.SOC_MODEL else Build.HARDWARE
        return "${Build.MANUFACTURER} ${Build.MODEL} / Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) / " +
            "ABI $abi / SoC $soc / ${if (debuggable) "debug" else "release"} APK"
    }

    private fun buildTextSummary(result: BenchmarkResult, outDir: File): String = buildString {
        appendLine("Spike 2 模板匹配基准完成")
        appendLine(result.deviceInfo)
        appendLine("素材：${result.materialCounts.screenshots} 截图 / ${result.materialCounts.positiveTemplates} 正模板 / ${result.materialCounts.negativeTemplates} 负模板 / ${result.materialCounts.boundaryCases} 边界用例")
        appendLine("区域=${result.region.contentToString()} 容差=±${result.tolerancePx}px")
        appendLine()
        appendLine("base:  算法 阈值 | 正命中率 | 负误报率 | 平均ms | P95 ms")
        result.summaries.filter { it.suite == "base" }.forEach { s ->
            appendLine(
                String.format(
                    Locale.US,
                    "%-4s %.2f | %6s (%d/%d) | %6s (%d/%d) | %6.2f | %6.2f",
                    s.algorithm, s.threshold,
                    Format.rate(s.positiveHitRate), s.positiveHits, s.positiveTotal,
                    Format.rate(s.negativeFalsePositiveRate), s.negativeFalsePositives, s.negativeTotal,
                    s.averageCostMs, s.p95CostMs,
                )
            )
        }
        appendLine()
        for (suite in result.suites.keys.filter { it != "base" }) {
            appendLine("[$suite]")
            result.summaries.filter { it.suite == suite }.forEach { s ->
                appendLine(
                    String.format(
                        Locale.US,
                        "%-4s %.2f | 命中 %6s (%d/%d) | 平均 %.2f ms | P95 %.2f ms",
                        s.algorithm, s.threshold, Format.rate(s.positiveHitRate), s.positiveHits, s.positiveTotal,
                        s.averageCostMs, s.p95CostMs,
                    )
                )
            }
            appendLine()
        }
        appendLine("输出目录：${outDir.absolutePath}")
        appendLine("  spike-template-result.json")
        appendLine("  spike-template-details.csv")
        appendLine("  spike-template-summary.md")
    }

    private fun copyAssetDir(am: AssetManager, assetPath: String, dest: File) {
        val children = am.list(assetPath).orEmpty()
        if (children.isEmpty()) {
            dest.parentFile?.mkdirs()
            am.open(assetPath).use { input ->
                dest.outputStream().use { outputStream -> input.copyTo(outputStream) }
            }
        } else {
            dest.mkdirs()
            for (child in children) {
                copyAssetDir(am, "$assetPath/$child", File(dest, child))
            }
        }
    }

    companion object {
        private const val TAG = "SpikeTemplate"
    }
}
