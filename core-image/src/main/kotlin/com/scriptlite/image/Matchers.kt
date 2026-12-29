package com.scriptlite.image

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

internal data class MatchResult(
    val x: Int,
    val y: Int,
    val score: Double,
)

/** 可选的检索统计，用于调优/测试；默认不传入。 */
class SearchStats {
    var coarseCandidates: Long = 0
    var pruned: Long = 0
    var refinedPositions: Long = 0
}

/** 2×2 均值降采样（floor 尺寸），整数运算，供金字塔使用。 */
internal fun downsample2(src: GrayImage): GrayImage {
    val w = src.width / 2
    val h = src.height / 2
    val out = IntArray(w * h)
    val sp = src.pixels
    val sw = src.width
    for (y in 0 until h) {
        val r0 = (y * 2) * sw
        val r1 = r0 + sw
        val dst = y * w
        for (x in 0 until w) {
            val sx = x * 2
            out[dst + x] = (sp[r0 + sx] + sp[r0 + sx + 1] + sp[r1 + sx] + sp[r1 + sx + 1] + 2) shr 2
        }
    }
    return GrayImage(w, h, out)
}

private data class Candidate(val x: Int, val y: Int, val score: Double)

/**
 * 单层金字塔模板。像素按 |pixel - mean| 降序重排（高对比度优先），
 * NCC 用中心化值 b、b 的能量后缀和；b 的和为 0，因此满窗口分子可写成 Σ I·b。
 */
internal class TemplateLevel(
    val scale: Int,
    val image: GrayImage,
) {
    val width: Int = image.width
    val height: Int = image.height
    val n: Int = width * height
    val ox: IntArray
    val oy: IntArray
    val b: DoubleArray
    val suffixEnergy: DoubleArray
    val sadPixels: IntArray
    val isFlat: Boolean
    val energy: Double

    init {
        val sum = image.pixels.sumOf { it.toLong() }
        val mean = sum.toDouble() / n
        var variance = 0.0
        for (v in image.pixels) {
            val d = v - mean
            variance += d * d
        }
        isFlat = variance < 1.0
        energy = variance
        val order = (0 until n).sortedByDescending { idx -> abs(image.pixels[idx] - mean) }
        ox = IntArray(n)
        oy = IntArray(n)
        b = DoubleArray(n)
        sadPixels = IntArray(n)
        for (k in 0 until n) {
            val idx = order[k]
            ox[k] = idx % width
            oy[k] = idx / width
            val v = image.pixels[idx]
            b[k] = v - mean
            sadPixels[k] = v
        }
        suffixEnergy = DoubleArray(n + 1)
        for (k in n - 1 downTo 0) {
            suffixEnergy[k] = suffixEnergy[k + 1] + b[k] * b[k]
        }
    }
}

/**
 * 模板预处理（不计入单次 find 计时，对应实际使用中模板只准备一次）：
 *  - 根据模板尺寸选择最粗金字塔层，保证粗层最小边 ≥ 5px；
 *  - 预计算各层按对比度排序的 NCC/SAD 数组与能量后缀和。
 */
class PreparedTemplate internal constructor(template: GrayImage) {
    val width: Int = template.width
    val height: Int = template.height
    internal val levels: List<TemplateLevel>

    init {
        val minDim = min(width, height)
        val coarsest = when {
            minDim / 8 >= 5 -> 8
            minDim / 4 >= 5 -> 4
            minDim / 2 >= 5 -> 2
            else -> 1
        }
        val byScale = HashMap<Int, GrayImage>()
        var img = template
        var scale = 1
        byScale[1] = img
        while (scale < coarsest) {
            img = downsample2(img)
            scale *= 2
            byScale[scale] = img
        }
        val list = ArrayList<TemplateLevel>()
        var s = coarsest
        while (s >= 1) {
            list += TemplateLevel(s, byScale.getValue(s))
            s /= 2
        }
        levels = list
    }
}

private val NCC_CHECKPOINTS = intArrayOf(8, 16, 32, 64, 128, 256, 512, 1024, 2048, 4096, 8192, 16384)
private val SAD_CHECKPOINTS = intArrayOf(8, 16, 32, 64, 128, 256, 512, 1024, 2048, 4096, 8192, 16384)

private const val COARSE_KEEP = 16
private const val REFINE_RADIUS = 2
private const val NCC_COARSE_FLOOR = 0.30
private const val SAD_COARSE_FLOOR = 0.50

private fun selectPeaks(candidates: MutableList<Candidate>, tw: Int, th: Int, keep: Int): List<Candidate> {
    candidates.sortByDescending { it.score }
    val selected = ArrayList<Candidate>(keep)
    val radX = max(2, tw / 2)
    val radY = max(2, th / 2)
    for (c in candidates) {
        if (selected.size >= keep) break
        var ok = true
        for (s in selected) {
            if (abs(s.x - c.x) < radX && abs(s.y - c.y) < radY) {
                ok = false
                break
            }
        }
        if (ok) selected += c
    }
    return selected
}

/**
 * 自实现 NCC（零均值归一化互相关 / ZNCC，等价于 TM_CCOEFF_NORMED 的灰度形式）。
 *
 * score = Σ(I-meanI)(T-meanT) / sqrt(Σ(I-meanI)^2 · Σ(T-meanT)^2)，范围 [-1,1]。
 *
 * 实现为「由粗到精金字塔 + 全分辨率精确校验」：
 *  1. 最粗层（模板最小边 ≥ 5~18px）全图搜索：积分图 O(1) 得到窗口方差，
 *     高对比像素优先累计分子，用 Cauchy-Schwarz 剩余相关上界剪枝，收集 ≥0.30 的候选；
 *  2. 逐层细化：每个候选映射到下一层后在 ±2px 邻域内做完整 ZNCC 计算，
 *     保留非极大值抑制后的前 16 个候选；
 *  3. 最细层（原分辨率）得到最终 score 与坐标，score ≥ threshold 才算命中，返回最优命中。
 *
 * 关键性质：满窗口分母与最终 score 用原始分辨率全像素计算；粗层只负责召回候选。
 * 平坦模板（方差=0）ZNCC 无定义，返回 null。
 */
internal class NccMatcher {
    fun find(
        region: GrayImage,
        template: PreparedTemplate,
        threshold: Double,
        stats: SearchStats? = null,
        stopRequested: () -> Boolean = { false },
    ): MatchResult? {
        val full = template.levels.last()
        if (full.isFlat || full.width > region.width || full.height > region.height) return null
        val thr = threshold.coerceIn(0.0, 1.0)

        // 区域金字塔（含在单次 find 计时内）
        val regionByScale = HashMap<Int, GrayImage>(template.levels.size * 2)
        var reg = region
        var scale = 1
        regionByScale[1] = region
        val maxScale = template.levels.first().scale
        while (scale < maxScale) {
            reg = downsample2(reg)
            scale *= 2
            regionByScale[scale] = reg
        }

        // ---------- 最粗层全图搜索 ----------
        var current: List<Candidate> = run {
            val lvl = template.levels.first()
            val img = regionByScale.getValue(lvl.scale)
            val rw = img.width
            val rh = img.height
            val tw = lvl.width
            val th = lvl.height
            val n = lvl.n
            if (tw > rw || th > rh) return null
            val stride = rw + 1
            val integral = LongArray(stride * (rh + 1))
            val integralSq = LongArray(stride * (rh + 1))
            val px = img.pixels
            for (y in 0 until rh) {
                var rowSum = 0L
                var rowSumSq = 0L
                val src = y * rw
                val prev = y * stride
                val cur = (y + 1) * stride
                for (x in 0 until rw) {
                    val v = px[src + x].toLong()
                    rowSum += v
                    rowSumSq += v * v
                    integral[cur + x + 1] = integral[prev + x + 1] + rowSum
                    integralSq[cur + x + 1] = integralSq[prev + x + 1] + rowSumSq
                }
            }
            val floor = NCC_COARSE_FLOOR
            val st = lvl.suffixEnergy[0]
            val b = lvl.b
            val suffix = lvl.suffixEnergy
            val off = IntArray(n) { lvl.oy[it] * rw + lvl.ox[it] }
            val maxX = rw - tw
            val maxY = rh - th
            val cands = ArrayList<Candidate>(256)
            var pruned = 0L
            for (y in 0 .. maxY) {
                if (stopRequested()) return null
                val topRow = y * stride
                val bottomRow = (y + th) * stride
                val baseRow = y * rw
                for (x in 0 .. maxX) {
                    if ((x and 63) == 0 && stopRequested()) return null
                    val xr = x + tw
                    val br = bottomRow + xr
                    val sum = integral[br] - integral[topRow + xr] - integral[bottomRow + x] + integral[topRow + x]
                    val sumSq = integralSq[br] - integralSq[topRow + xr] - integralSq[bottomRow + x] + integralSq[topRow + x]
                    val sumD = sum.toDouble()
                    val sa = sumSq - sumD * sumD / n
                    if (sa <= 1e-6) {
                        pruned++
                        continue
                    }
                    val invDen = 1.0 / sqrt(sa * st)
                    val meanI = sumD / n
                    val base = baseRow + x
                    var partial = 0.0
                    var partialA2 = 0.0
                    var k = 0
                    var cp = 0
                    var prunedHere = false
                    while (k < n) {
                        val next = if (cp < NCC_CHECKPOINTS.size) min(NCC_CHECKPOINTS[cp], n) else n
                        while (k < next) {
                            val a = px[base + off[k]] - meanI
                            partial += a * b[k]
                            partialA2 += a * a
                            k++
                        }
                        if (next >= n) break
                        cp++
                        var remA = sa - partialA2
                        if (remA < 0.0) remA = 0.0
                        val upper = (partial + sqrt(remA * suffix[k])) * invDen
                        if (upper < floor - 1e-9) {
                            prunedHere = true
                            break
                        }
                    }
                    if (prunedHere) {
                        pruned++
                        continue
                    }
                    val score = (partial * invDen).coerceIn(-1.0, 1.0)
                    if (score >= floor) {
                        cands += Candidate(x, y, score)
                    }
                }
            }
            stats?.let {
                it.coarseCandidates = cands.size.toLong()
                it.pruned = pruned
                it.refinedPositions = 0
            }
            if (cands.isEmpty()) return null
            selectPeaks(cands, tw, th, COARSE_KEEP)
        }

        // ---------- 逐层细化 ----------
        for (li in 1 until template.levels.size) {
            val lvl = template.levels[li]
            val img = regionByScale.getValue(lvl.scale)
            val rw = img.width
            val rh = img.height
            val tw = lvl.width
            val th = lvl.height
            val n = lvl.n
            if (tw > rw || th > rh) return null
            val px = img.pixels
            val b = lvl.b
            val st = lvl.suffixEnergy[0]
            val off = IntArray(n) { lvl.oy[it] * rw + lvl.ox[it] }
            val maxX = rw - tw
            val maxY = rh - th
            val next = ArrayList<Candidate>(current.size)
            for (c in current) {
                if (stopRequested()) return null
                val cx = c.x * 2
                val cy = c.y * 2
                val x0 = max(0, cx - REFINE_RADIUS)
                val x1 = min(maxX, cx + REFINE_RADIUS)
                val y0 = max(0, cy - REFINE_RADIUS)
                val y1 = min(maxY, cy + REFINE_RADIUS)
                if (x0 > x1 || y0 > y1) continue
                var best: Candidate? = null
                for (y in y0 .. y1) {
                    if (stopRequested()) return null
                    val baseRow = y * rw
                    for (x in x0 .. x1) {
                        if (stopRequested()) return null
                        val base = baseRow + x
                        var sumI = 0L
                        var sumI2 = 0L
                        var num = 0.0
                        for (k in 0 until n) {
                            val v = px[base + off[k]]
                            sumI += v
                            sumI2 += v * v
                            num += v * b[k]
                        }
                        val sumD = sumI.toDouble()
                        val sa = sumI2 - sumD * sumD / n
                        if (sa <= 1e-6) continue
                        val score = num / sqrt(sa * st)
                        if (best == null || score > best.score) {
                            best = Candidate(x, y, score)
                        }
                        stats?.let { it.refinedPositions++ }
                    }
                }
                if (best != null) next += best
            }
            if (next.isEmpty()) return null
            current = selectPeaks(next, tw, th, COARSE_KEEP)
        }

        val best = current.firstOrNull() ?: return null
        return if (best.score >= thr - 1e-12) MatchResult(best.x, best.y, best.score) else null
    }
}

/**
 * 自实现 SAD：score = 1 - Σ|I-T| / (N * 255)，范围 [0,1]，越大越像。
 * 对亮度线性变化敏感（这正是要对比的弱点）。
 *
 * 同样使用由粗到精金字塔：粗层误差预算分支定界收集候选（floor=0.50），
 * 逐层 ±2px 细化，最细层用原始像素计算精确 SAD score。
 * 命中语义：score ≥ threshold 才算命中；返回命中中 score 最大的一个，未命中返回 null。
 */
internal class SadMatcher {
    fun find(
        region: GrayImage,
        template: PreparedTemplate,
        threshold: Double,
        stats: SearchStats? = null,
        stopRequested: () -> Boolean = { false },
    ): MatchResult? {
        val full = template.levels.last()
        if (full.width > region.width || full.height > region.height) return null
        val thr = threshold.coerceIn(0.0, 1.0)

        val regionByScale = HashMap<Int, GrayImage>(template.levels.size * 2)
        var reg = region
        var scale = 1
        regionByScale[1] = region
        val maxScale = template.levels.first().scale
        while (scale < maxScale) {
            reg = downsample2(reg)
            scale *= 2
            regionByScale[scale] = reg
        }

        // ---------- 最粗层全图搜索 ----------
        var current: List<Candidate> = run {
            val lvl = template.levels.first()
            val img = regionByScale.getValue(lvl.scale)
            val rw = img.width
            val rh = img.height
            val tw = lvl.width
            val th = lvl.height
            val n = lvl.n
            if (tw > rw || th > rh) return null
            val px = img.pixels
            val t = lvl.sadPixels
            val off = IntArray(n) { lvl.oy[it] * rw + lvl.ox[it] }
            val maxX = rw - tw
            val maxY = rh - th
            val floor = SAD_COARSE_FLOOR
            val fullRange = n * 255.0
            val budget = (1.0 - floor) * fullRange + 1e-9
            val cands = ArrayList<Candidate>(256)
            var pruned = 0L
            for (y in 0 .. maxY) {
                if (stopRequested()) return null
                val baseRow = y * rw
                for (x in 0 .. maxX) {
                    if ((x and 63) == 0 && stopRequested()) return null
                    val base = baseRow + x
                    var err = 0.0
                    var k = 0
                    var cp = 0
                    var prunedHere = false
                    while (k < n) {
                        val next = if (cp < SAD_CHECKPOINTS.size) min(SAD_CHECKPOINTS[cp], n) else n
                        while (k < next) {
                            err += abs(px[base + off[k]] - t[k])
                            k++
                        }
                        if (next >= n) break
                        cp++
                        if (err > budget) {
                            prunedHere = true
                            break
                        }
                    }
                    if (prunedHere) {
                        pruned++
                        continue
                    }
                    val score = 1.0 - err / fullRange
                    if (score >= floor) {
                        cands += Candidate(x, y, score)
                    }
                }
            }
            stats?.let {
                it.coarseCandidates = cands.size.toLong()
                it.pruned = pruned
                it.refinedPositions = 0
            }
            if (cands.isEmpty()) return null
            selectPeaks(cands, tw, th, COARSE_KEEP)
        }

        // ---------- 逐层细化 ----------
        for (li in 1 until template.levels.size) {
            val lvl = template.levels[li]
            val img = regionByScale.getValue(lvl.scale)
            val rw = img.width
            val rh = img.height
            val tw = lvl.width
            val th = lvl.height
            val n = lvl.n
            if (tw > rw || th > rh) return null
            val px = img.pixels
            val t = lvl.sadPixels
            val off = IntArray(n) { lvl.oy[it] * rw + lvl.ox[it] }
            val maxX = rw - tw
            val maxY = rh - th
            val fullRange = n * 255.0
            val next = ArrayList<Candidate>(current.size)
            for (c in current) {
                if (stopRequested()) return null
                val cx = c.x * 2
                val cy = c.y * 2
                val x0 = max(0, cx - REFINE_RADIUS)
                val x1 = min(maxX, cx + REFINE_RADIUS)
                val y0 = max(0, cy - REFINE_RADIUS)
                val y1 = min(maxY, cy + REFINE_RADIUS)
                if (x0 > x1 || y0 > y1) continue
                var best: Candidate? = null
                for (y in y0 .. y1) {
                    if (stopRequested()) return null
                    val baseRow = y * rw
                    for (x in x0 .. x1) {
                        if (stopRequested()) return null
                        val base = baseRow + x
                        var err = 0
                        for (k in 0 until n) {
                            err += abs(px[base + off[k]] - t[k])
                        }
                        val score = 1.0 - err / fullRange
                        if (best == null || score > best.score) {
                            best = Candidate(x, y, score)
                        }
                        stats?.let { it.refinedPositions++ }
                    }
                }
                if (best != null) next += best
            }
            if (next.isEmpty()) return null
            current = selectPeaks(next, tw, th, COARSE_KEEP)
        }

        val best = current.firstOrNull() ?: return null
        return if (best.score >= thr - 1e-12) MatchResult(best.x, best.y, best.score) else null
    }
}
