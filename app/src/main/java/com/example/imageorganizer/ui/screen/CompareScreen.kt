package com.example.imageorganizer.ui.screen

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import coil.compose.AsyncImage
import com.example.imageorganizer.data.ImageHash
import com.example.imageorganizer.data.ImageRepository
import com.example.imageorganizer.data.RecycleBin
import com.example.imageorganizer.model.ImageItem

private data class SimilarGroup(
    val images: List<ImageItem>,
    val minSimilarity: Int
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun CompareScreen() {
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

    fun loadImages() {
        if (!hasPermission.value) return
        loading = true
        Thread {
            val imgs = ImageRepository.loadImages(context)
            // Group by exact size
            val sizeMap = imgs.groupBy { it.size }.filter { it.value.size > 1 }.values.toList()
            sizeGroups = sizeMap.sortedByDescending { it.sumOf { i -> i.size } }
            // Compute pHash for similar grouping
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
                    // Compute min pairwise similarity within group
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
            similarGroups = groups.sortedByDescending { it.images.size }
            images.clear()
            images.addAll(imgs)
            loading = false
        }.start()
    }

    LaunchedEffect(hasPermission.value) {
        if (hasPermission.value && images.isEmpty() && !loading) {
            loadImages()
        }
    }

    fun formatSize(bytes: Long): String {
        val kb = bytes / 1024.0
        return if (kb < 1024) "${kb.toInt()} KB" else String.format("%.1f MB", kb / 1024)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        if (selectionMode) {
                            "已选 ${selected.size} 张"
                        } else {
                            "对比"
                        }
                    )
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
                    IconButton(onClick = { loadImages() }) {
                        Icon(Icons.Filled.Refresh, contentDescription = "刷新")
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
        Column(
            modifier = Modifier.fillMaxSize().padding(padding)
        ) {
            if (loading) {
                LinearProgressIndicator(
                    progress = { (hashProgress.coerceIn(1, 100)) / 100f },
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    "正在分析图片… ($hashProgress 张)",
                    modifier = Modifier.padding(8.dp)
                )
            }

            TabRow(selectedTabIndex = tabIndex) {
                Tab(selected = tabIndex == 0, onClick = { tabIndex = 0 }, text = { Text("同大小") })
                Tab(selected = tabIndex == 1, onClick = { tabIndex = 1 }, text = { Text("相似图片") })
            }

            when (tabIndex) {
                0 -> SameSizeTab(
                    groups = sizeGroups,
                    images = images,
                    selected = selected,
                    selectionMode = selectionMode,
                    onToggleSelect = {
                        if (selectionMode) {
                            if (selected.contains(it.id)) selected.remove(it.id) else selected.add(it.id)
                        } else {
                            selectionMode = true
                            selected.add(it.id)
                        }
                    },
                    onGroupClick = {
                        if (!selectionMode) {
                            selectionMode = true
                            selected.clear()
                            selected.addAll(it.map { img -> img.id })
                        }
                    },
                    formatSize = ::formatSize,
                    onLongClick = {
                        selectionMode = true
                        selected.add(it.id)
                    }
                )
                1 -> SimilarTab(
                    groups = similarGroups,
                    selected = selected,
                    selectionMode = selectionMode,
                    onToggleSelect = {
                        if (selectionMode) {
                            if (selected.contains(it.id)) selected.remove(it.id) else selected.add(it.id)
                        } else {
                            selectionMode = true
                            selected.add(it.id)
                        }
                    },
                    onLongClick = {
                        selectionMode = true
                        selected.add(it.id)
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
                    toDelete.forEach { RecycleBin.recycle(context, it) }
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
}

@Composable
private fun SameSizeTab(
    groups: List<List<ImageItem>>,
    images: SnapshotStateList<ImageItem>,
    selected: SnapshotStateList<Long>,
    selectionMode: Boolean,
    onToggleSelect: (ImageItem) -> Unit,
    onGroupClick: (List<ImageItem>) -> Unit,
    formatSize: (Long) -> String,
    onLongClick: (ImageItem) -> Unit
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
                onLongClick = onLongClick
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
    onLongClick: (ImageItem) -> Unit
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
                onLongClick = onLongClick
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
    onLongClick: (ImageItem) -> Unit
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
    ) {
        Column(modifier = Modifier.padding(8.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.padding(bottom = 4.dp)
            )
            // Simple 3-column grid (non-lazy, safe inside LazyColumn items)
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
                                            onClick = {
                                                if (selectionMode) onToggleSelect(img) else onGroupClick()
                                            },
                                            onLongClick = { onLongClick(img) }
                                        )
                                )
                            }
                        }
                        // Fill empty slots to keep row layout consistent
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
