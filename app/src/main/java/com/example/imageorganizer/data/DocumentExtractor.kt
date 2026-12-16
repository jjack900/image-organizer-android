package com.example.imageorganizer.data

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.provider.DocumentsContract
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream

/**
 * 文档内嵌图片提取器。
 * - docx / xlsx / pptx：OOXML 本质是 ZIP，媒体文件在 word/media、xl/media、ppt/media 下，直接读出即可（无损原图）。
 * - pdf：Android 无公开 API 抽内嵌位图，采用 PdfRenderer 逐页渲染为 JPEG（限分辨率防 OOM）。
 * 输出写入用户通过 SAF 授权的目录树 Uri。
 */
object DocumentExtractor {

    data class ExtractedImage(val name: String, val sizeBytes: Long)

    /** 提取结果 */
    data class Outcome(
        val documentName: String,
        val images: List<ExtractedImage>,
        val folderName: String = "",
        val error: String? = null
    )

    val SUPPORTED = setOf("docx", "xlsx", "pptx", "pdf")

    private val MEDIA_PREFIXES = listOf("word/media/", "xl/media/", "ppt/media/")

    fun isSupported(name: String): Boolean =
        name.substringAfterLast('.', "").lowercase() in SUPPORTED

    /**
     * 把文档里的图片提取到 [targetTreeUri] 目录下新建的子文件夹。
     * 子文件夹名 = 文档名（去扩展名）+ 时间戳，避免多次提取互相覆盖。
     */
    fun extract(
        context: Context,
        sourceUri: Uri,
        documentName: String,
        targetTreeUri: Uri
    ): Outcome {
        val ext = documentName.substringAfterLast('.', "").lowercase()
        val base = documentName.substringBeforeLast('.', documentName)
            .replace(Regex("[^\\w\\u4e00-\\u9fff._-]"), "_")
        val folderName = "${base}_${System.currentTimeMillis()}"
        return try {
            val resolver = context.contentResolver
            val outDir = createDir(resolver, targetTreeUri, folderName)
                ?: return Outcome(documentName, emptyList(), folderName, "无法在目标目录创建子文件夹")

            val images = when (ext) {
                "docx", "xlsx", "pptx" -> extractOoxml(resolver, sourceUri, outDir)
                "pdf" -> extractPdf(resolver, sourceUri, outDir)
                else -> return Outcome(documentName, emptyList(), folderName, "不支持的格式：$ext")
            }
            Outcome(documentName, images, folderName, if (images.isEmpty()) "未找到内嵌图片" else null)
        } catch (e: Exception) {
            Outcome(documentName, emptyList(), folderName, "提取失败：${e.message}")
        }
    }

    /** 从 OOXML(ZIP) 中读媒体条目，原样写出（不重新编码，保持清晰度）。 */
    private fun extractOoxml(
        resolver: ContentResolver,
        sourceUri: Uri,
        outDir: Uri
    ): List<ExtractedImage> {
        val result = mutableListOf<ExtractedImage>()
        val seen = mutableSetOf<String>()
        resolver.openInputStream(sourceUri)?.use { input ->
            ZipInputStream(input).use { zis ->
                var entry: ZipEntry?
                while (zis.nextEntry.also { entry = it } != null) {
                    val e = entry ?: continue
                    if (e.isDirectory) continue
                    if (!MEDIA_PREFIXES.any { e.name.startsWith(it) }) continue
                    val rawName = e.name.substringAfterLast('/')
                    if (rawName.isBlank()) continue
                    // 同名文件加序号，避免 word/media/image1.png 与 ppt/media/image1.png 冲突。
                    var name = rawName
                    var n = 1
                    while (name in seen) {
                        val dot = rawName.lastIndexOf('.')
                        name = if (dot > 0) "${rawName.substring(0, dot)}_$n${rawName.substring(dot)}"
                               else "${rawName}_$n"
                        n++
                    }
                    seen.add(name)
                    val bytes = zis.readBytes()
                    writeBytes(resolver, outDir, name, guessMime(name), bytes)
                    result += ExtractedImage(name, bytes.size.toLong())
                }
            }
        }
        return result
    }

    /** 逐页渲染 PDF 为 JPEG。最长边限制 2000px，避免高分辨率 PDF 撑爆内存。 */
    private fun extractPdf(
        resolver: ContentResolver,
        sourceUri: Uri,
        outDir: Uri
    ): List<ExtractedImage> {
        val result = mutableListOf<ExtractedImage>()
        val pfd = resolver.openFileDescriptor(sourceUri, "r") ?: return result
        pfd.use {
            val renderer = PdfRenderer(pfd)
            try {
                for (i in 0 until renderer.pageCount) {
                    val page = renderer.openPage(i)
                    val scale = minOf(1f, 2000f / maxOf(page.width, page.height, 1))
                    val w = maxOf(1, (page.width * scale).toInt())
                    val h = maxOf(1, (page.height * scale).toInt())
                    val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    try {
                        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        val bos = ByteArrayOutputStream()
                        bitmap.compress(Bitmap.CompressFormat.JPEG, 88, bos)
                        val bytes = bos.toByteArray()
                        val name = "page_${String.format("%03d", i + 1)}.jpg"
                        writeBytes(resolver, outDir, name, "image/jpeg", bytes)
                        result += ExtractedImage(name, bytes.size.toLong())
                    } finally {
                        bitmap.recycle()
                        page.close()
                    }
                }
            } finally {
                renderer.close()
            }
        }
        return result
    }

    private fun createDir(resolver: ContentResolver, treeUri: Uri, name: String): Uri? = try {
        val parent = DocumentsContract.buildDocumentUriUsingTree(
            treeUri,
            DocumentsContract.getTreeDocumentId(treeUri)
        )
        DocumentsContract.createDocument(
            resolver, parent, DocumentsContract.Document.MIME_TYPE_DIR, name
        )
    } catch (e: Exception) {
        null
    }

    private fun writeBytes(
        resolver: ContentResolver,
        dir: Uri,
        name: String,
        mime: String,
        bytes: ByteArray
    ) {
        val file = DocumentsContract.createDocument(resolver, dir, mime, name)
            ?: throw IllegalStateException("无法创建文件：$name")
        resolver.openOutputStream(file)?.use { it.write(bytes) }
            ?: throw IllegalStateException("无法写入文件：$name")
    }

    private fun guessMime(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "gif" -> "image/gif"
        "bmp" -> "image/bmp"
        "webp" -> "image/webp"
        "svg" -> "image/svg+xml"
        "emf", "wmf" -> "image/x-wmf"
        else -> "application/octet-stream"
    }
}
