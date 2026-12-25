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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.core.content.ContextCompat
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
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
import com.example.imageorganizer.data.DeleteRecords
import com.example.imageorganizer.data.ImageRepository
import com.example.imageorganizer.data.OrganizeHelper
import com.example.imageorganizer.data.RecycleBin
import com.example.imageorganizer.model.ImageItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 按勾选整理：可选起止日期过滤 -> 勾选图片 -> SAF 选目标目录 + 自定义子文件夹名 -> 复制或移动。
 * 移动 = 复制到目标文件夹后，经系统确认把原图从相册移除（不是移入 App 回收站）。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun OrganizeSelectedScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { context.getSharedPreferences("organize_settings", Context.MODE_PRIVATE) }

    val allImages = remember { mutableStateListOf<ImageItem>() }
    val selected = remember { mutableStateListOf<Long>() }
    var dateRange by remember { mutableStateOf(loadDateRangeFilter(prefs)) }
    val images by remember(dateRange) {
        derivedStateOf { allImages.filter { matchesDateRange(it.dateAdded, dateRange) } }
    }
    var useGallery by remember { mutableStateOf(prefs.getBoolean("use_gallery", true)) }
    var targetTree by remember {
        mutableStateOf(prefs.getString("target_tree", null)?.let { Uri.parse(it) })
    }
    var folderName by remember {
        mutableStateOf(prefs.getString("folder_name", "相册") ?: "相册")
    }
    var mode by remember { mutableStateOf(0) } // 0=复制, 1=移动
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf(false) }
    var viewerIndex by remember { mutableStateOf<Int?>(null) }

    // 移动确认期间暂存的状态
    var lastOutcome by remember { mutableStateOf<OrganizeHelper.Result?>(null) }
    var lastChosen by remember { mutableStateOf<List<ImageItem>>(emptyList()) }
    var deleteTargets by remember { mutableStateOf<List<ImageItem>>(emptyList()) }

    var releasedTreeUris by remember { mutableStateOf<List<Uri>>(emptyList()) }

    val pickDir = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val uri = if (result.resultCode == Activity.RESULT_OK) result.data?.data else null
        // 先恢复打开前为清除 DocumentsUI 缓存而临时释放的其他目录授权，
        // 再授权本次新选目录，保证新目录成为最新位置。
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

    fun finalizeOrganize(moved: Boolean) {
        val outcome = lastOutcome ?: return
        busy = false
        message = when {
            outcome.error != null -> "整理失败：${outcome.error}"
            moved -> "已移动 ${outcome.success} 张到「${outcome.folderName}」，原图已从相册移除（失败 ${outcome.failed} 张）"
            else -> "已复制 ${outcome.success} 张到「${outcome.folderName}」（失败 ${outcome.failed} 张）"
        }
        if (outcome.success > 0) {
            val ids = (if (moved) deleteTargets else lastChosen).map { it.id }.toSet()
            allImages.removeAll { it.id in ids }
            selected.clear()
            Toast.makeText(context, "已整理 ${outcome.success} 张", Toast.LENGTH_SHORT).show()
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
                        context, it.displayName, it.size, it.uri.toString(), folderName
                    )
                }
                finalizeOrganize(moved = true)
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
        val visibleIds = images.map { it.id }.toSet()
        selected.removeAll { it !in visibleIds }
    }

    fun runOrganize() {
        val tree = if (useGallery) null else targetTree
        if (!useGallery && tree == null) return
        val chosen = images.filter { it.id in selected }
        if (chosen.isEmpty() || busy) return
        busy = true
        lastChosen = chosen
        message = "正在整理 ${chosen.size} 张…"
        val organizeMode = if (mode == 0) OrganizeHelper.Mode.COPY else OrganizeHelper.Mode.MOVE
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                if (useGallery) {
                    OrganizeHelper.organizeToGallery(context, chosen, organizeMode, folderName)
                } else {
                    OrganizeHelper.organize(context, chosen, tree!!, organizeMode, folderName)
                }
            }
            lastOutcome = result
            if (mode != 1 || result.error != null || result.movedUris.isEmpty()) {
                withContext(Dispatchers.Main) { finalizeOrganize(moved = false) }
                return@launch
            }

            // 移动：复制已成功，弹一次系统确认框删除原图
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
                    DeleteRecords.addMoved(context, it.displayName, it.size, it.uri.toString(), folderName)
                }
                finalizeOrganize(moved = true)
            }
        }
    }

    val requestWrite = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) runOrganize()
        else message = "Android 9 及以下需要存储写入权限才能保存到系统相册"
    }

    fun requestOrganize() {
        if (useGallery && Build.VERSION.SDK_INT <= Build.VERSION_CODES.P &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE)
            != PackageManager.PERMISSION_GRANTED
        ) {
            requestWrite.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else {
            runOrganize()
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
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = if (useGallery) {
                            "目标位置：手机系统相册（Pictures/${folderName.ifBlank { "相册" }}）"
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
                    value = folderName,
                    onValueChange = {
                        folderName = it
                        prefs.edit().putString("folder_name", it).apply()
                    },
                    label = { Text("新建文件夹名（默认：相册）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                DateRangeFilter(
                    state = dateRange,
                    onChange = {
                        dateRange = it
                        saveDateRangeFilter(prefs, it)
                    },
                    matchedCount = images.size,
                    totalCount = allImages.size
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
                        "双击图片可放大核对；移动会在复制成功后弹系统确认框，确认后原图从相册移除（删除记录可查）",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Button(
                        onClick = { confirm = true },
                        enabled = (useGallery || targetTree != null) && selected.isNotEmpty() && !busy,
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
                    "将 ${selected.size} 张图片${if (mode == 0) "复制" else "移动"}到" +
                        (if (useGallery) "系统相册「Pictures/${folderName.ifBlank { "相册" }}」" else "「${folderName.ifBlank { "相册" }}」文件夹") +
                        "？\n\n" +
                        (if (mode == 1) "复制成功后会弹系统确认框，确认后原图从相册移除。" else "原图会保留在相册。")
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirm = false
                    requestOrganize()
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
