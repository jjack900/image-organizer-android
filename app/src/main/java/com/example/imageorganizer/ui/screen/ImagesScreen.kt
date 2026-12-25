package com.example.imageorganizer.ui.screen

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.example.imageorganizer.data.ImageRepository
import com.example.imageorganizer.data.RecycleBin
import com.example.imageorganizer.model.ImageItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun ImagesScreen(
    onImageClick: (ImageItem) -> Unit,
    onOpenRecycleBin: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val images = remember { mutableStateListOf<ImageItem>() }
    val hasPermission = remember { mutableStateOf(false) }
    var selectionMode by remember { mutableStateOf(false) }
    val selected = remember { mutableStateListOf<Long>() }
    var confirmDelete by remember { mutableStateOf(false) }
    var viewerIndex by remember { mutableStateOf<Int?>(null) }

    val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Manifest.permission.READ_MEDIA_IMAGES
    } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
    }

    fun reload() {
        // 扫描 + 回收站过滤全部放到后台线程，避免 8000 张时卡死主线程；
        // 回收站 URI 只读一次成 Set，杜绝每张图片都解析一次 JSON 的 O(N²)。
        scope.launch(Dispatchers.IO) {
            val recycled = RecycleBin.allUriStrings(context)
            val loaded = ImageRepository.loadImages(context)
                .filterNot { it.uri.toString() in recycled }
            withContext(Dispatchers.Main) {
                images.clear()
                images.addAll(loaded)
            }
        }
    }

    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasPermission.value = granted
        if (granted) reload()
    }

    LaunchedEffect(Unit) {
        hasPermission.value =
            context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
        if (hasPermission.value) reload()
    }

    Scaffold(
        topBar = {
            if (selectionMode) {
                TopAppBar(
                    title = { Text("已选择 ${selected.size} 项") },
                    navigationIcon = {
                        IconButton(onClick = {
                            selectionMode = false
                            selected.clear()
                        }) {
                            Icon(Icons.Filled.Close, contentDescription = "退出管理")
                        }
                    },
                    actions = {
                        TextButton(onClick = {
                            if (selected.size == images.size) {
                                selected.clear()
                            } else {
                                selected.clear()
                                selected.addAll(images.map { it.id })
                            }
                        }) {
                            Text(if (selected.size == images.size) "取消全选" else "全选")
                        }
                    }
                )
            } else {
                TopAppBar(
                    title = { Text("图片") },
                    actions = {
                        TextButton(onClick = onOpenRecycleBin) { Text("回收站") }
                        IconButton(onClick = { selectionMode = true }) {
                            Icon(Icons.Filled.Check, contentDescription = "管理")
                        }
                        if (hasPermission.value) {
                            IconButton(onClick = { reload() }) {
                                Icon(Icons.Filled.Refresh, contentDescription = "重新扫描")
                            }
                        }
                    }
                )
            }
        },
        bottomBar = {
            if (selectionMode) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("已选择 ${selected.size} 项", style = MaterialTheme.typography.bodyMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = {
                            selectionMode = false
                            selected.clear()
                        }) { Text("取消") }
                        Button(
                            onClick = { if (selected.isNotEmpty()) confirmDelete = true },
                            enabled = selected.isNotEmpty(),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.error
                            )
                        ) { Text("删除") }
                    }
                }
            }
        }
    ) { padding ->
        if (!hasPermission.value) {
            Box(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text("需要读取相册权限才能扫描本机图片")
                    Button(onClick = { launcher.launch(permission) }) {
                        Text("授权并扫描")
                    }
                }
            }
            return@Scaffold
        }

        if (images.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentAlignment = Alignment.Center
            ) {
                Text("没有找到图片")
            }
            return@Scaffold
        }

        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 112.dp),
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            itemsIndexed(images, key = { _, it -> it.id }) { index, item ->
                val isSelected = selected.contains(item.id)
                Column(
                    modifier = Modifier.combinedClickable(
                        onClick = {
                            if (selectionMode) {
                                if (isSelected) selected.remove(item.id) else selected.add(item.id)
                            } else {
                                onImageClick(item)
                            }
                        },
                        onLongClick = {
                            selectionMode = true
                            if (!isSelected) selected.add(item.id)
                        },
                        onDoubleClick = {
                            if (!selectionMode) viewerIndex = index
                        }
                    )
                ) {
                    Box(modifier = Modifier.fillMaxWidth().aspectRatio(1f)) {
                        AsyncImage(
                            model = item.uri,
                            contentDescription = item.displayName,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(8.dp))
                        )
                        if (selectionMode) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(6.dp)
                                    .size(24.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (isSelected) MaterialTheme.colorScheme.primary
                                        else Color(0x66000000)
                                    )
                                    .border(2.dp, Color.White, CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                if (isSelected) {
                                    Icon(
                                        Icons.Filled.Check,
                                        contentDescription = null,
                                        tint = Color.White,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    }
                    Text(
                        text = item.displayName,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                    Text(
                        text = item.dimensions,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("移入回收站") },
            text = { Text("将 ${selected.size} 张图片移入 App 回收站，之后可在回收站恢复。") },
            confirmButton = {
                TextButton(onClick = {
                    val targets = images.filter { selected.contains(it.id) }
                    val count = targets.size
                    val ids = targets.map { it.id }.toSet()
                    images.removeAll { it.id in ids }
                    confirmDelete = false
                    selectionMode = false
                    selected.clear()
                    // 立即反馈；后台一次性批量备份（256KB 缓冲 + 单次 JSON 写入）
                    Toast.makeText(context, "已移入回收站 $count 张", Toast.LENGTH_SHORT).show()
                    scope.launch(Dispatchers.IO) {
                        val done = RecycleBin.recycleBatch(
                            context, targets,
                            if (count > 20) onProgress@{ d, t ->
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(context, "备份中 $d/$t…", Toast.LENGTH_SHORT).show()
                                }
                            } else null
                        )
                        if (done < count) {
                            withContext(Dispatchers.Main) {
                                Toast.makeText(context, "有 ${count - done} 张备份失败，已恢复到列表", Toast.LENGTH_SHORT).show()
                                reload()
                            }
                        }
                    }
                }) { Text("删除") }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text("取消") }
            }
        )
    }

    // Double tap a thumbnail -> full-screen zoomable viewer
    viewerIndex?.let { start ->
        ImageViewerDialog(
            images = images.toList(),
            startIndex = start,
            onDismiss = { viewerIndex = null }
        )
    }
}
