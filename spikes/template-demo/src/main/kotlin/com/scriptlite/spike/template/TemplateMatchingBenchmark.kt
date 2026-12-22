package com.scriptlite.spike.template

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/**
 * 可复用基准测试入口：
 * 输入 materialsDir（screenshots/ + templates/ + ground_truth.json）与输出目录，
 * 运行 NCC / SAD 在多个阈值下的全部用例，并输出 JSON / CSV / Markdown 表格。
 *
 * 计时范围：从调用 matcher.find(regionGray, template, threshold) 到返回，
 * 包含区域金字塔构建、粗层搜索与逐层细化（NCC 含积分图构建），
 * 不包含 PNG 解码、灰度转换（对应后续 T20/T22）以及模板预处理（PreparedTemplate 只构建一次）。
 */
class TemplateMatchingBenchmark {

    fun run(
        materialsDir: File,
        outputDir: File,
        deviceInfo: String,
        progress: (String) -> Unit = {},
    ): BenchmarkResult {
        val truth = GroundTruth.load(File(materialsDir, "ground_truth.json"))
        val thresholds = truth.thresholds
        val region = truth.region
        outputDir.mkdirs()

        val templates = LinkedHashMap<String, PreparedTemplate>()
        truth.templateFiles.forEach { rel ->
            val bmp = decodeBitmap(File(materialsDir, rel))
            try {
                templates[rel] = PreparedTemplate(GrayImages.fromBitmap(bmp))
            } finally {
                bmp.recycle()
            }
        }

        val baseCases = buildList {
            truth.positives.forEach { p ->
                add(
                    EvalCase(
                        suite = "base",
                        kind = "positive",
                        template = p.template,
                        screenshot = p.screenshot,
                        gtX = p.x,
                        gtY = p.y,
                        tags = p.tags,
                        variantLabel = "正样本·精确裁剪",
                    )
                )
            }
            truth.screenshots.forEach { screen ->
                truth.negatives.forEach { neg ->
                    add(
                        EvalCase(
                            suite = "base",
                            kind = "negative",
                            template = neg,
                            screenshot = screen,
                            gtX = null,
                            gtY = null,
                            tags = listOf("negative"),
                            variantLabel = "负样本·不存在于截图",
                        )
                    )
                }
            }
        }
        val boundaryCases = LinkedHashMap<String, List<EvalCase>>()
        truth.boundarySuites.forEach { suite ->
            boundaryCases[suite.name] = suite.cases.map { c ->
                EvalCase(
                    suite = suite.name,
                    kind = "positive",
                    template = c.template,
                    screenshot = c.screenshot,
                    gtX = c.x,
                    gtY = c.y,
                    tags = listOf(c.tag, suite.name),
                    variantLabel = c.label,
                )
            }
        }

        // JIT / 页面缓存预热（不计入结果）。
        val warmupRuns = 2
        runWarmup(materialsDir, truth, templates, baseCases, warmupRuns, progress)

        val algorithms = linkedMapOf(
            "NCC" to NccMatcher(),
            "SAD" to SadMatcher(),
        )
        val records = ArrayList<RunRecord>()
        val suiteOrder = listOf("base") + boundaryCases.keys
        var totalRuns = suiteOrder.sumOf { s ->
            (if (s == "base") baseCases.size else boundaryCases.getValue(s).size) * thresholds.size * algorithms.size
        }
        var completed = 0

        for (suiteName in suiteOrder) {
            val cases = if (suiteName == "base") baseCases else boundaryCases.getValue(suiteName)
            val neededScreens = cases.map { it.screenshot }.distinct()
            val images = HashMap<String, GrayImage>()
            for (rel in neededScreens) {
                images[rel] = loadRegionGray(File(materialsDir, rel), region)
            }
            for ((algorithm, matcher) in algorithms) {
                for (case in cases) {
                    val regionGray = images.getValue(case.screenshot)
                    val template = templates.getValue(case.template)
                    for (threshold in thresholds) {
                        val started = System.nanoTime()
                        val match = when (matcher) {
                            is NccMatcher -> matcher.find(regionGray, template, threshold)
                            is SadMatcher -> matcher.find(regionGray, template, threshold)
                            else -> error("unknown matcher")
                        }
                        val costMs = (System.nanoTime() - started) / 1_000_000.0
                        val absX = match?.let { region[0] + it.x }
                        val absY = match?.let { region[1] + it.y }
                        val hit = if (case.kind == "positive") {
                            match != null && absX != null && absY != null &&
                                abs(absX - case.gtX!!) <= truth.tolerancePx &&
                                abs(absY - case.gtY!!) <= truth.tolerancePx &&
                                match.score + 1e-9 >= threshold
                        } else {
                            false
                        }
                        val falsePositive = case.kind == "negative" && match != null
                        records += RunRecord(
                            suite = suiteName,
                            algorithm = algorithm,
                            threshold = threshold,
                            kind = case.kind,
                            template = case.template,
                            screenshot = case.screenshot,
                            groundTruthX = case.gtX,
                            groundTruthY = case.gtY,
                            matchedX = absX,
                            matchedY = absY,
                            score = match?.score,
                            costMs = costMs,
                            hit = hit,
                            falsePositive = falsePositive,
                            tags = case.tags,
                            variantLabel = case.variantLabel,
                        )
                        completed++
                        if (completed % 20 == 0 || completed == totalRuns) {
                            progress("运行中 $completed / $totalRuns")
                        }
                    }
                }
            }
            images.clear()
            System.gc()
        }

        val summaries = buildSummaries(records, suiteOrder, algorithms.keys.toList(), thresholds)
        val suites = linkedMapOf<String, String>().apply {
            put("base", "基准集：${truth.screenshots.size} 张 1080×1920 截图，${truth.positives.size} 个精确裁剪正样本 + ${truth.negatives.size}×${truth.screenshots.size} 个负样本")
            truth.boundarySuites.forEach { put(it.name, it.description) }
        }
        val algorithmNotes = linkedMapOf(
            "NCC" to "灰度 ZNCC（TM_CCOEFF_NORMED 等价）：score=Σ(I-μI)(T-μT)/sqrt(Σ(I-μI)²·Σ(T-μT)²)。由粗到精金字塔（最粗层保证模板最小边≥5px）：粗层积分图 + Cauchy-Schwarz 上界剪枝召回候选（floor=0.30），逐层 ±2px 细化，最细层全像素精确计算 score；score≥threshold 命中。",
            "SAD" to "灰度归一化绝对差：score=1-Σ|I-T|/(N·255)。由粗到精金字塔：粗层误差预算剪枝召回候选（floor=0.50），逐层 ±2px 细化，最细层全像素精确计算 score；score≥threshold 命中。对亮度线性变化敏感。",
        )
        val result = BenchmarkResult(
            generatedAt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date()),
            deviceInfo = deviceInfo,
            region = region,
            tolerancePx = truth.tolerancePx,
            thresholds = thresholds,
            warmupRuns = warmupRuns,
            materialCounts = MaterialCounts(
                screenshots = truth.screenshots.size,
                positiveTemplates = truth.positives.size,
                negativeTemplates = truth.negatives.size,
                boundaryCases = boundaryCases.values.sumOf { it.size },
            ),
            suites = suites,
            algorithmNotes = algorithmNotes,
            summaries = summaries,
            records = records,
        )
        ReportWriter.writeAll(result, outputDir)
        return result
    }

    private fun runWarmup(
        materialsDir: File,
        truth: GroundTruth,
        templates: Map<String, PreparedTemplate>,
        baseCases: List<EvalCase>,
        runs: Int,
        progress: (String) -> Unit,
    ) {
        val pos = baseCases.first { it.kind == "positive" }
        val neg = baseCases.first { it.kind == "negative" }
        val posImg = loadRegionGray(File(materialsDir, pos.screenshot), truth.region)
        val negImg = loadRegionGray(File(materialsDir, neg.screenshot), truth.region)
        val ncc = NccMatcher()
        val sad = SadMatcher()
        repeat(runs) {
            ncc.find(posImg, templates.getValue(pos.template), 0.9)
            ncc.find(negImg, templates.getValue(neg.template), 0.9)
            sad.find(posImg, templates.getValue(pos.template), 0.9)
            sad.find(negImg, templates.getValue(neg.template), 0.9)
        }
        progress("预热完成（$runs 轮 × 2 算法）")
    }

    private fun buildSummaries(
        records: List<RunRecord>,
        suiteOrder: List<String>,
        algorithms: List<String>,
        thresholds: List<Double>,
    ): List<SummaryRow> = buildList {
        for (suite in suiteOrder) {
            for (algorithm in algorithms) {
                for (threshold in thresholds) {
                    val runs = records.filter {
                        it.suite == suite && it.algorithm == algorithm && it.threshold == threshold
                    }
                    val pos = runs.filter { it.kind == "positive" }
                    val neg = runs.filter { it.kind == "negative" }
                    val posHits = pos.count { it.hit }
                    val negFp = neg.count { it.falsePositive }
                    val allCosts = runs.map { it.costMs }
                    val posCosts = pos.map { it.costMs }
                    val negCosts = neg.map { it.costMs }
                    add(
                        SummaryRow(
                            suite = suite,
                            algorithm = algorithm,
                            threshold = threshold,
                            positiveTotal = pos.size,
                            positiveHits = posHits,
                            positiveHitRate = if (pos.isEmpty()) null else posHits.toDouble() / pos.size,
                            negativeTotal = neg.size,
                            negativeFalsePositives = negFp,
                            negativeFalsePositiveRate = if (neg.isEmpty()) null else negFp.toDouble() / neg.size,
                            sampleCount = runs.size,
                            averageCostMs = Stats.average(allCosts),
                            p95CostMs = Stats.p95(allCosts),
                            averagePositiveCostMs = if (pos.isEmpty()) null else Stats.average(posCosts),
                            p95PositiveCostMs = if (pos.isEmpty()) null else Stats.p95(posCosts),
                            averageNegativeCostMs = if (neg.isEmpty()) null else Stats.average(negCosts),
                            p95NegativeCostMs = if (neg.isEmpty()) null else Stats.p95(negCosts),
                        )
                    )
                }
            }
        }
    }
}

private fun decodeBitmap(file: File, region: IntArray? = null): Bitmap {
    require(file.isFile) { "素材不存在: ${file.absolutePath}" }
    val opts = BitmapFactory.Options().apply {
        inPreferredConfig = Bitmap.Config.ARGB_8888
        inScaled = false
    }
    val bitmap = BitmapFactory.decodeFile(file.absolutePath, opts)
        ?: error("BitmapFactory 解码失败: ${file.absolutePath}")
    if (region != null) {
        require(region[0] >= 0 && region[1] >= 0 && region[2] <= bitmap.width && region[3] <= bitmap.height) {
            "region ${region.contentToString()} 超出图片 ${bitmap.width}x${bitmap.height}: ${file.name}"
        }
    }
    return bitmap
}

internal fun loadRegionGray(file: File, region: IntArray): GrayImage {
    val bmp = decodeBitmap(file, region)
    return try {
        GrayImages.fromBitmap(bmp, region)
    } finally {
        bmp.recycle()
    }
}

internal data class PosTruth(
    val template: String,
    val screenshot: String,
    val x: Int,
    val y: Int,
    val tags: List<String>,
)

internal data class BoundaryCase(
    val screenshot: String,
    val template: String,
    val x: Int,
    val y: Int,
    val tag: String,
    val label: String,
)

internal data class BoundarySuite(
    val name: String,
    val description: String,
    val cases: List<BoundaryCase>,
)

internal data class GroundTruth(
    val region: IntArray,
    val tolerancePx: Int,
    val thresholds: List<Double>,
    val screenshots: List<String>,
    val positives: List<PosTruth>,
    val negatives: List<String>,
    val boundarySuites: List<BoundarySuite>,
) {
    val templateFiles: List<String> = positives.map { it.template } + negatives

    companion object {
        fun load(file: File): GroundTruth {
            require(file.isFile) { "ground_truth.json 不存在: ${file.absolutePath}" }
            val root = JSONObject(file.readText())
            val regionArr = root.getJSONArray("region")
            val region = IntArray(4) { regionArr.getInt(it) }
            val thresholds = root.getJSONArray("thresholds").let { arr ->
                List(arr.length()) { arr.getDouble(it) }
            }
            val screenshots = root.getJSONArray("screenshots").let { arr ->
                List(arr.length()) { arr.getJSONObject(it).getString("file") }
            }
            val positives = root.getJSONArray("positiveTemplates").let { arr ->
                List(arr.length()) { i ->
                    val o = arr.getJSONObject(i)
                    PosTruth(
                        template = o.getString("template"),
                        screenshot = o.getString("screenshot"),
                        x = o.getInt("x"),
                        y = o.getInt("y"),
                        tags = o.optJSONArray("tags")?.let { t -> List(t.length()) { t.getString(it) } } ?: emptyList(),
                    )
                }
            }
            val negatives = root.getJSONArray("negativeTemplates").let { arr ->
                List(arr.length()) { arr.getString(it) }
            }
            val boundarySuites = root.optJSONArray("boundarySuites")?.let { arr ->
                List(arr.length()) { i ->
                    val s = arr.getJSONObject(i)
                    val cases = s.getJSONArray("cases")
                    BoundarySuite(
                        name = s.getString("name"),
                        description = s.optString("description"),
                        cases = List(cases.length()) { j ->
                            val c = cases.getJSONObject(j)
                            BoundaryCase(
                                screenshot = c.getString("screenshot"),
                                template = c.getString("template"),
                                x = c.getInt("x"),
                                y = c.getInt("y"),
                                tag = c.optString("tag"),
                                label = c.optString("label"),
                            )
                        },
                    )
                }
            } ?: emptyList()
            return GroundTruth(
                region = region,
                tolerancePx = root.getInt("tolerancePx"),
                thresholds = thresholds,
                screenshots = screenshots,
                positives = positives,
                negatives = negatives,
                boundarySuites = boundarySuites,
            )
        }
    }
}

internal object ReportWriter {
    fun writeAll(result: BenchmarkResult, outputDir: File) {
        outputDir.mkdirs()
        File(outputDir, "spike-template-result.json").writeText(toJson(result))
        File(outputDir, "spike-template-details.csv").writeText(toCsv(result))
        File(outputDir, "spike-template-summary.md").writeText(toMarkdown(result))
    }

    private fun toJson(result: BenchmarkResult): String {
        val root = JSONObject()
        root.put("generatedAt", result.generatedAt)
        root.put("deviceInfo", result.deviceInfo)
        root.put("region", JSONArray(result.region.toList()))
        root.put("tolerancePx", result.tolerancePx)
        root.put("thresholds", JSONArray(result.thresholds))
        root.put("warmupRuns", result.warmupRuns)
        root.put(
            "materialCounts",
            JSONObject().apply {
                put("screenshots", result.materialCounts.screenshots)
                put("positiveTemplates", result.materialCounts.positiveTemplates)
                put("negativeTemplates", result.materialCounts.negativeTemplates)
                put("boundaryCases", result.materialCounts.boundaryCases)
            },
        )
        root.put("suites", JSONObject(result.suites))
        root.put("algorithmNotes", JSONObject(result.algorithmNotes))
        root.put(
            "summaries",
            JSONArray().apply {
                result.summaries.forEach { s ->
                    put(
                        JSONObject().apply {
                            put("suite", s.suite)
                            put("algorithm", s.algorithm)
                            put("threshold", s.threshold)
                            put("positiveTotal", s.positiveTotal)
                            put("positiveHits", s.positiveHits)
                            putNullable("positiveHitRate", s.positiveHitRate)
                            put("negativeTotal", s.negativeTotal)
                            put("negativeFalsePositives", s.negativeFalsePositives)
                            putNullable("negativeFalsePositiveRate", s.negativeFalsePositiveRate)
                            put("sampleCount", s.sampleCount)
                            put("averageCostMs", s.averageCostMs)
                            put("p95CostMs", s.p95CostMs)
                            putNullable("averagePositiveCostMs", s.averagePositiveCostMs)
                            putNullable("p95PositiveCostMs", s.p95PositiveCostMs)
                            putNullable("averageNegativeCostMs", s.averageNegativeCostMs)
                            putNullable("p95NegativeCostMs", s.p95NegativeCostMs)
                        }
                    )
                }
            },
        )
        root.put(
            "records",
            JSONArray().apply {
                result.records.forEach { r ->
                    put(
                        JSONObject().apply {
                            put("suite", r.suite)
                            put("algorithm", r.algorithm)
                            put("threshold", r.threshold)
                            put("kind", r.kind)
                            put("template", r.template)
                            put("screenshot", r.screenshot)
                            putNullable("groundTruthX", r.groundTruthX)
                            putNullable("groundTruthY", r.groundTruthY)
                            putNullable("matchedX", r.matchedX)
                            putNullable("matchedY", r.matchedY)
                            putNullable("score", r.score)
                            put("costMs", r.costMs)
                            put("hit", r.hit)
                            put("falsePositive", r.falsePositive)
                            put("tags", JSONArray(r.tags))
                            put("variantLabel", r.variantLabel)
                        }
                    )
                }
            },
        )
        return root.toString(2) + "\n"
    }

    private fun JSONObject.putNullable(key: String, value: Any?) {
        put(key, value ?: JSONObject.NULL)
    }

    private fun toCsv(result: BenchmarkResult): String = buildString {
        appendLine(
            "suite,algorithm,threshold,kind,template,screenshot,groundTruth,matchedPos,score,costMs,hit,falsePositive,tags,variantLabel"
        )
        result.records.forEach { r ->
            val gt = if (r.groundTruthX != null && r.groundTruthY != null) "(${r.groundTruthX},${r.groundTruthY})" else ""
            val mp = if (r.matchedX != null && r.matchedY != null) "(${r.matchedX},${r.matchedY})" else ""
            append(csv(r.suite)).append(',')
            append(csv(r.algorithm)).append(',')
            append(String.format(Locale.US, "%.2f", r.threshold)).append(',')
            append(csv(r.kind)).append(',')
            append(csv(r.template)).append(',')
            append(csv(r.screenshot)).append(',')
            append(csv(gt)).append(',')
            append(csv(mp)).append(',')
            append(if (r.score != null) String.format(Locale.US, "%.6f", r.score) else "").append(',')
            append(String.format(Locale.US, "%.4f", r.costMs)).append(',')
            append(r.hit).append(',')
            append(r.falsePositive).append(',')
            append(csv(r.tags.joinToString("|"))).append(',')
            append(csv(r.variantLabel))
            appendLine()
        }
    }

    private fun csv(value: String): String =
        if (value.any { it == ',' || it == '"' || it == '\n' }) "\"${value.replace("\"", "\"\"")}\"" else value

    private fun toMarkdown(result: BenchmarkResult): String = buildString {
        appendLine("# Spike 2 模板匹配真机基准（自动生成）")
        appendLine()
        appendLine("- 生成时间：${result.generatedAt}")
        appendLine("- 设备：${result.deviceInfo}")
        appendLine("- 搜索区域：${result.region.contentToString()}（固定不整屏搜索）")
        appendLine("- 命中容差：±${result.tolerancePx}px；阈值：${result.thresholds.joinToString(" / ")}")
        appendLine("- 素材：${result.materialCounts.screenshots} 张截图，${result.materialCounts.positiveTemplates} 个正样本模板，${result.materialCounts.negativeTemplates} 个负样本模板，${result.materialCounts.boundaryCases} 个边界用例")
        appendLine("- 计时：含区域金字塔构建、粗层搜索、逐层细化与积分图构建；不含 PNG 解码/灰度转换及模板预处理；预热 ${result.warmupRuns} 轮不计入")
        appendLine("- P95：最近秩法 ceil(0.95×N)-1（N 为该组全部单次 find 调用次数）")
        appendLine()
        for ((name, note) in result.algorithmNotes) appendLine("- **$name**：$note")
        appendLine()
        appendLine("## 基准集汇总（base）")
        appendLine()
        appendLine("| 算法 | 阈值 | 正样本命中率 | 负样本误报率 | 平均耗时 ms | P95 耗时 ms | 样本数 |")
        appendLine("|---|---|---|---|---|---|---|")
        result.summaries.filter { it.suite == "base" }.forEach { s ->
            appendLine(
                "| ${s.algorithm} | ${String.format(Locale.US, "%.2f", s.threshold)} | " +
                    "${Format.rate(s.positiveHitRate)} (${s.positiveHits}/${s.positiveTotal}) | " +
                    "${Format.rate(s.negativeFalsePositiveRate)} (${s.negativeFalsePositives}/${s.negativeTotal}) | " +
                    "${Format.ms(s.averageCostMs)} | ${Format.ms(s.p95CostMs)} | ${s.sampleCount} |"
            )
        }
        appendLine()
        for ((suite, desc) in result.suites) {
            if (suite == "base") continue
            appendLine("## 边界集：$suite")
            appendLine()
            appendLine(desc)
            appendLine()
            appendLine("| 算法 | 阈值 | 正样本命中率 | 平均耗时 ms | P95 耗时 ms | 样本数 |")
            appendLine("|---|---|---|---|---|---|")
            result.summaries.filter { it.suite == suite }.forEach { s ->
                appendLine(
                    "| ${s.algorithm} | ${String.format(Locale.US, "%.2f", s.threshold)} | " +
                        "${Format.rate(s.positiveHitRate)} (${s.positiveHits}/${s.positiveTotal}) | " +
                        "${Format.ms(s.averageCostMs)} | ${Format.ms(s.p95CostMs)} | ${s.sampleCount} |"
                )
            }
            appendLine()
        }
        appendLine("## 正样本逐样本明细（base，阈值 0.90）")
        appendLine()
        appendLine("| 算法 | 模板 | 截图 | groundTruth | matchedPos | score | costMs | hit |")
        appendLine("|---|---|---|---|---|---|---|---|")
        result.records.filter {
            it.suite == "base" && it.threshold == 0.90 && it.kind == "positive"
        }.forEach { r ->
            val gt = "(${r.groundTruthX}, ${r.groundTruthY})"
            val mp = if (r.matchedX != null) "(${r.matchedX}, ${r.matchedY})" else "—"
            appendLine(
                "| ${r.algorithm} | ${r.template.substringAfterLast('/')} | ${r.screenshot.substringAfterLast('/')} | $gt | $mp | " +
                    "${Format.score(r.score)} | ${Format.ms(r.costMs)} | ${if (r.hit) "✅" else "❌"} |"
            )
        }
        appendLine()
        appendLine("> 全量逐样本明细（含负样本与 6 个阈值）见 `spike-template-details.csv`；原始汇总见 `spike-template-result.json`。")
    }
}
