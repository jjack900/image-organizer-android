package com.example.imageorganizer.data

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import com.example.imageorganizer.model.ImageItem
import java.io.File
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

    /**
     * SAF 目录选择器的初始位置：手机系统相册（Pictures）。
     * 用 ACTION_OPEN_DOCUMENT_TREE 的 EXTRA_INITIAL_URI 传入，避免文件选择器
     * 默认落在 Documents；找不到 Pictures 时退回 DCIM，再退回空（系统默认）。
     */
    fun galleryTreeInitialUri(context: Context): Uri? {
        val authority = "com.android.externalstorage.documents"
        return try {
            val rootsUri = DocumentsContract.buildRootsUri(authority)
            val rootIds = ArrayList<String>()
            context.contentResolver.query(rootsUri, null, null, null, null)?.use { c ->
                val col = c.getColumnIndex(DocumentsContract.Root.COLUMN_ROOT_ID)
                while (c.moveToNext()) {
                    if (col >= 0) c.getString(col)?.let { rootIds.add(it) }
                }
            }
            if (rootIds.isEmpty()) rootIds.add("primary")
            for (rootId in rootIds) {
                val childrenUri = DocumentsContract.buildChildDocumentsUri(authority, rootId)
                val found = HashMap<String, String>()
                context.contentResolver.query(
                    childrenUri,
                    arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                        DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                    null, null, null
                )?.use { c ->
                    val idCol = c.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                    val nameCol = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    while (c.moveToNext()) {
                        if (idCol >= 0 && nameCol >= 0) {
                            c.getString(nameCol)?.let { name -> found[name] = c.getString(idCol) }
                        }
                    }
                }
                for (dirName in arrayOf(Environment.DIRECTORY_PICTURES, Environment.DIRECTORY_DCIM)) {
                    val docId = found[dirName]
                    if (docId != null) {
                        return DocumentsContract.buildDocumentUri(authority, docId)
                    }
                }
            }
            DocumentsContract.buildDocumentUri(authority, "primary:Pictures")
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Android 11+ 的 DocumentsUI 会缓存「本应用上次获得的目录授权」，
     * 下次 ACTION_OPEN_DOCUMENT_TREE 会强制跳回那个目录并忽略 EXTRA_INITIAL_URI。
     * 打开选择器前临时释放本应用所有持久化目录权限，即可清除该缓存跳转；
     * 若用户取消选择，用 restorePersistedTreePermissions 恢复原授权。
     */
    fun releasePersistedTreePermissions(context: Context): List<Uri> {
        val resolver = context.contentResolver
        val released = ArrayList<Uri>()
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        for (perm in resolver.persistedUriPermissions) {
            try {
                resolver.releasePersistableUriPermission(perm.uri, flags)
                released.add(perm.uri)
            } catch (_: Exception) {
            }
        }
        return released
    }

    fun restorePersistedTreePermissions(context: Context, uris: List<Uri>) {
        val resolver = context.contentResolver
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        for (uri in uris) {
            try {
                resolver.takePersistableUriPermission(uri, flags)
            } catch (_: Exception) {
            }
        }
    }

    /** 返回「年份」「两位月份」；无有效日期时归入 未知日期/未分类。 */
    fun yearMonthOf(dateAddedSec: Long): Pair<String, String> {
        if (dateAddedSec <= 0L) return "未知日期" to "未分类"
        val dt = Instant.ofEpochSecond(dateAddedSec).atZone(ZoneId.systemDefault())
        val month = String.format(Locale.US, "%02d", dt.monthValue)
        return dt.year.toString() to month
    }

    /**
     * 默认目标：手机系统相册（Pictures/<子文件夹>），Android 10+ 通过 MediaStore 写入，
     * 无需 SAF 授权，写入后系统相册立即能看到；Android 9 及以下写公共 Pictures 并触发媒体扫描。
     */
    fun organizeToGallery(
        context: Context,
        images: List<ImageItem>,
        mode: Mode,
        folderName: String
    ): Result {
        val folder = sanitizeFolder(folderName)
        val relativeDir = "${Environment.DIRECTORY_PICTURES}/$folder"
        val used = existingGalleryNames(context.contentResolver, relativeDir)
        var success = 0
        var failed = 0
        val movedUris = ArrayList<Uri>()
        for (image in images) {
            val name = uniqueName(sanitize(image.displayName), used)
            if (copyToGallery(context, image, relativeDir, name)) {
                used.add(name)
                success++
                if (mode == Mode.MOVE) movedUris.add(image.uri)
            } else {
                failed++
            }
        }
        return Result(success, failed, folder, movedUris = movedUris)
    }

    /** 默认目标：系统相册下按「Pictures/归档根文件夹/年份/月份/图片」归档。 */
    fun organizeByDateToGallery(
        context: Context,
        images: List<ImageItem>,
        mode: Mode,
        rootFolderName: String = "按日期归档"
    ): Result {
        val folder = sanitizeFolder(rootFolderName)
        val usedByDir = HashMap<String, MutableSet<String>>()
        val usedFolders = LinkedHashSet<String>()
        var success = 0
        var failed = 0
        val movedUris = ArrayList<Uri>()
        for (image in images) {
            val (year, month) = yearMonthOf(image.dateAdded)
            val relativeDir = "${Environment.DIRECTORY_PICTURES}/$folder/$year/$month"
            try {
                val used = usedByDir.getOrPut(relativeDir) {
                    existingGalleryNames(context.contentResolver, relativeDir)
                }
                val name = uniqueName(sanitize(image.displayName), used)
                if (copyToGallery(context, image, relativeDir, name)) {
                    used.add(name)
                    success++
                    usedFolders.add("$year/$month")
                    if (mode == Mode.MOVE) movedUris.add(image.uri)
                } else {
                    failed++
                }
            } catch (_: Exception) {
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

    private fun copyToGallery(
        context: Context,
        image: ImageItem,
        relativeDir: String,
        name: String
    ): Boolean {
        val resolver = context.contentResolver
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, mimeFor(name))
                put(MediaStore.Images.Media.RELATIVE_PATH, relativeDir)
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val uri = try {
                resolver.insert(collection, values)
            } catch (_: Exception) {
                null
            } ?: return false
            return try {
                resolver.openOutputStream(uri)?.use { out ->
                    resolver.openInputStream(image.uri)?.use { input ->
                        input.copyTo(out, 64 * 1024)
                    } ?: throw IllegalStateException("无法读取原图")
                } ?: throw IllegalStateException("无法写入目标文件")
                val done = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
                resolver.update(uri, done, null, null)
                true
            } catch (_: Exception) {
                try {
                    resolver.delete(uri, null, null)
                } catch (_: Exception) {
                }
                false
            }
        } else {
            return try {
                val sub = relativeDir.substringAfter(Environment.DIRECTORY_PICTURES + "/")
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), sub)
                if (!dir.exists() && !dir.mkdirs()) return false
                val target = File(dir, name)
                resolver.openInputStream(image.uri)?.use { input ->
                    target.outputStream().use { out -> input.copyTo(out, 64 * 1024) }
                } ?: return false
                MediaScannerConnection.scanFile(
                    context, arrayOf(target.absolutePath), arrayOf(mimeFor(name)), null
                )
                true
            } catch (_: Exception) {
                false
            }
        }
    }

    private fun existingGalleryNames(resolver: ContentResolver, relativeDir: String): MutableSet<String> {
        val names = HashSet<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                resolver.query(
                    MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                    arrayOf(MediaStore.Images.Media.DISPLAY_NAME),
                    "${MediaStore.Images.Media.RELATIVE_PATH} = ?",
                    arrayOf("$relativeDir/"),
                    null
                )?.use { c ->
                    val col = c.getColumnIndex(MediaStore.Images.Media.DISPLAY_NAME)
                    if (col >= 0) {
                        while (c.moveToNext()) c.getString(col)?.let { names.add(it) }
                    }
                }
            } catch (_: Exception) {
            }
        } else {
            try {
                val sub = relativeDir.substringAfter(Environment.DIRECTORY_PICTURES + "/")
                File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), sub)
                    .listFiles()?.forEach { names.add(it.name) }
            } catch (_: Exception) {
            }
        }
        return names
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
