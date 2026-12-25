package com.example.imageorganizer.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class DeleteRecord(
    val displayName: String,
    val size: Long,
    val uriString: String,
    val time: Long,
    val permanent: Boolean,
    val movedTo: String = ""
)

/**
 * 删除历史记录（与回收站独立）：即使图片从回收站永久删除，删除记录仍保留。
 * 每次「移入回收站」记一条 recycled=false，永久删除时把对应记录标记为 true。
 * 存 SharedPreferences + JSON，轻量无依赖，最多保留 500 条。
 */
object DeleteRecords {
    private const val PREFS = "delete_records"
    private const val KEY = "items"

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun all(context: Context): List<DeleteRecord> {
        val raw = prefs(context).getString(KEY, "[]") ?: "[]"
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                DeleteRecord(
                    displayName = o.optString("name"),
                    size = o.optLong("size"),
                    uriString = o.optString("uri"),
                    time = o.optLong("time"),
                    permanent = o.optBoolean("perm", false),
                    movedTo = o.optString("moved", "")
                )
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun save(context: Context, list: List<DeleteRecord>) {
        val arr = JSONArray()
        list.take(500).forEach { r ->
            val o = JSONObject().apply {
                put("name", r.displayName)
                put("size", r.size)
                put("uri", r.uriString)
                put("time", r.time)
                put("perm", r.permanent)
                put("moved", r.movedTo)
            }
            arr.put(o)
        }
        prefs(context).edit().putString(KEY, arr.toString()).apply()
    }

    /** 移入回收站时记一条 */
    fun addRecycled(context: Context, name: String, size: Long, uri: String) {
        addRecycledBatch(context, listOf(Triple(name, size, uri)))
    }

    /** 批量移入回收站：一次读 JSON、一次写回，避免逐条 commit() */
    fun addRecycledBatch(context: Context, entries: List<Triple<String, Long, String>>) {
        if (entries.isEmpty()) return
        val list = all(context).toMutableList()
        val now = System.currentTimeMillis()
        entries.forEach { (name, size, uri) ->
            list.add(0, DeleteRecord(name, size, uri, now, false))
        }
        save(context, list)
    }

    /** 「按勾选整理」移动成功后记一条：原图已从相册移除，文件在目标文件夹里。 */
    fun addMoved(context: Context, name: String, size: Long, uri: String, folder: String) {
        val list = all(context).toMutableList()
        list.add(0, DeleteRecord(name, size, uri, System.currentTimeMillis(), true, folder))
        save(context, list)
    }

    /** 批量移动记录：一次读写 JSON。 */
    fun addMovedBatch(context: Context, records: List<DeleteRecord>) {
        if (records.isEmpty()) return
        val list = all(context).toMutableList()
        list.addAll(0, records)
        save(context, list)
    }

    /** 永久删除时，把该 URI 对应的记录标记为已永久删除（可能多条，全标记）。 */
    fun markPermanent(context: Context, uris: Set<String>) {
        if (uris.isEmpty()) return
        val list = all(context).map { r ->
            if (r.uriString in uris) r.copy(permanent = true) else r
        }
        save(context, list)
    }

    fun clear(context: Context) {
        prefs(context).edit().putString(KEY, "[]").apply()
    }
}
