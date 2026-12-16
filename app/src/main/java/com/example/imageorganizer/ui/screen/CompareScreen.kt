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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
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
import androidx.compose.material3.Surface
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
import com.example.imageorganizer.data.RecycleBin
import com.example.imageorganizer.model.ImageItem
import org.json.JSONArray
import org.json.JSONObject

private data class SimilarGroup(
    val images: List<ImageItem>,
    val minSimilarity: Int
)

/** Cached scan results stored in SharedPreferences to avoid rescanning. */
private data class CompareCache(
    val imageCount: Int,
    val hashes: Map<Long, Long>,
    val sizeGroups: List<List<ImageItem>>,
    val similarGroups: List<SimilarGroup>
)

private const val CACHE_PREFS = "compare_cache"
private const val CACHE_KEY = "last_scan"

private fun saveCache(context: Context, cache: CompareCache) {
    val json = JSONObject()
    json.put("count", cache.imageCount)
    val hashArr = JSONArray()
    cache.hashes.forEach { (id, hash) ->
        val o = JSONObject()
        o.put("id", id)
        o.put("hash", hash)
        hashArr.put(o)
    }
    json.put("hashes", hashArr)
    val sizeArr = JSONArray()
    cache.sizeGroups.forEach { group ->
        val g = JSONArray()
        group.forEach { img -> g.put(img.id) }
        sizeArr.put(g)
    }
    json.put("sizeGroups", sizeArr)
    val simArr = JSONArray()
    cache.similarGroups.forEach { group ->
        val g = JSONArray()
        group.images.forEach { img -> g.put(img.id) }
        val o = JSONObject()
        o.put("ids", g)
        o.put("minSim", group.minSimilarity)
        simArr.put(o)
    }
    json.put("similarGroups", simArr)
    context.getSharedPreferences(CACHE_PREFS, Context.MODE_PRIVATE)
        .edit().putString(CACHE_KEY, json.toString()).commit()
}

private fun loadCache(context: Context, currentImages: List<ImageItem>): CompareCache? {
    val raw = context.getSharedPreferences(CACHE_PREFS, Context.MODE_PRIVATE)
        .getString(CACHE_KEY, null) ?: return null
    return try {
        val json = JSONObject(raw)
        val count = json.getInt("count")
        if (count != currentImages.size) return null // images changed, need rescan
        val idToImg = currentImages.associateBy { it.id }
        val hashes = mutableMapOf<Long, Long>()
        json.getJSONArray("hashes").let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                hashes[o.getLong("id")] = o.getLong("hash")
            }
        }
        val sizeGroups = mutableListOf<List<ImageItem>>()
        json.getJSONArray("sizeGroups").let { arr ->
            for (i in 0 until arr.length()) {
                val g = arr.getJSONArray(i)
                val imgs = (0 until g.length()).map { idToImg[g.getLong(it)]!! }
                if (imgs.isNotEmpty()) sizeGroups.add(imgs)
            }
        }
        val similarGroups = mutableListOf<SimilarGroup>()
        json.getJSONArray("similarGroups").let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val ids = o.getJSONArray("ids")
                val imgs = (0 until ids.length()).map { idToImg[ids.getLong(it)]!! }
                if (imgs.size > 1) similarGroups.add(SimilarGroup(imgs, o.getInt("minSim")))
            }
        }
        CompareCache(count, hashes, sizeGroups, similarGroups)
    } catch (e: Exception) {
        null
    }
}

/** Remove deleted image ids from cache so next open uses cache directly (no rescan). */
private fun updateCacheAfterDelete(context: Context, deletedIds: Set<Long>) {
    val raw = context.getSharedPreferences(CACHE_PREFS, Context.MODE_PRIVATE)
        .getString(CACHE_KEY, null) ?: return
    try {
        val json = JSONObject(raw)
        // Remove from hashes
        val hashArr = JSONArray()
        json.getJSONArray("hashes").let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                if (o.getLong("id") !in deletedIds) hashArr.put(o)
            }
        }
        json.put("hashes", hashArr)
        // Remove from sizeGroups
        val sizeArr = JSONArray()
        json.getJSONArray("sizeGroups").let { arr ->
            for (i in 0 until arr.length()) {
                val g = arr.getJSONArray(i)
                val filtered = mutableListOf<Long>()
                for (j in 0 until g.length()) {
                    val id = g.getLong(j)
                    if (id !in deletedIds) filtered.add(id)
                }
                if (filtered.size > 1) {
                    val newG = JSONArray()
                    filtered.forEach { newG.put(it) }
                    sizeArr.put(newG)
                }
            }
        }
        json.put("sizeGroups", sizeArr)
        // Remove from similarGroups
        val simArr = JSONArray()
        json.getJSONArray("similarGroups").let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val ids = o.getJSONArray("ids")
                val filtered = mutableListOf<Long>()
                for (j in 0 until ids.length()) {
                    val id = ids.getLong(j)
                    if (id !in deletedIds) filtered.add(id)
                }
                if (filtered.size > 1) {
                    val newO = JSONObject()
                    val newIds = JSONArray()
                    filtered.forEach { newIds.put(it) }
                    newO.put("ids", newIds)
                    newO.put("minSim", o.getInt("minSim"))
                    simArr.put(newO)
                }
            }
        }
        json.put("similarGroups", simArr)
        // Don't decrement count — recycled images still exist in MediaStore,
        // so count must stay in sync. Only groups are filtered.
        context.getSharedPreferences(CACHE_PREFS, Context.MODE_PRIVATE)
            .edit().putString(CACHE_KEY, json.toString()).commit()
    } catch (e: Exception) {
        // Cache update failed — next open will rescan, not critical
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun CompareScreen(onOpenRecycleBin: () -> Unit) {
    val context = LocalContext.current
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
    var loading by remember { mutableStateOf(false) }
    var hashProgress by remember { mutableStateOf(0) }
    var similarGroups by remember { mutableStateOf<List<SimilarGroup>>(emptyList()) }
    var sizeGroups by remember { mutableStateOf<List<List<ImageItem>>>(emptyList()) }
    var selectionMode by remember { mutableStateOf(false) }
    val selected = remember { mutableStateListOf<Long>() }
    var confirmDelete by remember { mutableStateOf(false) }
    var infoDialog by remember { mutableStateOf<ImageItem?>(null) }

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

    /** Scan images, compute hashes, group by size and similarity. Uses cache if image count unchanged. */
    fun loadImages(forceRescan: Boolean = false) {
        if (!hasPermission.value) return
        Thread {
            val imgs = ImageRepository.loadImages(context)
            val cached = if (!forceRescan) loadCache(context, imgs) else null
            if (cached != null) {
                // Use cached results — instant display
                images.clear()
                images.addAll(imgs)
                sizeGroups = cached.sizeGroups
                similarGroups = cached.similarGroups
                loading = false
                hashProgress = 0
            } else {
                // Progressive: show size groups immediately (no hashing needed)
                images.clear()
                images.addAll(imgs)
                val sizeMap = imgs.groupBy { it.size }.filter { it.value.size > 1 }.values.toList()
                val sizeGroupsResult = sizeMap.sortedByDescending { it.sumOf { i -> i.size } }
                sizeGroups = sizeGroupsResult
                hashProgress = 0
                // Compute hashes progressively, update similar groups as we go
                val hashes = mutableMapOf<Long, Long>()
                var progress = 0
                for (img in imgs) {
                    hashes[img.id] = ImageHash.pHash(context, img.uri)
                    progress++
                    hashProgress = progress
                }
                // Group similar images (Hamming distance ≤ 10 = ≥84% similar)
                val visited = mutableSetOf<Long>()
                val groups = mutableListOf<SimilarGroup>()
                for (img in imgs) {
                    if (img.id in visited) continue
                    val group = mutableListOf(img)
                    val groupHashes = mutableListOf(hashes[img.id] ?: 0L)
                    visited.add(img.id)
                    for (other in imgs) {
                        if (other.id == img.id || other.id in visited) continue
                        val h1 = hashes[img.id] ?: 0L
                        val h2 = hashes[other.id] ?: 0L
                        if (ImageHash.hammingDistance(h1, h2) <= 10) {
                            group.add(other)
                            groupHashes.add(h2)
                            visited.add(other.id)
                        }
                    }
                    if (group.size > 1) {
                        var minSim = 100
                        for (i in group.indices) {
                            for (j in i + 1 until group.size) {
                                val sim = ImageHash.similarity(groupHashes[i], groupHashes[j])
                                if (sim < minSim) minSim = sim
                            }
                        }
                        groups.add(SimilarGroup(group, minSim))
                    }
                }
                val similarResult = groups.sortedByDescending { it.images.size }
                // Save cache
                saveCache(context, CompareCache(imgs.size, hashes, sizeGroupsResult, similarResult))
                similarGroups = similarResult
                loading = false
            }
        }.start()
    }

    LaunchedEffect(hasPermission.value) {
        if (hasPermission.value && images.isEmpty() && !loading) {
            loadImages()
        }
    }

    fun removeDeletedFromGroups(deletedIds: Set<Long>) {
        sizeGroups = sizeGroups.mapNotNull { group ->
            val filtered = group.filterNot { it.id in deletedIds }
            if (filtered.size > 1) filtered else null
        }
        similarGroups = similarGroups.mapNotNull { group ->
            val filtered = group.images.filterNot { it.id in deletedIds }
            if (filtered.size > 1) SimilarGroup(filtered, group.minSimilarity) else null
        }
        // Update cache so next open doesn't need full rescan
        updateCacheAfterDelete(context, deletedIds)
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
            if (hashProgress > 0 && similarGroups.isEmpty()) {
                LinearProgressIndicator(
                    progress = { (hashProgress.coerceIn(1, 100)) / 100f },
                    modifier = Modifier.fillMaxWidth()
                )
                Text("正在分析相似图片… ($hashProgress 张)", modifier = Modifier.padding(8.dp))
            }

            TabRow(selectedTabIndex = tabIndex) {
                Tab(selected = tabIndex == 0, onClick = { tabIndex = 0 }, text = { Text("同大小") })
                Tab(selected = tabIndex == 1, onClick = { tabIndex = 1 }, text = { Text("相似图片") })
            }

            when (tabIndex) {
                0 -> SameSizeTab(
                    groups = sizeGroups,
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
                    }
                )
                1 -> SimilarTab(
                    groups = similarGroups,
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
                    }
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
                    val deletedIds = toDelete.map { it.id }.toSet()
                    toDelete.forEach { RecycleBin.recycle(context, it) }
                    // Remove deleted from displayed groups
                    removeDeletedFromGroups(deletedIds)
                    selected.clear()
                    selectionMode = false
                    confirmDelete = false
                    Toast.makeText(context, "已移入回收站 ${toDelete.size} 张", Toast.LENGTH_SHORT).show()
                }) { Text("移入回收站") }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text("取消") }
            }
        )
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
}

@Composable
private fun SameSizeTab(
    groups: List<List<ImageItem>>,
    selected: SnapshotStateList<Long>,
    selectionMode: Boolean,
    onToggleSelect: (ImageItem) -> Unit,
    onGroupClick: (List<ImageItem>) -> Unit,
    formatSize: (Long) -> String,
    onLongClick: (ImageItem) -> Unit,
    onImageClick: (ImageItem) -> Unit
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
                selectedIds = selected,
                selectionMode = selectionMode,
                onToggleSelect = onToggleSelect,
                onGroupClick = { onGroupClick(group) },
                onLongClick = onLongClick,
                onImageClick = onImageClick
            )
        }
    }
}

@Composable
private fun SimilarTab(
    groups: List<SimilarGroup>,
    selected: SnapshotStateList<Long>,
    selectionMode: Boolean,
    onToggleSelect: (ImageItem) -> Unit,
    onLongClick: (ImageItem) -> Unit,
    onImageClick: (ImageItem) -> Unit
) {
    if (groups.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("没有发现相似图片")
                Text(
                    "相似度 ≥ 84%",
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
                selectedIds = selected,
                selectionMode = selectionMode,
                onToggleSelect = onToggleSelect,
                onGroupClick = {},
                onLongClick = onLongClick,
                onImageClick = onImageClick
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GroupCard(
    title: String,
    images: List<ImageItem>,
    selectedIds: SnapshotStateList<Long>,
    selectionMode: Boolean,
    onToggleSelect: (ImageItem) -> Unit,
    onGroupClick: () -> Unit,
    onLongClick: (ImageItem) -> Unit,
    onImageClick: (ImageItem) -> Unit
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
    ) {
        Column(modifier = Modifier.padding(8.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier
                    .padding(bottom = 4.dp)
                    .clickable { onGroupClick() }
            )
            val rows = images.chunked(3)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                rows.forEach { rowImages ->
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        rowImages.forEach { img ->
                            val isSelected = selectedIds.contains(img.id)
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .aspectRatio(1f)
                                    .clip(RoundedCornerShape(8.dp))
                            ) {
                                AsyncImage(
                                    model = img.uri,
                                    contentDescription = img.displayName,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                                if (isSelected) {
                                    Box(
                                        modifier = Modifier.fillMaxSize().background(Color(0x66000000)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            Icons.Filled.Check,
                                            contentDescription = "已选",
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
                                            onLongClick = { onLongClick(img) }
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
        }
    }
}
