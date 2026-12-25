package com.example.imageorganizer.ui.screen

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import coil.compose.AsyncImage
import com.example.imageorganizer.data.ImageHash
import com.example.imageorganizer.data.ImageRepository
import com.example.imageorganizer.data.QualityScorer
import com.example.imageorganizer.data.RecycleBin
import com.example.imageorganizer.model.ImageItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private data class SimilarGroup(
    val images: List<ImageItem>,
    val minSimilarity: Int
)

/** Request to open the full-screen zoomable viewer. */
private data class ViewerRequest(val images: List<ImageItem>, val index: Int)

private const val CACHE_PREFS = "compare_cache"
private const val CACHE_KEY = "hash_cache_v3"
private const val SETTINGS_PREFS = "compare_settings"
private const val KEY_THRESHOLD = "similarity_threshold"
private const val DEFAULT_THRESHOLD = 84
private const val MIN_THRESHOLD = 70
private const val MAX_THRESHOLD = 99
private const val KEY_QUALITY_ENABLED = "quality_enabled"

/**
 * Stable fingerprint for an image, used as the hash-cache key.
 *
 * Deliberately does NOT use the MediaStore id: ids get renumbered after media
 * rescans, reboots or ROM updates, which would silently invalidate the whole
 * cache. Name/size/date/dimensions stay stable for an unchanged file.
 */
private fun fingerprintOf(img: ImageItem): Long {
    var h = -0x340d631b7bdddcdbL // FNV-1a 64-bit offset basis
    for (ch in "${img.displayName}|${img.size}|${img.dateAdded}|${img.width}|${img.height}") {
        h = h xor ch.code.toLong()
        h *= 0x100000001b3L // FNV-1a 64-bit prime
    }
    return h
}

/** Similarity percentage -> max Hamming distance on a 64-bit hash. */
private fun maxDistanceFor(threshold: Int): Int =
    (((100 - threshold).toLong() * 64L) / 100L).toInt().coerceIn(1, 63)

/** Load the fingerprint -> pHash cache. Compact "hexFp:hexHash," string. */
private fun loadHashCache(context: Context): HashMap<Long, Long> {
    val raw = context.getSharedPreferences(CACHE_PREFS, Context.MODE_PRIVATE)
        .getString(CACHE_KEY, null) ?: return HashMap()
    val map = HashMap<Long, Long>(raw.length / 17 + 16)
    try {
        for (entry in raw.split(',')) {
            if (entry.length < 3) continue
            val sep = entry.indexOf(':')
            if (sep <= 0 || sep >= entry.length - 1) continue
            map[java.lang.Long.parseUnsignedLong(entry.substring(0, sep), 16)] =
                java.lang.Long.parseUnsignedLong(entry.substring(sep + 1), 16)
        }
    } catch (e: Exception) {
        map.clear()
    }
    return map
}

/** Persist only fingerprints that still exist, so the cache prunes itself. */
private fun saveHashCache(context: Context, currentFps: Collection<Long>, hashes: Map<Long, Long>) {
    val sb = StringBuilder(currentFps.size * 20)
    for (fp in currentFps) {
        val h = hashes[fp] ?: continue
        sb.append(java.lang.Long.toHexString(fp))
            .append(':')
            .append(java.lang.Long.toHexString(h))
            .append(',')
    }
    context.getSharedPreferences(CACHE_PREFS, Context.MODE_PRIVATE)
        .edit().putString(CACHE_KEY, sb.toString()).commit()
}

/**
 * Group images whose pHashes are within [maxDistance] Hamming distance.
 * Pure CPU over already-computed hashes (no decoding), so re-running it with a
 * different similarity threshold is effectively free.
 */
private fun groupBySimilarity(
    imgs: List<ImageItem>,
    fpById: Map<Long, Long>,
    hashes: Map<Long, Long>,
    maxDistance: Int
): List<SimilarGroup> {
    val items = ArrayList<ImageItem>(imgs.size)
    val hArr = ArrayList<Long>(imgs.size)
    for (img in imgs) {
        val fp = fpById[img.id] ?: continue
        val h = hashes[fp] ?: continue
        items.add(img)
        hArr.add(h)
    }
    if (items.size < 2) return emptyList()
    val used = BooleanArray(items.size)
    val groups = mutableListOf<SimilarGroup>()
    for (i in items.indices) {
        if (used[i]) continue
        used[i] = true
        val members = mutableListOf(items[i])
        val memberHashes = mutableListOf(hArr[i])
        for (j in i + 1 until items.size) {
            if (used[j]) continue
            if (ImageHash.hammingDistance(hArr[i], hArr[j]) <= maxDistance) {
                used[j] = true
                members.add(items[j])
                memberHashes.add(hArr[j])
            }
        }
        if (members.size > 1) {
            var minSim = 100
            for (a in memberHashes.indices) {
                for (b in a + 1 until memberHashes.size) {
                    val sim = ImageHash.similarity(memberHashes[a], memberHashes[b])
                    if (sim < minSim) minSim = sim
                }
            }
            groups.add(SimilarGroup(members, minSim))
        }
    }
    return groups.sortedByDescending { it.images.size }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun CompareScreen(onOpenRecycleBin: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val images = remember { mutableStateListOf<ImageItem>() }
    val hasPermission = remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(
                context,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
                    Manifest.permission.READ_MEDIA_IMAGES
                else
                    Manifest.permission.READ_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
        )
    }
    var tabIndex by remember { mutableStateOf(0) }
    var hashing by remember { mutableStateOf(false) }
    var hashDone by remember { mutableStateOf(0) }
    var hashTotal by remember { mutableStateOf(0) }
    var similarGroups by remember { mutableStateOf<List<SimilarGroup>>(emptyList()) }
    var sizeGroups by remember { mutableStateOf<List<List<ImageItem>>>(emptyList()) }
    var selectionMode by remember { mutableStateOf(false) }
    val selected = remember { mutableStateListOf<Long>() }
    var confirmDelete by remember { mutableStateOf(false) }
    var infoDialog by remember { mutableStateOf<ImageItem?>(null) }
    var viewer by remember { mutableStateOf<ViewerRequest?>(null) }
    // Similarity threshold (percent). Persisted; changing it only re-groups cached hashes.
    var threshold by remember {
        mutableStateOf(
            context.getSharedPreferences(SETTINGS_PREFS, Context.MODE_PRIVATE)
                .getInt(KEY_THRESHOLD, DEFAULT_THRESHOLD)
                .coerceIn(MIN_THRESHOLD, MAX_THRESHOLD)
        )
    }
    // fingerprint -> pHash, and imageId -> fingerprint, kept so threshold changes re-group instantly.
    var hashes by remember { mutableStateOf<Map<Long, Long>>(emptyMap()) }
    var fpById by remember { mutableStateOf<Map<Long, Long>>(emptyMap()) }
    // 摄影评分建议：按组异步计算并缓存原始指标，仅分析当前页签可见分组。
    var qualityEnabled by remember {
        mutableStateOf(
            context.getSharedPreferences(SETTINGS_PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_QUALITY_ENABLED, true)
        )
    }
    var qualityResults by remember { mutableStateOf<Map<String, QualityScorer.GroupQuality>>(emptyMap()) }
    var qualityDone by remember { mutableStateOf(0) }
    var qualityTotal by remember { mutableStateOf(0) }
    var metricsDialog by remember { mutableStateOf<QualityScorer.GroupQuality?>(null) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasPermission.value = granted
    }

    LaunchedEffect(Unit) {
        if (!hasPermission.value) {
            permissionLauncher.launch(
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
                    Manifest.permission.READ_MEDIA_IMAGES
                else
                    Manifest.permission.READ_EXTERNAL_STORAGE
            )
        }
    }

    fun formatSize(bytes: Long): String {
        val kb = bytes / 1024.0
        return if (kb < 1024) "${kb.toInt()} KB" else String.format("%.1f MB", kb / 1024)
    }

    /**
     * Incremental scan:
     *  1. MediaStore query (cheap) -> same-size groups render instantly.
     *  2. Only images whose content fingerprint is missing from the cache get
     *     decoded+hashed. On a normal re-entry / app restart that's zero images.
     *  3. Similar groups are rebuilt from cached hashes (pure CPU).
     */
    fun loadImages(forceRescan: Boolean = false) {
        if (!hasPermission.value || hashing) return
        hashing = true
        scope.launch(Dispatchers.IO) {
            // 回收站 URI 只读一次成 Set，避免逐张解析 JSON 的 O(N²)。
            val recycled = RecycleBin.allUriStrings(context)
            val imgs = ImageRepository.loadImages(context)
                .filterNot { it.uri.toString() in recycled }

            // 1) Same size groups: metadata only, cheap.
            val sizeGrps = imgs.groupBy { it.size }
                .filter { it.value.size > 1 }
                .values
                .sortedByDescending { g -> g.sumOf { it.size } }

            // 2) Work out what still needs hashing.
            val fps = HashMap<Long, Long>(imgs.size * 2)
            for (img in imgs) fps[img.id] = fingerprintOf(img)
            val cached = if (forceRescan) HashMap() else loadHashCache(context)
            val known = HashMap<Long, Long>(fps.size)
            var todo = 0
            for (img in imgs) {
                val fp = fps[img.id]!!
                val h = cached[fp]
                if (h != null) known[fp] = h else todo++
            }

            withContext(Dispatchers.Main) {
                images.clear()
                images.addAll(imgs)
                sizeGroups = sizeGrps
                fpById = fps
                hashDone = 0
                hashTotal = todo
            }

            if (todo > 0) {
                // 3) Hash only new/changed images. 8000 张首次会比较久，
                //    但进度可见，且协程附着在页面生命周期上，离开即取消，不会后台空转发烫。
                var done = 0
                for (img in imgs) {
                    val fp = fps[img.id]!!
                    if (known.containsKey(fp)) continue
                    ImageHash.pHash(context, img.uri)?.let { known[fp] = it }
                    done++
                    // 每 20 张回主线程刷一次进度，避免 8000 次线程切换本身造成发热。
                    if (done % 20 == 0) withContext(Dispatchers.Main) { hashDone = done }
                }
                withContext(Dispatchers.Main) { hashDone = done }
                saveHashCache(context, fps.values, known)
            }

            withContext(Dispatchers.Main) {
                hashes = HashMap(known)
                // 分组交给下方 LaunchedEffect(threshold, hashes) 统一做，避免同一次扫描算两遍 O(N²)。
                hashing = false
            }
        }
    }

    // Re-group when the user drags the similarity slider or hashes finish loading.
    // 用协程 + 防抖：快速拖动时旧协程被取消，不会堆积裸线程；分组放后台算，结果回主线程写。
    LaunchedEffect(threshold, hashes) {
        context.getSharedPreferences(SETTINGS_PREFS, Context.MODE_PRIVATE)
            .edit().putInt(KEY_THRESHOLD, threshold).apply()
        val imgs = images.toList()
        val h = hashes
        val fps = fpById
        // 不依赖 hashing 布尔量：hashes 在扫描末尾一次性写入，这里拿到即为可用结果。
        if (imgs.isEmpty() || h.isEmpty()) return@LaunchedEffect
        val maxDistance = maxDistanceFor(threshold)
        // Debounce: dragging the slider restarts this effect, cancelling the previous run.
        delay(150)
        val groups = withContext(Dispatchers.Default) {
            groupBySimilarity(imgs, fps, h, maxDistance)
        }
        similarGroups = groups
    }

    LaunchedEffect(hasPermission.value) {
        if (hasPermission.value && images.isEmpty() && !hashing) {
            loadImages()
        }
    }

    // 摄影评分：只分析当前页签的分组，逐组渐进更新；切页/离开即取消，不后台空转。
    LaunchedEffect(qualityEnabled, tabIndex, sizeGroups, similarGroups) {
        context.getSharedPreferences(SETTINGS_PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_QUALITY_ENABLED, qualityEnabled).apply()
        if (!qualityEnabled) {
            qualityResults = emptyMap()
            qualityDone = 0
            qualityTotal = 0
            return@LaunchedEffect
        }
        val groups: List<List<ImageItem>> = if (tabIndex == 0) sizeGroups else similarGroups.map { it.images }
        val pending = groups.map { g -> g to QualityScorer.groupKey(g) }
            .filter { (_, key) -> !qualityResults.containsKey(key) }
        if (pending.isEmpty()) {
            qualityTotal = groups.size
            qualityDone = groups.size
            return@LaunchedEffect
        }
        qualityTotal = pending.size
        qualityDone = 0
        val cache = withContext(Dispatchers.IO) { QualityScorer.loadCache(context) }
        val fps = fpById
        for ((group, key) in pending) {
            val result = withContext(Dispatchers.IO) {
                QualityScorer.evaluateGroup(context, key, group, cache)
            }
            withContext(Dispatchers.Main) {
                qualityResults = qualityResults + (key to result)
                qualityDone += 1
            }
        }
        withContext(Dispatchers.IO) {
            QualityScorer.saveCache(context, fps.values, cache)
        }
    }

    fun selectSuggestedDelete(group: List<ImageItem>) {
        val key = QualityScorer.groupKey(group)
        val q = qualityResults[key] ?: return
        if (q.ambiguous || q.deleteCandidates.isEmpty()) return
        selectionMode = true
        selected.removeAll(group.map { it.id }.toSet())
        selected.addAll(q.deleteCandidates)
        Toast.makeText(context, "已勾选建议删除的 ${q.deleteCandidates.size} 张，保留画质更优的", Toast.LENGTH_SHORT).show()
    }

    fun removeDeletedFromGroups(deletedIds: Set<Long>) {
        if (deletedIds.isEmpty()) return
        // Keep the in-memory image list in sync, otherwise a threshold change
        // would re-group and bring the deleted images back.
        images.removeAll { it.id in deletedIds }
        sizeGroups = sizeGroups.mapNotNull { group ->
            val filtered = group.filterNot { it.id in deletedIds }
            if (filtered.size > 1) filtered else null
        }
        similarGroups = similarGroups.mapNotNull { group ->
            val filtered = group.images.filterNot { it.id in deletedIds }
            if (filtered.size > 1) SimilarGroup(filtered, group.minSimilarity) else null
        }
        // The hash cache is keyed by content fingerprint, so nothing to invalidate:
        // entries for deleted files are pruned on the next save.
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(if (selectionMode) "已选 ${selected.size} 张" else "对比")
                },
                navigationIcon = {
                    if (selectionMode) {
                        IconButton(onClick = {
                            selectionMode = false
                            selected.clear()
                        }) {
                            Icon(Icons.Filled.Close, contentDescription = "取消选择")
                        }
                    }
                },
                actions = {
                    IconButton(onClick = { loadImages(forceRescan = true) }) {
                        Icon(Icons.Filled.Refresh, contentDescription = "重新扫描")
                    }
                    IconButton(onClick = onOpenRecycleBin) {
                        Icon(Icons.Filled.DeleteSweep, contentDescription = "回收站")
                    }
                    if (selectionMode && selected.isNotEmpty()) {
                        IconButton(onClick = { confirmDelete = true }) {
                            Icon(Icons.Filled.Delete, contentDescription = "删除选中")
                        }
                    }
                }
            )
        }
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            if (hashing && hashTotal > 0) {
                LinearProgressIndicator(
                    progress = { (hashDone.toFloat() / hashTotal).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    "正在分析新图片… ($hashDone/$hashTotal)",
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.bodySmall
                )
            }

            TabRow(selectedTabIndex = tabIndex) {
                Tab(selected = tabIndex == 0, onClick = { tabIndex = 0 }, text = { Text("同大小") })
                Tab(selected = tabIndex == 1, onClick = { tabIndex = 1 }, text = { Text("相似图片") })
            }

            if (tabIndex == 1) {
                SimilarityThresholdBar(threshold = threshold, onThresholdChange = { threshold = it })
            }

            QualityToggleBar(
                enabled = qualityEnabled,
                onEnabledChange = { qualityEnabled = it },
                done = qualityDone,
                total = qualityTotal
            )

            when (tabIndex) {
                0 -> SameSizeTab(
                    groups = sizeGroups,
                    qualityResults = qualityResults,
                    qualityEnabled = qualityEnabled,
                    onSelectSuggestedDelete = ::selectSuggestedDelete,
                    onShowMetrics = { metricsDialog = it },
                    selected = selected,
                    selectionMode = selectionMode,
                    onToggleSelect = { img ->
                        if (selectionMode) {
                            if (selected.contains(img.id)) selected.remove(img.id) else selected.add(img.id)
                        } else {
                            selectionMode = true
                            selected.add(img.id)
                        }
                    },
                    onGroupClick = { group ->
                        if (!selectionMode) {
                            selectionMode = true
                            selected.clear()
                            selected.addAll(group.map { it.id })
                        }
                    },
                    formatSize = ::formatSize,
                    onLongClick = { img ->
                        selectionMode = true
                        selected.add(img.id)
                    },
                    onImageClick = { img ->
                        if (selectionMode) {
                            if (selected.contains(img.id)) selected.remove(img.id) else selected.add(img.id)
                        } else {
                            infoDialog = img
                        }
                    },
                    onImageDoubleClick = { group, index -> viewer = ViewerRequest(group, index) }
                )
                1 -> SimilarTab(
                    groups = similarGroups,
                    qualityResults = qualityResults,
                    qualityEnabled = qualityEnabled,
                    onSelectSuggestedDelete = ::selectSuggestedDelete,
                    onShowMetrics = { metricsDialog = it },
                    selected = selected,
                    selectionMode = selectionMode,
                    threshold = threshold,
                    onToggleSelect = { img ->
                        if (selectionMode) {
                            if (selected.contains(img.id)) selected.remove(img.id) else selected.add(img.id)
                        } else {
                            selectionMode = true
                            selected.add(img.id)
                        }
                    },
                    onLongClick = { img ->
                        selectionMode = true
                        selected.add(img.id)
                    },
                    onImageClick = { img ->
                        if (selectionMode) {
                            if (selected.contains(img.id)) selected.remove(img.id) else selected.add(img.id)
                        } else {
                            infoDialog = img
                        }
                    },
                    onImageDoubleClick = { group, index -> viewer = ViewerRequest(group, index) }
                )
            }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("移入回收站") },
            text = { Text("将 ${selected.size} 张图片移入 App 回收站？可恢复。") },
            confirmButton = {
                TextButton(onClick = {
                    val toDelete = images.filter { it.id in selected }
                    val count = toDelete.size
                    val deletedIds = toDelete.map { it.id }.toSet()
                    // Remove deleted from displayed groups (主线程，立即更新 UI)
                    removeDeletedFromGroups(deletedIds)
                    selected.clear()
                    selectionMode = false
                    confirmDelete = false
                    // 立即反馈；后台一次性批量备份（256KB 缓冲 + 单次 JSON 写入）
                    Toast.makeText(context, "已移入回收站 $count 张", Toast.LENGTH_SHORT).show()
                    scope.launch(Dispatchers.IO) {
                        val done = RecycleBin.recycleBatch(
                            context, toDelete,
                            if (count > 20) onProgress@{ d, t ->
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(context, "备份中 $d/$t…", Toast.LENGTH_SHORT).show()
                                }
                            } else null
                        )
                        if (done < count) {
                            withContext(Dispatchers.Main) {
                                Toast.makeText(context, "有 ${count - done} 张备份失败，已恢复到列表", Toast.LENGTH_SHORT).show()
                                loadImages()
                            }
                        }
                    }
                }) { Text("移入回收站") }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text("取消") }
            }
        )
    }

    metricsDialog?.let { q ->
        QualityMetricsDialog(groupQuality = q, onDismiss = { metricsDialog = null })
    }

    // Image info dialog (file name, URI, size, dimensions)
    infoDialog?.let { img ->
        AlertDialog(
            onDismissRequest = { infoDialog = null },
            title = { Text(img.displayName, maxLines = 1, style = MaterialTheme.typography.titleMedium) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("路径: ${img.uri}", style = MaterialTheme.typography.bodySmall)
                    Text("大小: ${formatSize(img.size)}")
                    Text("尺寸: ${img.dimensions}")
                    val date = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault())
                        .format(java.util.Date(img.dateAdded * 1000))
                    Text("时间: $date")
                }
            },
            confirmButton = {
                TextButton(onClick = { infoDialog = null }) { Text("关闭") }
            }
        )
    }

    // Full-screen zoomable viewer (double tap a thumbnail)
    viewer?.let { req ->
        ImageViewerDialog(
            images = req.images,
            startIndex = req.index,
            onDismiss = { viewer = null }
        )
    }
}

/** Compact similarity threshold slider shown above the similar-images list. */
@Composable
private fun SimilarityThresholdBar(threshold: Int, onThresholdChange: (Int) -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "相似度 ≥ $threshold%",
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.widthIn(min = 96.dp)
                )
                Slider(
                    value = threshold.toFloat(),
                    onValueChange = { onThresholdChange(it.roundToInt()) },
                    valueRange = MIN_THRESHOLD.toFloat()..MAX_THRESHOLD.toFloat(),
                    steps = (MAX_THRESHOLD - MIN_THRESHOLD) - 1,
                    modifier = Modifier.weight(1f).padding(horizontal = 8.dp)
                )
            }
            Text(
                "向左更宽松（更多结果），向右更严格（只要几乎一样的）",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 6.dp)
            )
        }
    }
}

/** 摄影评分建议总开关与渐进分析进度。 */
@Composable
private fun QualityToggleBar(
    enabled: Boolean,
    onEnabledChange: (Boolean) -> Unit,
    done: Int,
    total: Int
) {
    Surface(color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                Icons.Filled.AutoAwesome,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text("摄影评分建议", style = MaterialTheme.typography.labelLarge)
                Text(
                    if (enabled && total > 0 && done < total) "正在分析画质… ($done/$total 组)"
                    else "绿色为建议保留，勾选其余即可删除",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(checked = enabled, onCheckedChange = onEnabledChange)
        }
    }
}

/** 每张图的清晰度/曝光/对比度/色彩/细节指标对照。 */
@Composable
private fun QualityMetricsDialog(
    groupQuality: QualityScorer.GroupQuality,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("画质指标对比") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    groupQuality.reason,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                groupQuality.scored.forEach { s ->
                    val recommended = s.item.id in groupQuality.recommendedIds
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(
                                if (recommended) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                                else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                            )
                            .padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                s.item.displayName,
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                "${s.score} 分" + if (recommended) " · 建议保留" else "",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (recommended) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Text(
                            "清晰度 ${s.sharpness} · 曝光 ${s.exposure} · 对比 ${s.contrast}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            "色彩 ${s.color} · 分辨率/压缩 ${s.detail}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Text(
                    "组内相对评分，仅供参考；最终保留与删除由你确认。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } }
    )
}

@Composable
private fun SameSizeTab(
    groups: List<List<ImageItem>>,
    qualityResults: Map<String, QualityScorer.GroupQuality>,
    qualityEnabled: Boolean,
    onSelectSuggestedDelete: (List<ImageItem>) -> Unit,
    onShowMetrics: (QualityScorer.GroupQuality) -> Unit,
    selected: SnapshotStateList<Long>,
    selectionMode: Boolean,
    onToggleSelect: (ImageItem) -> Unit,
    onGroupClick: (List<ImageItem>) -> Unit,
    formatSize: (Long) -> String,
    onLongClick: (ImageItem) -> Unit,
    onImageClick: (ImageItem) -> Unit,
    onImageDoubleClick: (List<ImageItem>, Int) -> Unit
) {
    if (groups.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("没有相同大小的图片")
        }
        return
    }
    LazyColumn(
        contentPadding = PaddingValues(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items(groups) { group ->
            GroupCard(
                title = "${group.size} 张 · ${formatSize(group.first().size)}",
                images = group,
                quality = if (qualityEnabled) qualityResults[QualityScorer.groupKey(group)] else null,
                onSelectSuggestedDelete = { onSelectSuggestedDelete(group) },
                onShowMetrics = onShowMetrics,
                selectedIds = selected,
                selectionMode = selectionMode,
                onToggleSelect = onToggleSelect,
                onGroupClick = { onGroupClick(group) },
                onLongClick = onLongClick,
                onImageClick = onImageClick,
                onImageDoubleClick = onImageDoubleClick
            )
        }
    }
}

@Composable
private fun SimilarTab(
    groups: List<SimilarGroup>,
    qualityResults: Map<String, QualityScorer.GroupQuality>,
    qualityEnabled: Boolean,
    onSelectSuggestedDelete: (List<ImageItem>) -> Unit,
    onShowMetrics: (QualityScorer.GroupQuality) -> Unit,
    selected: SnapshotStateList<Long>,
    selectionMode: Boolean,
    threshold: Int,
    onToggleSelect: (ImageItem) -> Unit,
    onLongClick: (ImageItem) -> Unit,
    onImageClick: (ImageItem) -> Unit,
    onImageDoubleClick: (List<ImageItem>, Int) -> Unit
) {
    if (groups.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("没有发现相似图片")
                Text(
                    "相似度 ≥ $threshold%",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        return
    }
    LazyColumn(
        contentPadding = PaddingValues(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items(groups) { group ->
            GroupCard(
                title = "${group.images.size} 张相似 · 最低 ${group.minSimilarity}%",
                images = group.images,
                quality = if (qualityEnabled) qualityResults[QualityScorer.groupKey(group.images)] else null,
                onSelectSuggestedDelete = { onSelectSuggestedDelete(group.images) },
                onShowMetrics = onShowMetrics,
                selectedIds = selected,
                selectionMode = selectionMode,
                onToggleSelect = onToggleSelect,
                onGroupClick = {},
                onLongClick = onLongClick,
                onImageClick = onImageClick,
                onImageDoubleClick = onImageDoubleClick
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GroupCard(
    title: String,
    images: List<ImageItem>,
    quality: QualityScorer.GroupQuality?,
    onSelectSuggestedDelete: () -> Unit,
    onShowMetrics: (QualityScorer.GroupQuality) -> Unit,
    selectedIds: SnapshotStateList<Long>,
    selectionMode: Boolean,
    onToggleSelect: (ImageItem) -> Unit,
    onGroupClick: () -> Unit,
    onLongClick: (ImageItem) -> Unit,
    onImageClick: (ImageItem) -> Unit,
    onImageDoubleClick: (List<ImageItem>, Int) -> Unit
) {
    val scoreById = quality?.scored?.associateBy { it.item.id } ?: emptyMap()
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
    ) {
        Column(modifier = Modifier.padding(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier
                        .weight(1f)
                        .clickable { onGroupClick() }
                )
                if (quality != null) {
                    Text(
                        when {
                            quality.ambiguous -> "画质接近，请自选"
                            quality.recommendedIds.isNotEmpty() ->
                                "建议保留 ${quality.best?.score ?: 0} 分"
                            else -> "画质偏低"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (quality.ambiguous) MaterialTheme.colorScheme.onSurfaceVariant
                        else MaterialTheme.colorScheme.primary
                    )
                }
            }
            val rows = images.chunked(3)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                rows.forEachIndexed { rowIndex, rowImages ->
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        rowImages.forEachIndexed { colIndex, img ->
                            val imgIndex = rowIndex * 3 + colIndex
                            val isSelected = selectedIds.contains(img.id)
                            val recommend = img.id in (quality?.recommendedIds ?: emptySet())
                            val score = scoreById[img.id]?.score
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .aspectRatio(1f)
                                    .clip(RoundedCornerShape(8.dp))
                                    .then(
                                        if (recommend) Modifier.background(
                                            MaterialTheme.colorScheme.primary.copy(alpha = 0.15f),
                                            RoundedCornerShape(8.dp)
                                        ) else Modifier
                                    )
                            ) {
                                AsyncImage(
                                    model = img.uri,
                                    contentDescription = img.displayName,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                                if (recommend) {
                                    Box(
                                        modifier = Modifier
                                            .background(
                                                MaterialTheme.colorScheme.primary,
                                                RoundedCornerShape(bottomEnd = 6.dp)
                                            )
                                            .padding(horizontal = 5.dp, vertical = 2.dp)
                                    ) {
                                        Text(
                                            "建议保留",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onPrimary
                                        )
                                    }
                                }
                                if (score != null) {
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.BottomEnd)
                                            .background(
                                                MaterialTheme.colorScheme.surface.copy(alpha = 0.88f),
                                                RoundedCornerShape(topStart = 6.dp)
                                            )
                                            .padding(horizontal = 5.dp, vertical = 1.dp)
                                    ) {
                                        Text("$score", style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                                if (isSelected) {
                                    Box(
                                        modifier = Modifier.fillMaxSize().background(Color(0x66000000)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            Icons.Filled.Check,
                                            contentDescription = "已选待删",
                                            tint = Color.White,
                                            modifier = Modifier.size(32.dp)
                                        )
                                    }
                                }
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .combinedClickable(
                                            onClick = { onImageClick(img) },
                                            onLongClick = { onLongClick(img) },
                                            onDoubleClick = { onImageDoubleClick(images, imgIndex) }
                                        )
                                )
                            }
                        }
                        if (rowImages.size < 3) {
                            repeat(3 - rowImages.size) {
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .aspectRatio(1f)
                                )
                            }
                        }
                    }
                }
            }
            if (quality != null) {
                Text(
                    quality.reason,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp)
                )
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    TextButton(
                        onClick = { onShowMetrics(quality) },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                    ) { Text("各项指标", style = MaterialTheme.typography.labelSmall) }
                    if (!quality.ambiguous && quality.deleteCandidates.isNotEmpty()) {
                        TextButton(
                            onClick = onSelectSuggestedDelete,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                        ) {
                            Text(
                                "勾选建议删除 ${quality.deleteCandidates.size} 张",
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                    }
                }
            }
        }
    }
}
