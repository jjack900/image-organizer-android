package com.example.imageorganizer.data

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 离线 OCR：PP-OCRv4（ONNX Runtime），模型与字符表随 assets 内置。
 *
 * 流程：DB 文本检测 -> 连通域/膨胀得到文本框 -> 逐框 crops -> CRNN 识别 -> CTC 贪心解码。
 * 相比原来的 ML Kit bundled 模型，对"白字黑描边 / 视频截图 / 艺术字"识别率高得多。
 */
object PpOcrEngine {

    private const val DET_MODEL = "ch_PP-OCRv4_det_infer.onnx"
    private const val REC_MODEL = "ch_PP-OCRv4_rec_infer.onnx"
    private const val CHAR_FILE = "character.txt"

    @Volatile
    private var ready = false
    private lateinit var env: OrtEnvironment
    private var detSession: OrtSession? = null
    private var recSession: OrtSession? = null
    private var chars: Array<String> = emptyArray()

    @Synchronized
    private fun ensure(context: Context) {
        if (ready) return
        env = OrtEnvironment.getEnvironment()
        val opts = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(4)
            setInterOpNumThreads(2)
        }
        detSession = env.createSession(
            context.assets.open("ocr/$DET_MODEL").use { it.readBytes() }, opts
        )
        recSession = env.createSession(
            context.assets.open("ocr/$REC_MODEL").use { it.readBytes() }, opts
        )
        val raw = context.assets.open("ocr/$CHAR_FILE").bufferedReader().useLines { it.toList() }
        // 下标 0 是 CTC blank，1..raw.size 是字符表，末尾补一个空格（与 PaddleOCR 一致）
        chars = arrayOf("") + raw + arrayOf(" ")
        ready = true
    }

    /** 从 Uri 识别文字；返回按版面顺序拼接的文本。 */
    fun recognize(context: Context, uri: Uri, maxSide: Int = 2000): Result<String> = runCatching {
        ensure(context)
        val bitmap = decodeScaled(context, uri, maxSide)
            ?: throw IllegalArgumentException("无法读取图片")
        try {
            val boxes = detect(bitmap)
            val lines = ArrayList<Pair<Int, String>>(boxes.size)
            for (box in boxes) {
                val (text, conf) = recognizeLine(bitmap, box)
                if (text.isNotBlank() && conf >= 0.40f) lines.add(box.y0 to text)
            }
            lines.sortBy { it.first }
            lines.joinToString("\n") { it.second }
        } finally {
            bitmap.recycle()
        }
    }

    private data class Box(val x0: Int, val y0: Int, val x1: Int, val y1: Int)

    /** DB 检测：resize 到 32 倍数 -> 二值化+膨胀 -> 连通域 -> 框回原图坐标。 */
    private fun detect(bmp: Bitmap): List<Box> {
        val session = detSession ?: return emptyList()
        val srcW = bmp.width
        val srcH = bmp.height
        val minSide = min(srcW, srcH)
        var ratio = if (minSide < 736) 736f / minSide else 1f
        var detW = (srcW * ratio / 32f).roundToInt() * 32
        var detH = (srcH * ratio / 32f).roundToInt() * 32
        val longest = max(detW, detH)
        if (longest > 2400) {
            val r = 2400f / longest
            detW = (detW * r / 32f).roundToInt() * 32
            detH = (detH * r / 32f).roundToInt() * 32
            ratio *= r
        }
        detW = max(32, detW)
        detH = max(32, detH)

        val scaled = Bitmap.createScaledBitmap(bmp, detW, detH, true)
        val pixels = IntArray(detW * detH)
        scaled.getPixels(pixels, 0, detW, 0, 0, detW, detH)
        scaled.recycle()

        val n = detW * detH
        val input = FloatArray(3 * n)
        for (i in pixels.indices) {
            val p = pixels[i]
            input[i] = ((p ushr 16) and 0xFF) / 127.5f - 1f
            input[n + i] = ((p ushr 8) and 0xFF) / 127.5f - 1f
            input[2 * n + i] = (p and 0xFF) / 127.5f - 1f
        }

        val tensor = OnnxTensor.createTensor(
            env, java.nio.FloatBuffer.wrap(input),
            longArrayOf(1, 3, detH.toLong(), detW.toLong())
        )
        val result = session.run(mapOf("x" to tensor))
        val outTensor = result[0] as OnnxTensor
        val shape = outTensor.info.shape
        val out = flatten(outTensor.value)
        result.close()
        tensor.close()
        val oh = if (shape.size > 2) shape[2].toInt() else detH
        val ow = if (shape.size > 3) shape[3].toInt() else detW
        if (out.size < oh * ow) return emptyList()

        val total = detW * detH
        val mask = BooleanArray(total) { i -> out[i] > 0.3f }
        // 2x2 膨胀：把断笔/相邻字连接成整行
        val dilated = BooleanArray(total)
        for (y in 0 until detH) {
            for (x in 0 until detW) {
                val i = y * detW + x
                if (mask[i] ||
                    (x + 1 < detW && mask[i + 1]) ||
                    (y + 1 < detH && mask[i + detW]) ||
                    (x + 1 < detW && y + 1 < detH && mask[i + detW + 1])
                ) dilated[i] = true
            }
        }

        val visited = BooleanArray(total)
        val queue = IntArray(total)
        val rawBoxes = ArrayList<Box>()
        for (seed in 0 until total) {
            if (!dilated[seed] || visited[seed]) continue
            var head = 0
            var tail = 0
            queue[tail++] = seed
            visited[seed] = true
            var x0 = detW
            var y0 = detH
            var x1 = 0
            var y1 = 0
            var count = 0
            var sum = 0f
            while (head < tail) {
                val p = queue[head++]
                val py = p / detW
                val px = p % detW
                count++
                sum += out[p]
                if (px < x0) x0 = px
                if (px > x1) x1 = px
                if (py < y0) y0 = py
                if (py > y1) y1 = py
                if (px > 0 && dilated[p - 1] && !visited[p - 1]) {
                    visited[p - 1] = true; queue[tail++] = p - 1
                }
                if (px + 1 < detW && dilated[p + 1] && !visited[p + 1]) {
                    visited[p + 1] = true; queue[tail++] = p + 1
                }
                if (py > 0 && dilated[p - detW] && !visited[p - detW]) {
                    visited[p - detW] = true; queue[tail++] = p - detW
                }
                if (py + 1 < detH && dilated[p + detW] && !visited[p + detW]) {
                    visited[p + detW] = true; queue[tail++] = p + detW
                }
            }
            if (count < 8) continue
            val score = sum / count
            if (score < 0.5f) continue
            val bw = x1 - x0 + 1
            val bh = y1 - y0 + 1
            val off = max(1, (min(bw, bh) * 1.6f / 2f).toInt())
            rawBoxes.add(
                Box(
                    max(0, x0 - off), max(0, y0 - off),
                    min(detW, x1 + off + 1), min(detH, y1 + off + 1)
                )
            )
        }

        // 同一行里被拆开的字符框合并成整行
        val sorted = rawBoxes.sortedWith(compareBy<Box> { it.y0 }.thenBy { it.x0 })
        val merged = ArrayList<Box>()
        for (b in sorted) {
            val last = merged.lastOrNull()
            if (last != null && verticalOverlap(last, b) > 0.5f && b.x0 - last.x1 < 24) {
                merged[merged.lastIndex] = Box(
                    min(last.x0, b.x0), min(last.y0, b.y0),
                    max(last.x1, b.x1), max(last.y1, b.y1)
                )
            } else {
                merged.add(b)
            }
        }

        val sx = srcW.toFloat() / detW
        val sy = srcH.toFloat() / detH
        return merged.mapNotNull { b ->
            val box = Box(
                (b.x0 * sx).toInt(), (b.y0 * sy).toInt(),
                (b.x1 * sx).toInt(), (b.y1 * sy).toInt()
            )
            if (box.x1 - box.x0 >= 10 && box.y1 - box.y0 >= 10) box else null
        }
    }

    private fun verticalOverlap(a: Box, b: Box): Float {
        val top = max(a.y0, b.y0)
        val bottom = min(a.y1, b.y1)
        if (bottom <= top) return 0f
        return (bottom - top).toFloat() / min(a.y1 - a.y0, b.y1 - b.y0)
    }

    /** CRNN 识别单行：resize 到 (48, W) -> 归一化 -> argmax -> CTC 贪心解码。 */
    private fun recognizeLine(bmp: Bitmap, box: Box): Pair<String, Float> {
        val session = recSession ?: return "" to 0f
        val x0 = box.x0.coerceIn(0, bmp.width - 1)
        val y0 = box.y0.coerceIn(0, bmp.height - 1)
        val x1 = box.x1.coerceIn(x0 + 1, bmp.width)
        val y1 = box.y1.coerceIn(y0 + 1, bmp.height)
        val w = x1 - x0
        val h = y1 - y0
        if (w < 4 || h < 4) return "" to 0f

        val crop = Bitmap.createBitmap(bmp, x0, y0, w, h)
        val targetW = max(320, ceil(48f * w / h).toInt()).coerceAtMost(1600)
        val resized = Bitmap.createScaledBitmap(crop, targetW, 48, true)
        crop.recycle()

        val pixels = IntArray(48 * targetW)
        resized.getPixels(pixels, 0, targetW, 0, 0, targetW, 48)
        resized.recycle()

        val n = 48 * targetW
        val input = FloatArray(3 * n)
        for (i in pixels.indices) {
            val p = pixels[i]
            input[i] = ((p ushr 16) and 0xFF) / 127.5f - 1f
            input[n + i] = ((p ushr 8) and 0xFF) / 127.5f - 1f
            input[2 * n + i] = (p and 0xFF) / 127.5f - 1f
        }

        val tensor = OnnxTensor.createTensor(
            env, java.nio.FloatBuffer.wrap(input),
            longArrayOf(1, 3, 48, targetW.toLong())
        )
        val result = session.run(mapOf("x" to tensor))
        val outTensor = result[0] as OnnxTensor
        val shape = outTensor.info.shape
        val data = flatten(outTensor.value)
        result.close()
        tensor.close()

        val steps = if (shape.size > 1) shape[1].toInt() else 0
        val classes = if (shape.size > 2) shape[2].toInt() else chars.size
        if (steps <= 0 || classes <= 0 || data.size < steps * classes) return "" to 0f

        val sb = StringBuilder()
        var prev = -1
        var confSum = 0f
        var confCount = 0
        for (s in 0 until steps) {
            var best = 0
            var bestVal = -1f
            val base = s * classes
            for (k in 0 until classes) {
                val v = data[base + k]
                if (v > bestVal) {
                    bestVal = v
                    best = k
                }
            }
            if (best != 0 && best != prev) sb.append(chars.getOrElse(best) { "" })
            if (best != 0) {
                confSum += bestVal
                confCount++
            }
            prev = best
        }
        val conf = if (confCount > 0) confSum / confCount else 0f
        return sb.toString().trim() to conf
    }

    /** 把 ONNX 的嵌套 Array<*> 输出展开成连续 FloatArray，同时兼容直接 FloatArray。 */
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

    /**
     * 按最长边等比缩小，避免超大图直接解码 OOM。
     *
     * 注意：相册/微信等来源的 content:// Uri，其流可能不支持 seek/mark-reset，
     * 直接用 BitmapFactory.decodeStream 会返回 null（预览能显示但 OCR 报「无法读取图片」）。
     * 另外 GetContent 的临时授权用完一次流后可能失效，开两次流第二次会失败。
     * 因此这里一次把 Uri 读进内存字节，再用 decodeByteArray 读取 bounds 和解码。
     */
    private fun decodeScaled(context: Context, uri: Uri, maxSide: Int): Bitmap? {
        val bytes = try {
            context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
        } catch (e: Exception) {
            null
        } ?: return null
        if (bytes.isEmpty()) return null

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sample = 1
        val longest = max(bounds.outWidth, bounds.outHeight)
        while (longest / (sample * 2) >= maxSide) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null

        val longestAfter = max(bmp.width, bmp.height)
        if (longestAfter > maxSide) {
            val ratio = maxSide.toFloat() / longestAfter
            val scaled = Bitmap.createScaledBitmap(
                bmp,
                max(1, (bmp.width * ratio).toInt()),
                max(1, (bmp.height * ratio).toInt()),
                true
            )
            bmp.recycle()
            return scaled
        }
        return bmp
    }
}
