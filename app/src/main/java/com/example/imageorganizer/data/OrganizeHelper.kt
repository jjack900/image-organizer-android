package com.example.imageorganizer.data

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import com.example.imageorganizer.model.ImageItem
import java.util.Locale

/**
 * 把用户勾选的图片写入 SAF 授权目录。
 *
 * 复制：目标目录新建子文件夹，逐张按原文件名写入。
 * 移动：写入成功后把原图移入 App 回收站（可恢复，不做永久删除）。
 */
object OrganizeHelper {

    enum class Mode { COPY, MOVE }

    data class Result(
        val success: Int,
        val failed: Int,
        val folderName: String,
        val error: String? = null,
        /** 移动模式：已成功复制、等待系统确认删除的原图 Uri */
        val movedUris: List<Uri> = emptyList()
    )

    fun organize(
        context: Context,
        images: List<ImageItem>,
        treeUri: Uri,
        mode: Mode,
        folderName: String
    ): Result {
        val resolver = context.contentResolver
        val folder = sanitizeFolder(folderName)
        val parent = DocumentsContract.buildDocumentUriUsingTree(
            treeUri,
            DocumentsContract.getTreeDocumentId(treeUri)
        )
        val dir = try {
            DocumentsContract.createDocument(
                resolver,
                parent,
                DocumentsContract.Document.MIME_TYPE_DIR,
                folder
            ) ?: return Result(0, images.size, folder, "无法在目标目录创建子文件夹")
        } catch (e: Exception) {
            return Result(0, images.size, folder, "无法在目标目录创建子文件夹：${e.message}")
        }

        var success = 0
        var failed = 0
        val usedNames = HashSet<String>()
        val movedUris = ArrayList<Uri>()
        for (image in images) {
            var doc: Uri? = null
            try {
                val name = uniqueName(sanitize(image.displayName), usedNames)
                usedNames.add(name)
                doc = DocumentsContract.createDocument(resolver, dir, mimeFor(name), name)
                    ?: throw IllegalStateException("无法创建目标文件")

                resolver.openOutputStream(doc)?.use { out ->
                    resolver.openInputStream(image.uri)?.use { input ->
                        input.copyTo(out, 64 * 1024)
                    } ?: throw IllegalStateException("无法读取原图")
                } ?: throw IllegalStateException("无法写入目标文件")

                if (mode == Mode.MOVE) {
                    movedUris.add(image.uri)
                }
                success++
            } catch (e: Exception) {
                failed++
                if (doc != null) {
                    try {
                        DocumentsContract.deleteDocument(resolver, doc)
                    } catch (_: Exception) {
                    }
                }
            }
        }
        return Result(success, failed, folder, movedUris = movedUris)
    }

    private fun sanitizeFolder(name: String): String {
        val safe = name.trim().replace(Regex("[\\\\/:*?\"<>|]"), "_")
        return if (safe.isEmpty()) "相册" else safe
    }

    private fun sanitize(name: String): String {
        val safe = name.replace(Regex("[^A-Za-z0-9._\\-()（）\\u4e00-\\u9fa5 ]"), "_").trim()
        return if (safe.isEmpty()) "image.jpg" else safe
    }

    private fun uniqueName(base: String, used: Set<String>): String {
        if (base !in used) return base
        val dot = base.lastIndexOf('.')
        var i = 1
        while (true) {
            val candidate = if (dot > 0) {
                "${base.substring(0, dot)}_$i${base.substring(dot)}"
            } else {
                "${base}_$i"
            }
            if (candidate !in used) return candidate
            i++
        }
    }

    private fun mimeFor(name: String): String = when (
        name.substringAfterLast('.', "").lowercase(Locale.getDefault())
    ) {
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "gif" -> "image/gif"
        "webp" -> "image/webp"
        "bmp" -> "image/bmp"
        "heic", "heif" -> "image/heic"
        "tif", "tiff" -> "image/tiff"
        else -> "image/*"
    }
}
