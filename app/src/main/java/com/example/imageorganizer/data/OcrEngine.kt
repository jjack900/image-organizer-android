package com.example.imageorganizer.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.math.max

/**
 * 本地离线 OCR：ML Kit bundled 中文模型（含拉丁字母），无需联网、无需 Play 服务。
 * 中文模型对中英文混排文本都能识别。
 */
object OcrEngine {

    private val recognizer by lazy {
        TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    }

    /**
     * 从相册 Uri 识别文字。返回按版面顺序拼接的文本；无文字返回空文本。
     * 大图先按最长边采样到 [maxSide]，避免超大图 OOM。
     */
    suspend fun recognize(context: Context, uri: Uri, maxSide: Int = 2048): kotlin.Result<String> = runCatching {
        val bitmap = decodeScaled(context, uri, max_side = maxSide)
            ?: throw IllegalArgumentException("无法读取图片")
        try {
            val image = InputImage.fromBitmap(bitmap, 0)
            val text = suspendCoroutineTask(recognizer.process(image))
            formatText(text)
        } finally {
            bitmap.recycle()
        }
    }

    private suspend fun suspendCoroutineTask(
        task: com.google.android.gms.tasks.Task<com.google.mlkit.vision.text.Text>
    ): com.google.mlkit.vision.text.Text = suspendCancellableCoroutine { cont ->
        task.addOnSuccessListener { if (cont.isActive) cont.resume(it) }
        task.addOnFailureListener { e -> if (cont.isActive) cont.resumeWith(kotlin.Result.failure(e)) }
        task.addOnCanceledListener { if (cont.isActive) cont.cancel(CancellationException("OCR canceled")) }
    }

    private fun formatText(text: com.google.mlkit.vision.text.Text): String {
        // ML Kit 的 textBlocks 已按版面顺序，逐行拼接保留段落结构。
        val blocks = text.textBlocks
        if (blocks.isEmpty()) return ""
        return buildString {
            blocks.forEachIndexed { bi, block ->
                if (bi > 0) append("\n")
                block.lines.forEachIndexed { li, line ->
                    if (li > 0) append("\n")
                    append(line.text)
                }
            }
        }
    }

    /** 按最长边等比缩小，避免超大图直接解码 OOM。 */
    private fun decodeScaled(context: Context, uri: Uri, max_side: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, bounds)
        } ?: return null
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sample = 1
        val longest = max(bounds.outWidth, bounds.outHeight)
        while (longest / (sample * 2) >= max_side) sample *= 2

        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val bmp = context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, opts)
        } ?: return null

        // inSampleSize 是 2 的幂，可能仍略大于 max_side，再精确缩放一次。
        val longestAfter = max(bmp.width, bmp.height)
        if (longestAfter > max_side) {
            val ratio = max_side.toFloat() / longestAfter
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