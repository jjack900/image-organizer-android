package com.example.imageorganizer.data

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import com.example.imageorganizer.model.ImageItem
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/**
 * 把用户勾选的图片写入 SAF 授权目录。
 *
 * 复制：目标目录新建子文件夹，逐张按原文件名写入。
 * 移动：写入成功后由界面弹系统确认框删除原图（不是移入 App 回收站）。
 */
object OrganizeHelper {

    enum class Mode { COPY, MOVE }

    data class Result(
        val success: Int,
        val failed: Int,
        val folderName: String,
        val error: String? = null,
        /** 移动模式：已成功复制、等待系统确认删除的原图 Uri */
        val movedUris: List<Uri> = emptyList(),
        /** 按日期归档模式：实际生成的「年/月」目录列表 */
        val folders: List<String> = emptyList()
    ) {
        val total: Int get() = success + failed
    }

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
            if (copyOne(resolver, image, dir, usedNames)) {
                success++
                if (mode == Mode.MOVE) movedUris.add(image.uri)
            } else {
                failed++
            }
        }
        return Result(success, failed, folder, movedUris = movedUris)
    }

    /**
     * 按年份 / 月份归档：目标目录 / 根文件夹 / 年份 / 月份 / 图片，
     * 例如 按日期归档/2025/09/IMG_001.jpg。已存在的年/月目录会复用，不会重复创建。
     */
    fun organizeByDate(
        context: Context,
        images: List<ImageItem>,
        treeUri: Uri,
        mode: Mode,
        rootFolderName: String = "按日期归档"
    ): Result {
        val resolver = context.contentResolver
        val folder = sanitizeFolder(rootFolderName)
        val treeDocId = try {
            DocumentsContract.getTreeDocumentId(treeUri)
        } catch (e: Exception) {
            return Result(0, images.size, folder, "目标目录无效：${e.message}")
        }
        val parent = DocumentsContract.buildDocumentUriUsingTree(treeUri, treeDocId)
        val rootDir = findOrCreateDir(resolver, treeUri, parent, treeDocId, folder)
            ?: return Result(0, images.size, folder, "无法在目标目录创建「$folder」")

        val dirCache = HashMap<String, Uri>()
        dirCache[folder] = rootDir
        val usedByDir = HashMap<Uri, MutableSet<String>>()
        val usedFolders = LinkedHashSet<String>()
        var success = 0
        var failed = 0
        val movedUris = ArrayList<Uri>()

        for (image in images) {
            val (year, month) = yearMonthOf(image.dateAdded)
            val yearKey = "$folder/$year"
            val monthKey = "$yearKey/$month"
            try {
                val yearDir = dirCache[yearKey] ?: findOrCreateDir(
                    resolver, treeUri, rootDir, docIdOf(rootDir), year
                )?.also { dirCache[yearKey] = it }
                    ?: throw IllegalStateException("无法创建年份目录 $year")

                val monthDir = dirCache[monthKey] ?: findOrCreateDir(
                    resolver, treeUri, yearDir, docIdOf(yearDir), month
                )?.also { dirCache[monthKey] = it }
                    ?: throw IllegalStateException("无法创建月份目录 $month")

                val used = usedByDir.getOrPut(monthDir) { existingNames(resolver, treeUri, monthDir) }
                if (copyOne(resolver, image, monthDir, used)) {
                    success++
                    usedFolders.add("$year/$month")
                    if (mode == Mode.MOVE) movedUris.add(image.uri)
                } else {
                    failed++
                }
            } catch (e: Exception) {
                failed++
            }
        }
        return Result(
            success = success,
            failed = failed,
            folderName = folder,
            movedUris = movedUris,
            folders = usedFolders.toList()
        )
    }

    /** 返回「年份」「两位月份」；无有效日期时归入 未知日期/未分类。 */
    fun yearMonthOf(dateAddedSec: Long): Pair<String, String> {
        if (dateAddedSec <= 0L) return "未知日期" to "未分类"
        val dt = Instant.ofEpochSecond(dateAddedSec).atZone(ZoneId.systemDefault())
        val month = String.format(Locale.US, "%02d", dt.monthValue)
        return dt.year.toString() to month
    }

    private fun copyOne(
        resolver: ContentResolver,
        image: ImageItem,
        dir: Uri,
        usedNames: MutableSet<String>
    ): Boolean {
        var doc: Uri? = null
        return try {
            val name = uniqueName(sanitize(image.displayName), usedNames)
            usedNames.add(name)
            doc = DocumentsContract.createDocument(resolver, dir, mimeFor(name), name)
                ?: throw IllegalStateException("无法创建目标文件")

            resolver.openOutputStream(doc!!)?.use { out ->
                resolver.openInputStream(image.uri)?.use { input ->
                    input.copyTo(out, 64 * 1024)
                } ?: throw IllegalStateException("无法读取原图")
            } ?: throw IllegalStateException("无法写入目标文件")
            true
        } catch (e: Exception) {
            if (doc != null) {
                try {
                    DocumentsContract.deleteDocument(resolver, doc)
                } catch (_: Exception) {
                }
            }
            false
        }
    }

    /** 查找已存在的同名子目录；找不到则新建。返回目录 Uri。 */
    private fun findOrCreateDir(
        resolver: ContentResolver,
        treeUri: Uri,
        parentUri: Uri,
        parentDocId: String,
        name: String
    ): Uri? {
        val safe = sanitizeFolder(name)
        try {
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
            resolver.query(
                childrenUri,
                arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE
                ),
                null, null, null
            )?.use { c ->
                val idCol = c.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameCol = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeCol = c.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                while (c.moveToNext()) {
                    if (idCol >= 0 && nameCol >= 0 && mimeCol >= 0 &&
                        c.getString(nameCol) == safe &&
                        c.getString(mimeCol) == DocumentsContract.Document.MIME_TYPE_DIR
                    ) {
                        return DocumentsContract.buildDocumentUriUsingTree(treeUri, c.getString(idCol))
                    }
                }
            }
        } catch (_: Exception) {
            // 某些 SAF Provider 不支持列目录，降级直接创建
        }
        return try {
            DocumentsContract.createDocument(
                resolver, parentUri, DocumentsContract.Document.MIME_TYPE_DIR, safe
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun existingNames(resolver: ContentResolver, treeUri: Uri, dirUri: Uri): MutableSet<String> {
        val names = HashSet<String>()
        try {
            val docId = docIdOf(dirUri)
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
            resolver.query(
                childrenUri,
                arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                null, null, null
            )?.use { c ->
                val nameCol = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                if (nameCol >= 0) {
                    while (c.moveToNext()) c.getString(nameCol)?.let { names.add(it) }
                }
            }
        } catch (_: Exception) {
        }
        return names
    }

    private fun docIdOf(uri: Uri): String = try {
        DocumentsContract.getDocumentId(uri)
    } catch (_: Exception) {
        DocumentsContract.getTreeDocumentId(uri)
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
