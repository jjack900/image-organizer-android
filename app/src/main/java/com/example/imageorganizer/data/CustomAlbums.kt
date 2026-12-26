package com.example.imageorganizer.data

import android.content.Context
import android.provider.MediaStore
import org.json.JSONArray

/**
 * 相册分类页的「自定义相册」清单：
 * - 用户手动新建的相册名持久化在 SharedPreferences（空相册也能保留）
 * - 归档到 Pictures/相册分类/<相册名> 的照片目录会自动发现，合并进清单
 */
object CustomAlbums {
    private const val PREFS = "classify_custom_albums"
    private const val KEY = "names"
    private const val ROOT = "Pictures/相册分类/"

    fun all(context: Context): Set<String> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY, "[]") ?: "[]"
        return try {
            val arr = JSONArray(raw)
            val set = LinkedHashSet<String>()
            for (i in 0 until arr.length()) {
                val name = arr.optString(i).trim()
                if (name.isNotEmpty()) set.add(name)
            }
            set
        } catch (_: Exception) {
            emptySet()
        }
    }

    fun add(context: Context, name: String): Set<String> {
        val safe = sanitize(name)
        if (safe.isEmpty()) return all(context)
        val set = all(context).toMutableSet()
        set.add(safe)
        save(context, set)
        return set
    }

    fun remove(context: Context, name: String): Set<String> {
        val set = all(context).toMutableSet()
        set.remove(name)
        save(context, set)
        return set
    }

    private fun save(context: Context, names: Set<String>) {
        val arr = JSONArray()
        names.forEach { arr.put(it) }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY, arr.toString()).apply()
    }

    /** 扫描系统相册里已归档到 Pictures/相册分类/ 下的子目录名。 */
    fun discovered(context: Context): Set<String> {
        return try {
            val set = HashSet<String>()
            val projection = arrayOf(MediaStore.Images.Media.RELATIVE_PATH)
            val selection = "${MediaStore.Images.Media.RELATIVE_PATH} LIKE ?"
            val args = arrayOf("$ROOT%")
            context.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                projection, selection, args, null
            )?.use { cursor ->
                val idx = cursor.getColumnIndex(MediaStore.Images.Media.RELATIVE_PATH)
                if (idx >= 0) {
                    while (cursor.moveToNext()) {
                        val rel = cursor.getString(idx) ?: continue
                        if (!rel.startsWith(ROOT)) continue
                        val sub = rel.substring(ROOT.length).trim('/')
                        val name = sub.substringBefore('/')
                        if (name.isNotBlank()) set.add(name)
                    }
                }
            }
            set
        } catch (_: Exception) {
            emptySet()
        }
    }

    fun sanitize(name: String): String =
        name.trim().replace(Regex("[\\\\/:*?\"<>|]"), "_").take(40)
}
