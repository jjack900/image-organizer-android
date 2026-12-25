package com.example.imageorganizer.data

import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.example.imageorganizer.model.ImageItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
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
        // apply() 内存立即生效、磁盘异步落盘；避免 commit() 同步 fsync 拖慢删除响应
        prefs(context).edit().putString(KEY_ITEMS, array.toString()).apply()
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

    suspend fun recycle(context: Context, item: ImageItem): Boolean =
        recycleBatch(context, listOf(item)) == 1

    /**
     * 批量移入回收站：备份复制 4 路并行 + 256KB 缓冲 + 一次解析/写入 JSON，
     * 避免逐张串行读 MediaStore 的跨进程延迟与 O(N²) JSON 写入。
     * [onProgress] 每完成一批回调（done, total），供 UI 显示进度。
     * 返回实际成功备份的张数。
     */
    suspend fun recycleBatch(
        context: Context,
        items: List<ImageItem>,
        onProgress: (suspend (done: Int, total: Int) -> Unit)? = null
    ): Int = withContext(Dispatchers.IO) {
        if (items.isEmpty()) return@withContext 0
        try {
            val dir = File(context.filesDir, "recycle_bin")
            if (!dir.exists() && !dir.mkdirs()) return@withContext 0
            val now = System.currentTimeMillis()
            val list = all(context).toMutableList()
            val records = ArrayList<Triple<String, Long, String>>(items.size)
            val backups = arrayOfNulls<File>(items.size)
            // 4 路并行：重叠 MediaStore/FUSE 逐张读取等待，小批量删除也能明显提速
            coroutineScope {
                for (start in items.indices step 4) {
                    val end = minOf(start + 4, items.size)
                    val futures = (start until end).map { index ->
                        async(Dispatchers.IO) {
                            copyBackup(context, dir, now, index, items[index])
                        }
                    }
                    futures.forEachIndexed { k, future ->
                        backups[start + k] = runCatching { future.await() }.getOrNull()
                    }
                }
            }
            var done = 0
            for ((index, backup) in backups.withIndex()) {
                if (backup == null) continue
                val item = items[index]
                list.add(
                    0,
                    RecycledItem(
                        uriString = item.uri.toString(),
                        displayName = item.displayName,
                        size = item.size,
                        width = item.width,
                        height = item.height,
                        dateAdded = item.dateAdded,
                        recycleTime = now,
                        backupPath = backup.absolutePath
                    )
                )
                records.add(Triple(item.displayName, item.size, item.uri.toString()))
                done++
                onProgress?.invoke(done, items.size)
            }
            if (done > 0) {
                save(context, list)
                // 独立的删除历史：即使之后从回收站永久删除，这些记录仍保留
                DeleteRecords.addRecycledBatch(context, records)
            }
            done
        } catch (_: Exception) {
            0
        }
    }

    private fun copyBackup(
        context: Context,
        dir: File,
        now: Long,
        index: Int,
        item: ImageItem
    ): File? {
        val safe = item.displayName.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val file = File(dir, "${now}_${index}_${item.id}_$safe")
        return try {
            context.contentResolver.openInputStream(item.uri)?.use { input ->
                file.outputStream().use { out -> input.copyTo(out, 256 * 1024) }
            } ?: return null
            file
        } catch (_: Exception) {
            file.delete()
            null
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
