package com.example.imageorganizer.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class ExtractRecord(
    val documentName: String,
    val imageCount: Int,
    val folderName: String,
    val time: Long
)

/** 文档提图记录，存 SharedPreferences + JSON，轻量无依赖。 */
object ExtractRecords {
    private const val PREFS = "extract_records"
    private const val KEY = "items"

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun all(context: Context): List<ExtractRecord> {
        val raw = prefs(context).getString(KEY, "[]") ?: "[]"
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                ExtractRecord(
                    documentName = o.optString("doc"),
                    imageCount = o.optInt("count"),
                    folderName = o.optString("folder"),
                    time = o.optLong("time")
                )
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun add(context: Context, record: ExtractRecord) {
        val list = all(context).toMutableList()
        list.add(0, record)
        // 只保留最近 200 条，避免 JSON 无限膨胀。
        val trimmed = list.take(200)
        val arr = JSONArray()
        trimmed.forEach { r ->
            val o = JSONObject().apply {
                put("doc", r.documentName)
                put("count", r.imageCount)
                put("folder", r.folderName)
                put("time", r.time)
            }
            arr.put(o)
        }
        prefs(context).edit().putString(KEY, arr.toString()).commit()
    }

    /** 清空全部提取记录（不影响已提取出的图片文件）。 */
    fun clear(context: Context) {
        prefs(context).edit().putString(KEY, "[]").commit()
    }
}
