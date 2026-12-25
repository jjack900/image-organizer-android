package com.example.imageorganizer.ui.screen

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.IntentSenderRequest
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
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.example.imageorganizer.data.DeleteRecords
import com.example.imageorganizer.data.ImageRepository
import com.example.imageorganizer.data.OrganizeHelper
import com.example.imageorganizer.data.RecycleBin
import com.example.imageorganizer.model.ImageItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 按日期归档：按「年份 / 月份」目录结构归档图片（目标/按日期归档/2025/09/IMG.jpg）。
 * 可选起止日期过滤，可勾选图片，支持复制或移动（移动需系统确认删除原图）。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun DateArchiveScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { context.getSharedPreferences("date_archive_settings", Context.MODE_PRIVATE) }

    val allImages = remember { mutableStateListOf<ImageItem>() }
    val selected = remember { mutableStateListOf<Long>() }
    var useGallery by remember { mutableStateOf(prefs.getBoolean("use_gallery", true)) }
    var targetTree by remember {
        mutableStateOf(prefs.getString("target_tree", null)?.let { Uri.parse(it) })
    }
    var rootFolder by remember {
        mutableStateOf(prefs.getString("root_folder", "按日期归档") ?: "按日期归档")
    }
    var mode by remember { mutableStateOf(0) } // 0=复制, 1=移动
    var dateRange by remember { mutableStateOf(loadDateRangeFilter(prefs)) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf(false) }
    var viewerImages by remember { mutableStateOf<List<ImageItem>>(emptyList()) }
    var viewerIndex by remember { mutableStateOf<Int?>(null) }

    var lastOutcome by remember { mutableStateOf<OrganizeHelper.Result?>(null) }
    var deleteTargets by remember { mutableStateOf<List<ImageItem>>(emptyList()) }

    val visibleImages by remember(dateRange) {
        derivedStateOf { allImages.filter { matchesDateRange(it.dateAdded, dateRange) } }
    }
    val groups = remember(visibleImages) {
        visibleImages.groupBy { OrganizeHelper.yearMonthOf(it.dateAdded) }
            .toList()
            .sortedByDescending { (ym, _) -> "${ym.first}-${ym.second}" }
    }

    var releasedTreeUris by remember { mutableStateOf<List<Uri>>(emptyList()) }

    val pickDir = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val uri = if (result.resultCode == Activity.RESULT_OK) result.data?.data else null
        OrganizeHelper.restorePersistedTreePermissions(context, releasedTreeUris)
        releasedTreeUris = emptyList()
        if (uri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            } catch (_: Exception) {
            }
            useGallery = false
            targetTree = uri
            prefs.edit()
                .putString("target_tree", uri.toString())
                .putBoolean("use_gallery", false)
                .apply()
            message = ""
        } else {
            message = "已取消选择目录，仍使用手机系统相册"
        }
    }

    fun finalizeArchive(moved: Boolean) {
        val outcome = lastOutcome ?: return
        busy = false
        val folderInfo = if (outcome.folders.isNotEmpty()) {
            "（${outcome.folders.size} 个年/月文件夹：${outcome.folders.take(3).joinToString("、")}${if (outcome.folders.size > 3) " 等" else ""}）"
        } else ""
        message = when {
            outcome.error != null -> "归档失败：${outcome.error}"
            moved -> "已移动 ${outcome.success} 张按年/月归档到「${outcome.folderName}」$folderInfo，原图已从相册移除（失败 ${outcome.failed} 张）"
            else -> "已复制 ${outcome.success} 张按年/月归档到「${outcome.folderName}」$folderInfo（失败 ${outcome.failed} 张）"
        }
        if (outcome.success > 0) {
            val ids = if (moved) deleteTargets.map { it.id }.toSet() else selected.toSet()
            allImages.removeAll { it.id in ids }
            selected.clear()
            Toast.makeText(context, "已归档 ${outcome.success} 张", Toast.LENGTH_SHORT).show()
        }
    }

    val deleteLauncher: ActivityResultLauncher<IntentSenderRequest> =
        rememberLauncherForActivityResult(
            ActivityResultContracts.StartIntentSenderForResult()
        ) { result ->
            if (deleteTargets.isEmpty()) return@rememberLauncherForActivityResult
            if (result.resultCode == Activity.RESULT_OK) {
                deleteTargets.forEach {
                    DeleteRecords.addMoved(
                        context, it.displayName, it.size, it.uri.toString(), rootFolder
                    )
                }
                finalizeArchive(moved = true)
            } else {
                busy = false
                message = "已复制 ${lastOutcome?.success ?: 0} 张；取消了删除确认，原图仍在相册"
                selected.clear()
            }
            deleteTargets = emptyList()
        }

    LaunchedEffect(Unit) {
        val excluded = withContext(Dispatchers.IO) { RecycleBin.allUriStrings(context) }
        val loaded = withContext(Dispatchers.IO) {
            ImageRepository.loadImages(context).filterNot { it.uri.toString() in excluded }
        }
        allImages.clear()
        allImages.addAll(loaded)
    }

    LaunchedEffect(dateRange) {
        val visibleIds = visibleImages.map { it.id }.toSet()
        selected.removeAll { it !in visibleIds }
    }

    fun runArchive() {
        val tree = if (useGallery) null else targetTree
        if (!useGallery && tree == null) return
        val chosen = visibleImages.filter { it.id in selected }
        if (chosen.isEmpty() || busy) return
        busy = true
        message = "正在按年/月归档 ${chosen.size} 张…"
        val archiveMode = if (mode == 0) OrganizeHelper.Mode.COPY else OrganizeHelper.Mode.MOVE
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                if (useGallery) {
                    OrganizeHelper.organizeByDateToGallery(context, chosen, archiveMode, rootFolder)
                } else {
                    OrganizeHelper.organizeByDate(context, chosen, tree!!, archiveMode, rootFolder)
                }
            }
            lastOutcome = result
            if (mode != 1 || result.error != null || result.movedUris.isEmpty()) {
                withContext(Dispatchers.Main) { finalizeArchive(moved = false) }
                return@launch
            }

            deleteTargets = chosen.filter { it.uri in result.movedUris.toSet() }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val pending = try {
                    MediaStore.createDeleteRequest(context.contentResolver, result.movedUris)
                } catch (e: Exception) {
                    null
                }
                if (pending != null) {
                    withContext(Dispatchers.Main) {
                        deleteLauncher.launch(IntentSenderRequest.Builder(pending.intentSender).build())
                    }
                    return@launch
                }
            }
            result.movedUris.forEach { uri ->
                try {
                    context.contentResolver.delete(uri, null, null)
                } catch (_: Exception) {
                }
            }
            withContext(Dispatchers.Main) {
                deleteTargets.forEach {
                    DeleteRecords.addMoved(context, it.displayName, it.size, it.uri.toString(), rootFolder)
                }
                finalizeArchive(moved = true)
            }
        }
    }

    val requestWrite = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) runArchive()
        else message = "Android 9 及以下需要存储写入权限才能保存到系统相册"
    }

    fun requestArchive() {
        if (useGallery && Build.VERSION.SDK_INT <= Build.VERSION_CODES.P &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE)
            != PackageManager.PERMISSION_GRANTED
        ) {
            requestWrite.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else {
            runArchive()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (selected.isEmpty()) "按日期归档" else "已选 ${selected.size} 张") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    TextButton(
                        onClick = {
                            if (selected.size == visibleImages.size && visibleImages.isNotEmpty()) {
                                selected.clear()
                            } else {
                                selected.clear()
                                selected.addAll(visibleImages.map { it.id })
                            }
                        }
                    ) {
                        Text(if (selected.size == visibleImages.size && visibleImages.isNotEmpty()) "全不选" else "全选")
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
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = if (useGallery) {
                            "目标位置：手机系统相册（Pictures/${rootFolder.ifBlank { "按日期归档" }}/年份/月份）"
                        } else {
                            "目标位置：自选目录（已授权）"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = {
                            releasedTreeUris = OrganizeHelper.releasePersistedTreePermissions(context)
                            pickDir.launch(OrganizeHelper.galleryTreePickerIntent(context))
                        }) {
                            Text(if (useGallery) "选择其他位置" else "更换目录")
                        }
                        if (!useGallery) {
                            TextButton(onClick = {
                                useGallery = true
                                prefs.edit().putBoolean("use_gallery", true).apply()
                                message = ""
                            }) {
                                Text("恢复系统相册")
                            }
                        }
                    }
                    if (useGallery) {
                        Text(
                            "默认已存系统相册，直接勾选即可；仅在想存到 Download 等位置时点「选择其他位置」",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = mode == 0,
                        onClick = { mode = 0 },
                        label = { Text("复制（保留原图）") }
                    )
                    FilterChip(
                        selected = mode == 1,
                        onClick = { mode = 1 },
                        label = { Text("移动（原图移出相册）") }
                    )
                }
                OutlinedTextField(
                    value = rootFolder,
                    onValueChange = {
                        rootFolder = it
                        prefs.edit().putString("root_folder", it).apply()
                    },
                    label = { Text("归档根文件夹（默认：按日期归档）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                DateRangeFilter(
                    state = dateRange,
                    onChange = {
                        dateRange = it
                        saveDateRangeFilter(prefs, it)
                    },
                    matchedCount = visibleImages.size,
                    totalCount = allImages.size
                )
                Text(
                    "归档结构：${if (useGallery) "Pictures/" else "目标目录/"}${rootFolder.ifBlank { "按日期归档" }} / 年份 / 月份 / 图片，例如 2025/09/IMG_001.jpg",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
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
                groups.forEach { (ym, monthImages) ->
                    val monthIds = monthImages.map { it.id }.toSet()
                    val allInMonth = monthIds.all { it in selected }
                    item(
                        key = "header_${ym.first}_${ym.second}",
                        span = { GridItemSpan(maxLineSpan) }
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 6.dp, bottom = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                "${ym.first}年${ym.second} · ${monthImages.size} 张",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                            TextButton(
                                onClick = {
                                    if (allInMonth) selected.removeAll(monthIds)
                                    else selected.addAll(monthIds)
                                },
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                            ) {
                                Text(if (allInMonth) "取消本月" else "选本月", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                    items(monthImages, key = { it.id }) { img ->
                        val checked = img.id in selected
                        Box(
                            modifier = Modifier
                                .aspectRatio(1f)
                                .clip(RoundedCornerShape(8.dp))
                                .combinedClickable(
                                    onClick = {
                                        if (checked) selected.remove(img.id) else selected.add(img.id)
                                    },
                                    onDoubleClick = {
                                        viewerImages = visibleImages
                                        viewerIndex = visibleImages.indexOfFirst { it.id == img.id }
                                            .takeIf { it >= 0 }
                                    }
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
            }

            Surface(tonalElevation = 2.dp) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        "双击图片可放大核对；移动会在复制成功后弹系统确认框，确认后原图从相册移除（删除记录可查）",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Button(
                        onClick = { confirm = true },
                        enabled = (useGallery || targetTree != null) && selected.isNotEmpty() && !busy,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(if (selected.isEmpty()) "请先勾选图片" else "开始归档（${selected.size} 张）")
                    }
                }
            }
        }
    }

    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("确认按年/月归档") },
            text = {
                Text(
                    "将 ${selected.size} 张图片${if (mode == 0) "复制" else "移动"}到" +
                        (if (useGallery) "系统相册「Pictures/${rootFolder.ifBlank { "按日期归档" }} / 年份 / 月份」" else "「${rootFolder.ifBlank { "按日期归档" }} / 年份 / 月份」") +
                        "目录？\n\n" +
                        (if (mode == 1) "复制成功后会弹系统确认框，确认后原图从相册移除。" else "原图会保留在相册。")
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirm = false
                    requestArchive()
                }) { Text("开始") }
            },
            dismissButton = {
                TextButton(onClick = { confirm = false }) { Text("取消") }
            }
        )
    }

    viewerIndex?.let { index ->
        ImageViewerDialog(
            images = viewerImages,
            startIndex = index,
            onDismiss = { viewerIndex = null }
        )
    }
}
