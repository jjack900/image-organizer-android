package com.example.imageorganizer.data

import android.content.Context
import com.example.imageorganizer.model.ImageItem
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** 轻量 OCR 文本缓存：文字识别页识别成功后写入，相册分类页据此给出「命中OCR」依据。 */
object OcrTextCache {
    private const val PREFS = "ocr_text_cache"
    private const val KEY = "texts"
    private const val MAX = 1200

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun snapshot(context: Context): Map<Long, String> {
        val raw = prefs(context).getString(KEY, "{}") ?: "{}"
        return try {
            val obj = JSONObject(raw)
            val map = HashMap<Long, String>(obj.length())
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = obj.optString(k)
                if (v.isNotBlank()) k.toLongOrNull()?.let { map[it] = v.take(4000) }
            }
            map
        } catch (_: Exception) {
            emptyMap()
        }
    }

    fun put(context: Context, id: Long, text: String) {
        if (text.isBlank()) return
        val obj = try {
            JSONObject(prefs(context).getString(KEY, "{}") ?: "{}")
        } catch (_: Exception) {
            JSONObject()
        }
        obj.put(id.toString(), text.take(4000))
        if (obj.length() > MAX) {
            val keys = obj.keys()
            val excess = obj.length() - MAX
            repeat(excess) { if (keys.hasNext()) keys.remove() }
        }
        prefs(context).edit().putString(KEY, obj.toString()).apply()
    }
}

data class Classification(
    val category: String,
    val reason: String
)

data class ClassGroup(
    val key: String,
    val title: String,
    val subtitle: String,
    val items: List<ImageItem>
)

/**
 * 离线、可解释的相册分类引擎：
 * 主视图按系统相册目录（bucket），类别建议与出行片段作为辅助视图。
 * 强信号才定类，拿不准一律「未分类」，不硬猜、不加载模型。
 */
object ClassifyEngine {

    val CATEGORIES = listOf("证照", "票据", "截图", "工作文件", "未分类")

    private val CERT_NAME = arrayOf(
        "营业执照", "身份证", "居民身份证", "护照", "驾驶证", "行驶证", "通行证", "签证",
        "户口本", "户口簿", "社保卡", "医保卡", "银行卡", "结婚证", "离婚证", "出生证明",
        "毕业证", "学位证", "资格证", "许可证", "执业证", "执照", "证件", "证照", "证件照"
    )
    private val CERT_OCR = arrayOf(
        "营业执照", "统一社会信用代码", "法定代表人", "注册资本", "成立日期", "营业期限",
        "登记机关", "居民身份证", "公民身份号码", "签发机关", "有效期限", "护照号码",
        "准驾车型", "发证机关", "持证", "证件号码"
    )
    private val BILL_NAME = arrayOf(
        "发票", "收据", "票据", "小票", "账单", "报销", "invoice", "receipt", "fapiao",
        "dzfp", "付款凭证", "转账记录", "电子发票"
    )
    private val BILL_OCR = arrayOf(
        "发票代码", "发票号码", "纳税人识别号", "开票日期", "价税合计", "税额",
        "合计金额", "报销凭证", "收款人", "开票人", "￥", "¥"
    )
    private val SHOT_NAME = arrayOf(
        "screenshot", "screenshoot", "screencap", "screen shot", "屏幕截图", "截图",
        "截屏", "屏幕快照", "snipaste", "录屏", "capture", "snapshot"
    )
    private val WORK_NAME = arrayOf(
        "合同", "报告", "文档", "扫描", "会议", "简历", "excel", "word", "ppt",
        "pdf", "报表", "方案", "工作", "证书", "协议", "标书", "图纸", "制度", "章程"
    )
    private val WORK_OCR = arrayOf(
        "甲方", "乙方", "合同编号", "本协议", "兹证明", "兹委托", "签字", "盖章"
    )

    private fun containsAny(text: String, words: Array<String>): String? =
        words.firstOrNull { text.contains(it) }

    /** 单张图片的分类建议 + 可核对依据。 */
    fun classify(item: ImageItem, ocrText: String = ""): Classification {
        val source = (item.displayName + " " + item.bucket).lowercase(Locale.getDefault())
        val text = ocrText.lowercase(Locale.getDefault())

        containsAny(text, CERT_OCR)?.let {
            return Classification("证照", "命中OCR：$it")
        }
        containsAny(text, BILL_OCR)?.let {
            return Classification("票据", "命中OCR：$it")
        }
        containsAny(source, CERT_NAME)?.let {
            return Classification("证照", "名称/相册命中：$it")
        }
        containsAny(source, BILL_NAME)?.let {
            return Classification("票据", "名称/相册命中：$it")
        }
        containsAny(source, SHOT_NAME)?.let {
            return Classification("截图", if (item.bucket.contains("截", true) ||
                item.bucket.contains("screen", true)) "来源相册：${item.bucket}" else "文件名命中：$it"
            )
        }
        containsAny(text, WORK_OCR)?.let {
            return Classification("工作文件", "命中OCR：$it")
        }
        containsAny(source, WORK_NAME)?.let {
            return Classification("工作文件", "名称/相册命中：$it")
        }
        return Classification("未分类", "信号不足，不做猜测")
    }

    /** 视图一：按系统相册目录分组，直接对应手机相册里的文件夹。 */
    fun groupsByBucket(
        images: List<ImageItem>,
        classifications: Map<Long, Classification>
    ): List<ClassGroup> {
        return images.groupBy { it.bucket.ifBlank { "未归类目录" } }
            .toList()
            .map { (bucket, list) ->
                val known = list.count { classifications[it.id]?.category != "未分类" }
                val sub = if (known > 0) "$known 张有类别建议 · 共 ${list.size} 张"
                else "共 ${list.size} 张"
                ClassGroup(bucket, bucket, sub, list)
            }
            .sortedByDescending { it.items.size }
    }

    /** 视图二：按类别建议分组（证照 / 票据 / 截图 / 工作文件 / 未分类）。 */
    fun groupsByCategory(
        images: List<ImageItem>,
        classifications: Map<Long, Classification>
    ): List<ClassGroup> {
        val byCat = HashMap<String, MutableList<ImageItem>>()
        images.forEach { item ->
            val cat = classifications[item.id]?.category ?: "未分类"
            byCat.getOrPut(cat) { ArrayList() }.add(item)
        }
        return CATEGORIES.mapNotNull { cat ->
            byCat[cat]?.let { list ->
                if (list.isEmpty()) null else ClassGroup(cat, cat, "共 ${list.size} 张", list)
            }
        }
    }

    /** 视图三：卡证票据专项，把高价值敏感图片集中复核。 */
    fun groupsForDocuments(
        images: List<ImageItem>,
        classifications: Map<Long, Classification>
    ): List<ClassGroup> {
        val picked = images.filter {
            val c = classifications[it.id]?.category
            c == "证照" || c == "票据"
        }
        return listOf(
            ClassGroup(
                "卡证票据",
                "卡证与票据",
                "证照 ${picked.count { classifications[it.id]?.category == "证照" }} 张 · " +
                    "票据 ${picked.count { classifications[it.id]?.category == "票据" }} 张",
                picked
            )
        )
    }

    /** 视图五：自建相册（含空相册），按相册目录名匹配图片。 */
    fun groupsByCustomAlbums(
        images: List<ImageItem>,
        names: Set<String>
    ): List<ClassGroup> {
        return names.sorted().map { name ->
            val list = images.filter { it.bucket == name }
            ClassGroup(
                "custom:$name",
                name,
                if (list.isEmpty()) "空相册 · 可勾选图片后归档" else "共 ${list.size} 张 · 自建相册",
                list
            )
        }
    }

    private val dayFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.US)
    private val titleFmt = DateTimeFormatter.ofPattern("yyyy年M月d日", Locale.CHINA)

    /** 出行片段视图最多渲染的组数：防止几千个小组一次性渲染导致 OOM 闪退。 */
    private const val MAX_SEGMENTS = 300

    private fun dayOf(sec: Long): LocalDate =
        Instant.ofEpochSecond(sec).atZone(ZoneId.systemDefault()).toLocalDate()

    /** 视图四：连续日期（间隔≤2天）+ 同相册聚成出行片段，可整组命名。 */
    fun tripSegments(
        images: List<ImageItem>,
        names: Map<String, String>
    ): List<ClassGroup> {
        val big = groupSegments(images).sortedByDescending { it.size }
        // 组数上限：按大小取前 MAX_SEGMENTS 个，防止几千个小组渲染 OOM
        return big.take(MAX_SEGMENTS).map { list ->
            val start = dayOf(list.last().dateAdded)
            val end = dayOf(list.first().dateAdded)
            val key = "seg:${start.format(dayFmt)}"
            val title = names[key] ?: run {
                val base = if (start == end) start.format(titleFmt)
                else "${start.format(titleFmt)}–${end.format(DateTimeFormatter.ofPattern("M月d日", Locale.CHINA))}"
                val bucket = list.groupBy { it.bucket }.maxByOrNull { it.value.size }?.key.orEmpty()
                if (bucket.isNotBlank()) "$base · $bucket" else base
            }
            ClassGroup(key, title, "${list.size} 张 · 可整组命名", list)
        }
    }

    /** 出行片段被截断时供 UI 提示（总组数 - 上限）。 */
    fun truncatedSegmentCount(images: List<ImageItem>): Int =
        (groupSegments(images).count { it.size >= 2 } - MAX_SEGMENTS).coerceAtLeast(0)

    private fun groupSegments(images: List<ImageItem>): List<MutableList<ImageItem>> {
        val sorted = images.filter { it.dateAdded > 0 }
            .sortedWith(compareByDescending<ImageItem> { it.dateAdded }.thenBy { it.bucket })
        val segments = ArrayList<MutableList<ImageItem>>()
        for (item in sorted) {
            val last = segments.lastOrNull()
            if (last != null) {
                val prev = last.last()
                val gap = java.time.temporal.ChronoUnit.DAYS.between(dayOf(item.dateAdded), dayOf(prev.dateAdded))
                if (gap <= 2 && (item.bucket == prev.bucket ||
                            item.bucket.contains("camera", true) || item.bucket.contains("相机", true) ||
                            item.bucket.contains("dcim", true))
                ) {
                    last.add(item)
                    continue
                }
            }
            segments.add(arrayListOf(item))
        }
        return segments
    }

    private const val SEG_PREFS = "classify_segment_names"
    private const val SEG_KEY = "names"

    fun loadSegmentNames(context: Context): Map<String, String> {
        val raw = context.getSharedPreferences(SEG_PREFS, Context.MODE_PRIVATE)
            .getString(SEG_KEY, "{}") ?: "{}"
        return try {
            val obj = JSONObject(raw)
            val map = HashMap<String, String>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                map[k] = obj.optString(k)
            }
            map
        } catch (_: Exception) {
            emptyMap()
        }
    }

    fun saveSegmentName(context: Context, key: String, name: String) {
        val prefs = context.getSharedPreferences(SEG_PREFS, Context.MODE_PRIVATE)
        val obj = try {
            JSONObject(prefs.getString(SEG_KEY, "{}") ?: "{}")
        } catch (_: Exception) {
            JSONObject()
        }
        if (name.isBlank()) obj.remove(key) else obj.put(key, name.trim())
        prefs.edit().putString(SEG_KEY, obj.toString()).apply()
    }
}
