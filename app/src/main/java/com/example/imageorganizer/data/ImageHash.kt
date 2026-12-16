package com.example.imageorganizer.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.MediaStore

/**
 * Self-written perceptual hash utilities for image similarity comparison.
 * Supports aHash (average hash) and pHash (perceptual hash via DCT).
 */
object ImageHash {

    /** Hamming distance between two 64-bit hashes (single CPU instruction via bitCount). */
    fun hammingDistance(a: Long, b: Long): Int = java.lang.Long.bitCount(a xor b)

    /** Percentage similarity (0..100) from Hamming distance on 64-bit hash. */
    fun similarity(a: Long, b: Long): Int {
        val dist = hammingDistance(a, b)
        return (100 - (dist * 100 / 64)).coerceIn(0, 100)
    }

    /**
     * Compute aHash (average hash): downscale to 8×8 grayscale,
     * each bit = 1 if pixel > mean, else 0.
     */
    fun aHash(context: android.content.Context, uri: Uri): Long {
        var bmp = decodeSampledBitmap(context, uri, 8, 8) ?: return 0L
        if (bmp.width < 8 || bmp.height < 8) {
            val scaled = Bitmap.createScaledBitmap(bmp, 8, 8, true)
            bmp.recycle()
            bmp = scaled
        }
        val pixels = IntArray(64)
        bmp.getPixels(pixels, 0, 8, 0, 0, 8, 8)
        bmp.recycle()
        val grays = pixels.map { (it ushr 16) and 0xFF } // use R channel as gray approx
        val mean = grays.sum() / 64.0
        var hash = 0L
        for (i in 0 until 64) {
            if (grays[i] > mean) hash = hash or (1L shl (63 - i))
        }
        return hash
    }

    /**
     * Compute pHash (perceptual hash): downscale to 32×32 grayscale,
     * apply 2D DCT, take top-left 8×8 (skip DC), median threshold.
     * Returns null if the image cannot be decoded.
     */
    fun pHash(context: android.content.Context, uri: Uri): Long? {
        var bmp = decodeSampledBitmap(context, uri, 32, 32) ?: return null
        // 极小图片（宽或高 < 32）解码后不足 32×32，直接做 DCT 会数组越界闪退。
        // 统一放大到 32×32 再计算，保证矩阵尺寸固定。
        if (bmp.width < 32 || bmp.height < 32) {
            val scaled = Bitmap.createScaledBitmap(bmp, 32, 32, true)
            bmp.recycle()
            bmp = scaled
        }
        val gray = toGrayscaleMatrix(bmp) // 32×32 FloatArray
        bmp.recycle()
        val dct = dct2D(gray, 32)
        // Take top-left 8×8 (skip [0][0] DC term), flatten to 63 values
        val lowFreq = FloatArray(63)
        var idx = 0
        for (v in 0..7) {
            for (u in 0..7) {
                if (v == 0 && u == 0) continue
                lowFreq[idx++] = dct[v][u]
            }
        }
        // Median of 63 values
        val sorted = lowFreq.copyOf().also { java.util.Arrays.sort(it) }
        val median = sorted[31]
        var hash = 0L
        for (i in 0 until 63) {
            if (lowFreq[i] > median) hash = hash or (1L shl (62 - i))
        }
        // Set bit 63 to 0 (we have 63 meaningful bits, pad to 64)
        return hash
    }

    /** Decode a sampled-down bitmap from a content URI without loading full size. */
    private fun decodeSampledBitmap(
        context: android.content.Context,
        uri: Uri,
        reqW: Int,
        reqH: Int
    ): Bitmap? {
        return try {
            val resolver = context.contentResolver
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0) return null
            val sampleSize = calculateSampleSize(bounds.outWidth, bounds.outHeight, reqW, reqH)
            val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        } catch (e: Exception) {
            null
        }
    }

    private fun calculateSampleSize(w: Int, h: Int, reqW: Int, reqH: Int): Int {
        var sample = 1
        while (w / (sample * 2) >= reqW && h / (sample * 2) >= reqH) {
            sample *= 2
        }
        return sample
    }

    /** Convert bitmap to grayscale FloatArray (normalized 0..1). */
    private fun toGrayscaleMatrix(bmp: Bitmap): Array<FloatArray> {
        val w = bmp.width
        val h = bmp.height
        val pixels = IntArray(w * h)
        bmp.getPixels(pixels, 0, w, 0, 0, w, h)
        val matrix = Array(h) { FloatArray(w) }
        for (y in 0 until h) {
            for (x in 0 until w) {
                val p = pixels[y * w + x]
                val r = (p ushr 16) and 0xFF
                val g = (p ushr 8) and 0xFF
                val b = p and 0xFF
                matrix[y][x] = ((0.299 * r + 0.587 * g + 0.114 * b) / 255.0).toFloat()
            }
        }
        return matrix
    }

    /**
     * Simple 2D DCT-II implementation (no scaling factor normalization needed for hash).
     * Operates on a square N×N matrix, returns N×N FloatArray.
     */
    private fun dct2D(input: Array<FloatArray>, n: Int): Array<FloatArray> {
        val output = Array(n) { FloatArray(n) }
        // 1D DCT on rows
        val temp = Array(n) { FloatArray(n) }
        for (i in 0 until n) {
            dct1D(input[i], temp[i], n)
        }
        // 1D DCT on columns
        for (j in 0 until n) {
            val col = FloatArray(n) { i -> temp[i][j] }
            val out = FloatArray(n)
            dct1D(col, out, n)
            for (i in 0 until n) {
                output[i][j] = out[i]
            }
        }
        return output
    }

    /** 1D DCT-II: out[k] = sum_{n=0}^{N-1} in[n] * cos(pi*(2n+1)*k / (2N)) */
    private fun dct1D(input: FloatArray, output: FloatArray, n: Int) {
        val cosTable = cosTableFor(n)
        for (k in 0 until n) {
            var sum = 0.0f
            for (t in 0 until n) {
                sum += input[t] * cosTable[k][t]
            }
            output[k] = sum
        }
    }

    /** Cos tables are expensive to build (n² cos calls); cache one per size. */
    private val cosTables = HashMap<Int, Array<FloatArray>>()

    private fun cosTableFor(n: Int): Array<FloatArray> = synchronized(cosTables) {
        cosTables.getOrPut(n) {
            Array(n) { k ->
                FloatArray(n) { t -> Math.cos(Math.PI * (2 * t + 1) * k / (2.0 * n)).toFloat() }
            }
        }
    }
}
