package com.example.imageorganizer.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.example.imageorganizer.model.ImageItem
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 零模型摄影画质评分：只解码小尺寸缩略图，计算清晰度、曝光、对比度、色彩、
 * 分辨率与压缩信息量，在「同大小 / 相似图片」组内做相对比较，给出建议保留项。
 *
 * 所有指标均可解释、可核对；不做主观美学判断，也不替用户自动删除。
 */
object QualityScorer {

    private const val CACHE_PREFS = "compare_cache"
    private const val CACHE_KEY = "quality_cache_v1"
    private const val MAX_PER_GROUP = 24

    data class RawMetrics(
        val sharpness: Float,   // 0..100 梯度能量
        val exposure: Float,    // 0..100 亮度与过曝欠曝
        val contrast: Float,    // 0..100 灰度标准差
        val color: Float,       // 0..100 色彩与偏色
        val megapixels: Float,  // 实际像素数（百万）
        val bitsPerPixel: Float // 每像素字节密度，反映压缩程度
    )

    data class ScoredImage(
        val item: ImageItem,
        val score: Int,
        val sharpness: Int,
        val exposure: Int,
        val contrast: Int,
        val color: Int,
        val detail: Int,
        val isRecommended: Boolean
    )

    data class GroupQuality(
        val key: String,
        val scored: List<ScoredImage>,
        val recommendedIds: Set<Long>,
        val ambiguous: Boolean,
        val lowQuality: Boolean,
        val reason: String
    ) {
        val best: ScoredImage? get() = scored.maxByOrNull { it.score }
        val deleteCandidates: List<Long>
            get() = scored.filterNot { it.item.id in recommendedIds }.map { it.item.id }
    }

    /** 与 CompareScreen 的指纹算法保持一致，供缓存键复用。 */
    fun fingerprintOf(img: ImageItem): Long {
        var h = -0x340d631b7bdddcdbL
        for (ch in "${img.displayName}|${img.size}|${img.dateAdded}|${img.width}|${img.height}") {
            h = h xor ch.code.toLong()
            h *= 0x100000001b3L
        }
        return h
    }

    fun groupKey(images: List<ImageItem>): String =
        images.map { it.id }.sorted().joinToString(",")

    /** 计算单张图片的原始客观指标；解码失败返回 null。 */
    fun analyze(context: Context, item: ImageItem): RawMetrics? {
        val bmp = decode(context, item.uri, 320) ?: return null
        return try {
            val w = bmp.width
            val h = bmp.height
            if (w < 4 || h < 4) return null
            val pixels = IntArray(w * h)
            bmp.getPixels(pixels, 0, w, 0, 0, w, h)
            val gray = FloatArray(w * h)
            var sumL = 0.0
            var sumL2 = 0.0
            var sumR = 0.0
            var sumG = 0.0
            var sumB = 0.0
            var sumSat = 0.0
            var clipped = 0
            for (i in pixels.indices) {
                val p = pixels[i]
                val r = (p ushr 16) and 0xFF
                val g = (p ushr 8) and 0xFF
                val b = p and 0xFF
                val l = 0.299 * r + 0.587 * g + 0.114 * b
                gray[i] = l.toFloat()
                sumL += l
                sumL2 += l * l
                sumR += r
                sumG += g
                sumB += b
                sumSat += (maxOf(r, g, b) - minOf(r, g, b)) / 255.0
                if (l > 249 || l < 6) clipped++
            }
            val n = pixels.size
            val meanL = sumL / n
            val stdL = kotlin.math.sqrt((sumL2 / n - meanL * meanL).coerceAtLeast(0.0))
            val clipRatio = clipped.toDouble() / n

            // 清晰度：水平/垂直相邻像素梯度均值（对缩放后的缩略图尺度稳定）
            var gradSum = 0.0
            var pairs = 0
            for (y in 0 until h) {
                val row = y * w
                for (x in 0 until w) {
                    if (x + 1 < w) {
                        gradSum += abs(gray[row + x + 1] - gray[row + x]).toDouble()
                        pairs++
                    }
                    if (y + 1 < h) {
                        gradSum += abs(gray[row + w + x] - gray[row + x]).toDouble()
                        pairs++
                    }
                }
            }
            val meanGrad = if (pairs > 0) gradSum / pairs else 0.0

            val sharpness = (meanGrad * 5.2).toFloat().coerceIn(0f, 100f)
            val exposure = (100.0 - abs(meanL - 128.0) * 0.45 - clipRatio * 160.0)
                .toFloat().coerceIn(0f, 100f)
            val contrast = (stdL * 260.0).toFloat().coerceIn(0f, 100f)
            val meanR = sumR / n
            val meanG = sumG / n
            val meanB = sumB / n
            val cast = (abs(meanR - meanG) + abs(meanG - meanB) + abs(meanR - meanB)) / 3.0 / 255.0
            val color = (100.0 - cast * 190.0 + (sumSat / n) * 30.0).toFloat().coerceIn(0f, 100f)
            val mp = item.width.toFloat() * item.height.toFloat() / 1_000_000f
            val bpp = item.size.toFloat() * 8f / (item.width.toFloat() * item.height.toFloat()).coerceAtLeast(1f)

            RawMetrics(sharpness, exposure, contrast, color, mp, bpp)
        } finally {
            bmp.recycle()
        }
    }

    /**
     * 组内相对评分：只评分前 [MAX_PER_GROUP] 张，防止异常巨大的同大小组一次性解码过多。
     * 分数差距很小或整组都很差时会标记出来，避免强行推荐。
     */
    fun evaluateGroup(context: Context, key: String, items: List<ImageItem>, cache: MutableMap<Long, RawMetrics>): GroupQuality {
        val subset = items.take(MAX_PER_GROUP)
        val rawList = ArrayList<Pair<ImageItem, RawMetrics>>(subset.size)
        for (item in subset) {
            val fp = fingerprintOf(item)
            val raw = cache[fp] ?: analyze(context, item)?.also { cache[fp] = it }
            if (raw != null) rawList.add(item to raw)
        }
        if (rawList.isEmpty()) {
            return GroupQuality(key, emptyList(), emptySet(), true, true, "无法分析这组图片")
        }
        val maxMp = rawList.maxOf { it.second.megapixels }.coerceAtLeast(0.01f)
        val maxBpp = rawList.maxOf { it.second.bitsPerPixel }.coerceAtLeast(0.01f)
        val avgScore = rawList.map { (_, m) ->
            0.36f * m.sharpness + 0.20f * m.exposure + 0.14f * m.contrast + 0.10f * m.color +
                0.20f * (0.45f * (m.megapixels / maxMp) * 100f + 0.55f * (m.bitsPerPixel / maxBpp) * 100f)
        }.average()

        val scored = rawList.map { (item, m) ->
            val detail = (0.45f * (m.megapixels / maxMp) * 100f + 0.55f * (m.bitsPerPixel / maxBpp) * 100f)
                .coerceIn(0f, 100f)
            val total = (0.36f * m.sharpness + 0.20f * m.exposure + 0.14f * m.contrast +
                0.10f * m.color + 0.20f * detail).roundToInt().coerceIn(0, 100)
            ScoredImage(
                item = item,
                score = total,
                sharpness = m.sharpness.roundToInt(),
                exposure = m.exposure.roundToInt(),
                contrast = m.contrast.roundToInt(),
                color = m.color.roundToInt(),
                detail = detail.roundToInt(),
                isRecommended = false
            )
        }.sortedByDescending { it.score }

        val best = scored.first()
        val second = scored.getOrNull(1)
        val margin = best.score - (second?.score ?: best.score)
        val ambiguous = second != null && margin < 4 && scored.size > 1
        val lowQuality = best.score < 52
        val recommended = if (ambiguous) emptySet() else setOf(best.item.id)
        val finalScored = scored.map { it.copy(isRecommended = it.item.id in recommended) }

        val reason = buildReason(best, scored, ambiguous, lowQuality, maxMp, maxBpp)
        return GroupQuality(
            key = key,
            scored = finalScored,
            recommendedIds = recommended,
            ambiguous = ambiguous,
            lowQuality = lowQuality,
            reason = reason
        )
    }

    private fun buildReason(
        best: ScoredImage,
        all: List<ScoredImage>,
        ambiguous: Boolean,
        lowQuality: Boolean,
        maxMp: Float,
        maxBpp: Float
    ): String {
        if (ambiguous) return "组内画质接近，建议按构图人工选择"
        if (lowQuality) return "整组画质偏低，建议保留综合分最高的 ${best.score} 分这张"
        val others = all.drop(1)
        if (others.isEmpty()) return "综合分 ${best.score}"
        val avgSharp = others.map { it.sharpness }.average()
        val parts = ArrayList<String>()
        if (avgSharp > 0 && best.sharpness > avgSharp * 1.08) {
            val pct = ((best.sharpness / avgSharp - 1) * 100).roundToInt()
            parts.add("清晰度领先 $pct%")
        }
        val avgExpo = others.map { it.exposure }.average()
        if (best.exposure >= avgExpo + 8) parts.add("曝光更均衡")
        val bestItem = best.item
        val mp = bestItem.width.toFloat() * bestItem.height.toFloat() / 1_000_000f
        if (mp >= maxMp * 0.98f && maxMp > 1f) parts.add("${bestItem.dimensions} 原尺寸")
        val bpp = bestItem.size.toFloat() * 8f / (bestItem.width.toFloat() * bestItem.height.toFloat()).coerceAtLeast(1f)
        if (bpp >= maxBpp * 0.95f && others.any { o ->
                val ob = o.item.size.toFloat() * 8f / (o.item.width.toFloat() * o.item.height.toFloat()).coerceAtLeast(1f)
                ob < bpp * 0.82f
            }) parts.add("压缩更少")
        if (parts.isEmpty()) parts.add("综合分最高 ${best.score}")
        return "建议保留：${parts.take(3).joinToString(" · ")}"
    }

    fun loadCache(context: Context): HashMap<Long, RawMetrics> {
        val raw = context.getSharedPreferences(CACHE_PREFS, Context.MODE_PRIVATE)
            .getString(CACHE_KEY, null) ?: return HashMap()
        val map = HashMap<Long, RawMetrics>()
        try {
            for (entry in raw.split(';')) {
                if (entry.length < 5) continue
                val sep = entry.indexOf(':')
                if (sep <= 0) continue
                val v = entry.substring(sep + 1).split(',')
                if (v.size != 6) continue
                val fp = java.lang.Long.parseUnsignedLong(entry.substring(0, sep), 16)
                map[fp] = RawMetrics(
                    v[0].toFloat(), v[1].toFloat(), v[2].toFloat(),
                    v[3].toFloat(), v[4].toFloat(), v[5].toFloat()
                )
            }
        } catch (_: Exception) {
            map.clear()
        }
        return map
    }

    /** 只保存仍在库中的指纹，缓存自动剪枝。 */
    fun saveCache(context: Context, currentFps: Collection<Long>, cache: Map<Long, RawMetrics>) {
        val sb = StringBuilder(currentFps.size * 40)
        for (fp in currentFps) {
            val m = cache[fp] ?: continue
            sb.append(java.lang.Long.toHexString(fp)).append(':')
                .append(String.format(java.util.Locale.US, "%.1f,%.1f,%.1f,%.1f,%.3f,%.3f",
                    m.sharpness, m.exposure, m.contrast, m.color, m.megapixels, m.bitsPerPixel))
                .append(';')
        }
        context.getSharedPreferences(CACHE_PREFS, Context.MODE_PRIVATE)
            .edit().putString(CACHE_KEY, sb.toString()).apply()
    }

    private fun decode(context: Context, uri: Uri, maxSide: Int): Bitmap? {
        return try {
            val resolver = context.contentResolver
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            val w = bounds.outWidth
            val h = bounds.outHeight
            if (w <= 0 || h <= 0) return null
            var sample = 1
            while (w / (sample * 2) >= maxSide && h / (sample * 2) >= maxSide) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        } catch (_: Exception) {
            null
        }
    }
}
