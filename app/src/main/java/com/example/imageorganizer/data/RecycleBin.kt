package com.example.imageorganizer.data

import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.example.imageorganizer.model.ImageItem
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class RecycledItem(
    val uriString: String,
    val displayName: String,
    val size: Long,
    val width: Int,
    val height: Int,
    val dateAdded: Long,
    val recycleTime: Long,
    val backupPath: String
) {
    val dimensions: String get() = "${width}×${height}"
}

/**
 * App 内回收站：先把原图备份到应用私有目录，再从图片页列表中隐藏。
 * 记录用 SharedPreferences + JSON 保存，无需新增依赖。
 */
object RecycleBin {
    private const val PREFS_NAME = "image_organizer_recycle"
    private const val KEY_ITEMS = "items"

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun all(context: Context): List<RecycledItem> {
        val raw = prefs(context).getString(KEY_ITEMS, "[]") ?: "[]"
        val array = JSONArray(raw)
        val result = mutableListOf<RecycledItem>()
        for (i in 0 until array.length()) {
            val o = array.getJSONObject(i)
            result += RecycledItem(
                uriString = o.optString("uri"),
                displayName = o.optString("name"),
                size = o.optLong("size"),
                width = o.optInt("width"),
                height = o.optInt("height"),
                dateAdded = o.optLong("dateAdded"),
                recycleTime = o.optLong("recycleTime"),
                backupPath = o.optString("backup")
            )
        }
        return result
    }

    private fun save(context: Context, items: List<RecycledItem>) {
        val array = JSONArray()
        items.forEach { item ->
            val o = JSONObject()
            o.put("uri", item.uriString)
            o.put("name", item.displayName)
            o.put("size", item.size)
            o.put("width", item.width)
            o.put("height", item.height)
            o.put("dateAdded", item.dateAdded)
            o.put("recycleTime", item.recycleTime)
            o.put("backup", item.backupPath)
            array.put(o)
        }
        prefs(context).edit().putString(KEY_ITEMS, array.toString()).commit()
    }

    fun contains(context: Context, uri: Uri): Boolean {
        val key = uri.toString()
        return all(context).any { it.uriString == key }
    }

    /**
     * 一次性读取回收站里所有原图 URI，供大批量列表过滤使用。
     * 避免对每张图片都调用 all()/contains()——那会重复解析整个 JSON O(N²)。
     */
    fun allUriStrings(context: Context): Set<String> =
        all(context).mapTo(HashSet()) { it.uriString }

    fun recycle(context: Context, item: ImageItem): Boolean {
        return try {
            val dir = File(context.filesDir, "recycle_bin")
            if (!dir.exists() && !dir.mkdirs()) return false
            val safe = item.displayName.replace(Regex("[^A-Za-z0-9._-]"), "_")
            val backup = File(dir, "${System.currentTimeMillis()}_${item.id}_$safe")
            context.contentResolver.openInputStream(item.uri)?.use { input ->
                backup.outputStream().use { out -> input.copyTo(out) }
            } ?: return false

            val list = all(context).toMutableList()
            list.add(
                0,
                RecycledItem(
                    uriString = item.uri.toString(),
                    displayName = item.displayName,
                    size = item.size,
                    width = item.width,
                    height = item.height,
                    dateAdded = item.dateAdded,
                    recycleTime = System.currentTimeMillis(),
                    backupPath = backup.absolutePath
                )
            )
            save(context, list)
            // 独立的删除历史：即使之后从回收站永久删除，这条记录仍保留
            DeleteRecords.addRecycled(context, item.displayName, item.size, item.uri.toString())
            true
        } catch (e: Exception) {
            false
        }
    }

    fun restore(context: Context, item: RecycledItem): Boolean {
        return try {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, item.displayName)
                put(MediaStore.Images.Media.MIME_TYPE, mimeFor(item.displayName))
                put(MediaStore.Images.Media.SIZE, File(item.backupPath).length())
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/图片整理助手")
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
            }
            val uri = context.contentResolver.insert(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                values
            ) ?: return false
            try {
                File(item.backupPath).inputStream().use { input ->
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        input.copyTo(out)
                    } ?: return false
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val update = ContentValues()
                    update.put(MediaStore.MediaColumns.IS_PENDING, 0)
                    context.contentResolver.update(uri, update, null, null)
                }
            } catch (e: Exception) {
                context.contentResolver.delete(uri, null, null)
                return false
            }
            val list = all(context).filter { it.uriString != item.uriString }
            save(context, list)
            File(item.backupPath).delete()
            true
        } catch (e: Exception) {
            false
        }
    }

    /**
     * 创建批量删除请求，把多张原图放进同一个系统确认框。
     * 调用方用 ActivityResultLauncher 拉起 intentSender，用户一次确认即可全部删除。
     * 返回 null 表示旧版已直接删除、无需再拉起确认框。
     */
    fun createDeleteRequest(context: Context, items: List<RecycledItem>): PendingIntent? {
        if (items.isEmpty()) return null
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            items.forEach { item ->
                try {
                    context.contentResolver.delete(Uri.parse(item.uriString), null, null)
                } catch (e: Exception) {
                    // 忽略单张失败
                }
            }
            return null
        }
        val uris = items.mapNotNull { item ->
            runCatching { Uri.parse(item.uriString) }.getOrNull()
        }
        if (uris.isEmpty()) return null
        return try {
            MediaStore.createDeleteRequest(context.contentResolver, uris)
        } catch (e: Exception) {
            null
        }
    }

    /** 移除记录与备份（在用户确认删除后调用） */
    fun removeRecords(context: Context, items: List<RecycledItem>) {
        val keys = items.map { it.uriString }.toSet()
        val list = all(context).filterNot { it.uriString in keys }
        save(context, list)
        // 删除历史里把这些条目标记为「已永久删除」，不删历史本身
        DeleteRecords.markPermanent(context, keys)
        items.forEach { item ->
            val file = File(item.backupPath)
            if (file.exists()) file.delete()
        }
    }

    private fun mimeFor(name: String): String =
        when (name.substringAfterLast('.', "").lowercase()) {
            "png" -> "image/png"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "bmp" -> "image/bmp"
            "heic" -> "image/heic"
            else -> "image/jpeg"
        }
}
