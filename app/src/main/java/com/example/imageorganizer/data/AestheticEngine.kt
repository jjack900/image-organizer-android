package com.example.imageorganizer.data

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.example.imageorganizer.model.ImageItem
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 出行片段的 AI 美学评分（NIMA MobileNet，Apache-2.0，离线 ONNX）。
 *
 * 输入：NCHW RGB 224×224，像素归一化到 [-1, 1]；输出：10 档审美概率，
 * 取期望值得到 1..10 分。仅用于旅行照片的「美学精选」筛选参考，
 * 与对比页的客观画质指标完全独立。
 */
object AestheticEngine {

    private const val MODEL_PATH = "aesthetic/nima_mobile.onnx"
    private const val CACHE_PREFS = "classify_cache"
    private const val CACHE_KEY = "aesthetic_nima_v1"
    private const val SIZE = 224
    private const val MAX_PER_SEGMENT = 24

    @Volatile
    private var session: OrtSession? = null
    private var loadError: String? = null

    /** 懒加载一次 ORT 会话，失败时记录错误并允许重试。 */
    @Synchronized
    private fun getSession(context: Context): OrtSession? {
        session?.let { return it }
        return try {
            val env = OrtEnvironment.getEnvironment()
            val opts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(2)
                setInterOpNumThreads(1)
            }
            val bytes = context.assets.open(MODEL_PATH).use { it.readBytes() }
            session = env.createSession(bytes, opts)
            loadError = null
            session
        } catch (e: Exception) {
            loadError = e.message ?: "模型加载失败"
            null
        }
    }

    fun lastError(): String? = loadError

    /** 对单张图做美学评分，返回 1..10 分；无法读取或推理失败返回 null。 */
    fun score(context: Context, item: ImageItem): Float? {
        val sess = getSession(context) ?: return null
        val bmp = decodeCenterCrop(context, item.uri, SIZE) ?: return null
        return try {
            val pixels = IntArray(SIZE * SIZE)
            bmp.getPixels(pixels, 0, SIZE, 0, 0, SIZE, SIZE)
            val data = FloatArray(3 * SIZE * SIZE)
            val plane = SIZE * SIZE
            for (i in pixels.indices) {
                val p = pixels[i]
                val r = ((p ushr 16) and 0xFF) / 255f * 2f - 1f
                val g = ((p ushr 8) and 0xFF) / 255f * 2f - 1f
                val b = (p and 0xFF) / 255f * 2f - 1f
                data[i] = r
                data[plane + i] = g
                data[2 * plane + i] = b
            }
            val env = OrtEnvironment.getEnvironment()
            OnnxTensor.createTensor(
                env, java.nio.FloatBuffer.wrap(data),
                longArrayOf(1, 3, SIZE.toLong(), SIZE.toLong())
            )
                .use { input ->
                    sess.run(mapOf("rgb" to input)).use { result ->
                        val outTensor = result[0] as OnnxTensor
                        val ratings = flatten(outTensor.value)
                        var mean = 0f
                        for (i in ratings.indices) mean += (i + 1) * ratings[i]
                        mean.coerceIn(1f, 10f)
                    }
                }
        } catch (e: Exception) {
            loadError = e.message ?: "推理失败"
            null
        } finally {
            bmp.recycle()
        }
    }

    fun loadCache(context: Context): HashMap<Long, Float> {
        val raw = context.getSharedPreferences(CACHE_PREFS, Context.MODE_PRIVATE)
            .getString(CACHE_KEY, null) ?: return HashMap()
        val map = HashMap<Long, Float>()
        try {
            for (entry in raw.split(';')) {
                val sep = entry.indexOf(':')
                if (sep <= 0) continue
                val fp = java.lang.Long.parseUnsignedLong(entry.substring(0, sep), 16)
                map[fp] = entry.substring(sep + 1).toFloat()
            }
        } catch (_: Exception) {
            map.clear()
        }
        return map
    }

    fun saveCache(context: Context, cache: Map<Long, Float>) {
        val sb = StringBuilder(cache.size * 24)
        for ((fp, v) in cache) {
            sb.append(java.lang.Long.toHexString(fp)).append(':')
                .append(String.format(java.util.Locale.US, "%.2f", v)).append(';')
        }
        context.getSharedPreferences(CACHE_PREFS, Context.MODE_PRIVATE)
            .edit().putString(CACHE_KEY, sb.toString()).apply()
    }

    /** 一段出行照片中挑美学最高分（至少 6.2 分且领先第二名 0.25 分才标「美学精选」）。 */
    fun highlightIds(scores: Map<Long, Float>, items: List<ImageItem>): Set<Long> {
        val ranked = items.mapNotNull { scores[it.id]?.let { s -> it.id to s } }
            .sortedByDescending { it.second }
        if (ranked.size < 2) return emptySet()
        val best = ranked.first()
        if (best.second < 6.2f || best.second - ranked[1].second < 0.25f) return emptySet()
        return setOf(best.first)
    }

    fun maxItemsPerSegment(): Int = MAX_PER_SEGMENT

    fun displayScore(score: Float): String = String.format(java.util.Locale.US, "%.1f", score)

    fun scoreToPercent(score: Float): Int = ((score - 1f) / 9f * 100f).roundToInt().coerceIn(0, 100)

    private fun flatten(value: Any): FloatArray {
        if (value is FloatArray) return value
        if (value is Array<*>) {
            var total = 0
            for (v in value) total += flatten(v ?: return FloatArray(0)).size
            val out = FloatArray(total)
            var pos = 0
            for (v in value) {
                val arr = flatten(v ?: return out)
                System.arraycopy(arr, 0, out, pos, arr.size)
                pos += arr.size
            }
            return out
        }
        return FloatArray(0)
    }

    /** 短边缩放到 224 后中心裁剪正方形，避免横向照片被压扁。 */
    private fun decodeCenterCrop(
        context: Context,
        uri: android.net.Uri,
        size: Int
    ): Bitmap? {
        return try {
            val resolver = context.contentResolver
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            val w = bounds.outWidth
            val h = bounds.outHeight
            if (w <= 0 || h <= 0) return null
            val minSide = minOf(w, h)
            var sample = 1
            while (minSide / (sample * 2) >= size) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            val src = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
                ?: return null
            val sw = src.width
            val sh = src.height
            val side = minOf(sw, sh)
            val left = (sw - side) / 2
            val top = (sh - side) / 2
            val cropped = Bitmap.createBitmap(src, left, top, side, side)
            if (cropped != src) src.recycle()
            if (cropped.width == size && cropped.height == size) cropped
            else {
                val scaled = Bitmap.createScaledBitmap(cropped, size, size, true)
                cropped.recycle()
                scaled
            }
        } catch (_: Exception) {
            null
        }
    }
}
