package com.example.imageorganizer.data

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

    fun deleteForever(context: Context, item: RecycledItem) {
        deleteOriginal(context, item.uriString)
        val list = all(context).filter { it.uriString != item.uriString }
        save(context, list)
        val file = File(item.backupPath)
        if (file.exists()) file.delete()
    }

    /**
     * 真正从系统相册删除原图，彻底删除/清空后图片不会在图片页复活。
     * Android 11+ 走 MediaStore 系统确认框；旧版直接删除。
     */
    private fun deleteOriginal(context: Context, uriString: String) {
        try {
            val uri = Uri.parse(uriString)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                MediaStore.createDeleteRequest(context.contentResolver, listOf(uri))
                    .intentSender
                    .send()
            } else {
                context.contentResolver.delete(uri, null, null)
            }
        } catch (e: Exception) {
            // 用户取消确认或权限不足时忽略：记录仍移除，图片不再在 App 内显示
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
