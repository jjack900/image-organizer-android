package com.example.imageorganizer.ui.screen

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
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
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.example.imageorganizer.data.ImageRepository
import com.example.imageorganizer.data.OrganizeHelper
import com.example.imageorganizer.data.RecycleBin
import com.example.imageorganizer.model.ImageItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 按勾选整理：勾选图片 -> SAF 选目标目录 -> 复制或移动。
 * 移动 = 先复制到目标目录，成功后把原图移入 App 回收站（可恢复），不做永久删除。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun OrganizeSelectedScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { context.getSharedPreferences("organize_settings", Context.MODE_PRIVATE) }

    val images = remember { mutableStateListOf<ImageItem>() }
    val selected = remember { mutableStateListOf<Long>() }
    var targetTree by remember {
        mutableStateOf(prefs.getString("target_tree", null)?.let { Uri.parse(it) })
    }
    var mode by remember { mutableStateOf(0) } // 0=复制, 1=移动
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf(false) }
    var viewerIndex by remember { mutableStateOf<Int?>(null) }

    val pickDir = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            } catch (_: Exception) {
            }
            targetTree = uri
            prefs.edit().putString("target_tree", uri.toString()).apply()
            message = ""
        }
    }

    LaunchedEffect(Unit) {
        val excluded = withContext(Dispatchers.IO) { RecycleBin.allUriStrings(context) }
        val loaded = withContext(Dispatchers.IO) {
            ImageRepository.loadImages(context).filterNot { it.uri.toString() in excluded }
        }
        images.clear()
        images.addAll(loaded)
    }

    fun runOrganize() {
        val tree = targetTree ?: return
        val chosen = images.filter { it.id in selected }
        if (chosen.isEmpty() || busy) return
        busy = true
        message = "正在整理 ${chosen.size} 张…"
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                OrganizeHelper.organize(
                    context,
                    chosen,
                    tree,
                    if (mode == 0) OrganizeHelper.Mode.COPY else OrganizeHelper.Mode.MOVE
                )
            }
            busy = false
            message = if (result.error != null) {
                "整理失败：${result.error}"
            } else {
                "完成：成功 ${result.success} 张，失败 ${result.failed} 张\n文件夹：${result.folderName}"
            }
            if (result.success > 0) {
                val ids = chosen.map { it.id }.toSet()
                images.removeAll { it.id in ids }
                selected.clear()
                Toast.makeText(context, "已整理 ${result.success} 张", Toast.LENGTH_SHORT).show()
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(if (selected.isEmpty()) "按勾选整理" else "已选 ${selected.size} 张")
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    TextButton(
                        onClick = {
                            if (selected.size == images.size && images.isNotEmpty()) {
                                selected.clear()
                            } else {
                                selected.clear()
                                selected.addAll(images.map { it.id })
                            }
                        }
                    ) {
                        Text(if (selected.size == images.size && images.isNotEmpty()) "全不选" else "全选")
                    }
                }
            )
        }
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = if (targetTree == null) "目标文件夹：未选择" else "目标文件夹：已授权（自动新建子文件夹）",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { pickDir.launch(null) }) {
                        Text(if (targetTree == null) "选择目标文件夹" else "更换文件夹")
                    }
                    FilterChip(
                        selected = mode == 0,
                        onClick = { mode = 0 },
                        label = { Text("复制（保留原图）") }
                    )
                    FilterChip(
                        selected = mode == 1,
                        onClick = { mode = 1 },
                        label = { Text("移动（原图进回收站）") }
                    )
                }
                if (busy) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                if (message.isNotBlank()) {
                    Text(message, style = MaterialTheme.typography.bodySmall)
                }
            }

            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 96.dp),
                modifier = Modifier.fillMaxSize().weight(1f),
                contentPadding = PaddingValues(8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                itemsIndexed(images, key = { _, img -> img.id }) { index, img ->
                    val checked = img.id in selected
                    Box(
                        modifier = Modifier
                            .aspectRatio(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .combinedClickable(
                                onClick = {
                                    if (checked) selected.remove(img.id) else selected.add(img.id)
                                },
                                onDoubleClick = { viewerIndex = index }
                            )
                    ) {
                        AsyncImage(
                            model = img.uri,
                            contentDescription = img.displayName,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                        if (checked) {
                            Box(
                                modifier = Modifier.fillMaxSize().background(Color(0x55000000)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    Icons.Filled.Check,
                                    contentDescription = "已选",
                                    tint = Color.White,
                                    modifier = Modifier.size(28.dp)
                                )
                            }
                        }
                    }
                }
            }

            Surface(tonalElevation = 2.dp) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        "双击图片可放大核对；移动 = 复制后原图移入回收站，可恢复",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Button(
                        onClick = { confirm = true },
                        enabled = targetTree != null && selected.isNotEmpty() && !busy,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            if (selected.isEmpty()) "请先勾选图片" else "开始整理（${selected.size} 张）"
                        )
                    }
                }
            }
        }
    }

    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("确认整理") },
            text = {
                Text(
                    "将 ${selected.size} 张图片${if (mode == 0) "复制" else "移动"}到目标文件夹？" +
                        "\n\n系统会在目标目录下新建「整理_时间」子文件夹。"
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirm = false
                    runOrganize()
                }) { Text("开始") }
            },
            dismissButton = {
                TextButton(onClick = { confirm = false }) { Text("取消") }
            }
        )
    }

    viewerIndex?.let { index ->
        ImageViewerDialog(
            images = images.toList(),
            startIndex = index,
            onDismiss = { viewerIndex = null }
        )
    }
}
