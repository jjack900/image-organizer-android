package com.example.imageorganizer.data

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * OCR 入口（保持原 API 不变）。
 *
 * 引擎为随 APK 内置的 PP-OCRv4 ONNX 模型，完全离线、无需 Play 服务。
 * 对"白字黑描边/视频截图/艺术字"等场景比原 ML Kit 模型准确得多。
 */
object OcrEngine {

    suspend fun recognize(
        context: Context,
        uri: Uri,
        maxSide: Int = 2048
    ): Result<String> = withContext(Dispatchers.IO) {
        PpOcrEngine.recognize(context, uri, maxSide)
    }
}
