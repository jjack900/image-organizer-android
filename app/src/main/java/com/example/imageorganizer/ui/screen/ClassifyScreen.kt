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
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.core.content.ContextCompat
import coil.compose.rememberAsyncImagePainter
import com.example.imageorganizer.data.AestheticEngine
import com.example.imageorganizer.data.ClassGroup
import com.example.imageorganizer.data.ClassifyEngine
import com.example.imageorganizer.data.Classification
import com.example.imageorganizer.data.CustomAlbums
import com.example.imageorganizer.data.DeleteRecord
import com.example.imageorganizer.data.DeleteRecords
import com.example.imageorganizer.data.ImageRepository
import com.example.imageorganizer.data.OcrTextCache
import com.example.imageorganizer.data.OrganizeHelper
import com.example.imageorganizer.data.QualityScorer
import com.example.imageorganizer.data.RecycleBin
import com.example.imageorganizer.model.ImageItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 相册分类（第一版）：
 * 以系统相册目录为主视图，叠加类别建议、卡证票据与出行片段；
 * 每张显示可核对的分类依据，支持改类别/整组命名，勾选后归档到
 * Pictures/相册分类/<类别>，移动走系统删除确认并写删除记录。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ClassifyScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val allImages = remember { mutableStateListOf<ImageItem>() }
    var ocrMap by remember { mutableStateOf<Map<Long, String>>(emptyMap()) }
    var segNames by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var overrides by remember { mutableStateOf<Map<Long, String>>(emptyMap()) }
    var view by remember { mutableStateOf(0) }
    val selected = remember { mutableStateListOf<Long>() }
    var expandedKeys by remember { mutableStateOf<Set<String>>(emptySet()) }
    var shownLimits by remember { mutableStateOf<Map<String, Int>>(emptyMap()) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var albumDialog by remember { mutableStateOf(false) }
    var moreExpanded by remember { mutableStateOf(false) }
    var albumInput by remember { mutableStateOf("") }
    var customAlbums by remember { mutableStateOf<Set<String>>(emptySet()) }
    var saveMode by remember { mutableStateOf(0) } // 0=复制, 1=移动
    var targetCategory by remember { mutableStateOf("") }
    var categoryDialog by remember { mutableStateOf(false) }
    var categoryInput by remember { mutableStateOf("") }
    var renameGroup by remember { mutableStateOf<ClassGroup?>(null) }
    var renameInput by remember { mutableStateOf("") }
    var viewer by remember { mutableStateOf<Pair<List<ImageItem>, Int>?>(null) }
    var lastOutcome by remember { mutableStateOf<OrganizeHelper.Result?>(null) }
    var moveTargets by remember { mutableStateOf<List<ImageItem>>(emptyList()) }
    var saveCategory by remember { mutableStateOf("") }
    // 出行片段的 AI 美学评分（离线 NIMA 模型），手动点按钮才运行，按指纹缓存。
    var aestheticScores by remember { mutableStateOf<Map<Long, Float>>(emptyMap()) }
    var aestheticRunning by remember { mutableStateOf(false) }
    var aestheticProgress by remember { mutableStateOf(0 to 0) }
    var aestheticError by remember { mutableStateOf("") }
    // 分组在 IO 协程计算（8000 张时避免主线程大计算），classifications/groups 走 state。
    var classifications by remember { mutableStateOf<Map<Long, Classification>>(emptyMap()) }
    var groups by remember { mutableStateOf<List<ClassGroup>>(emptyList()) }
    var truncated by remember { mutableStateOf(0) }

    val deleteLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (moveTargets.isEmpty()) return@rememberLauncherForActivityResult
        val outcome = lastOutcome
        if (result.resultCode == Activity.RESULT_OK) {
            DeleteRecords.addMovedBatch(
                context,
                moveTargets.map {
                    DeleteRecord(it.displayName, it.size, it.uri.toString(),
                        System.currentTimeMillis(), true, "相册分类/$saveCategory")
                }
            )
            val ids = moveTargets.map { it.id }.toSet()
            allImages.removeAll { it.id in ids }
            selected.clear()
            Toast.makeText(context, "已分类移动 ${outcome?.success ?: 0} 张", Toast.LENGTH_SHORT).show()
        } else {
            message = "已复制 ${outcome?.success ?: 0} 张；取消删除确认，原图仍在相册"
            selected.clear()
        }
        busy = false
        moveTargets = emptyList()
    }

    LaunchedEffect(Unit) {
        val excluded = withContext(Dispatchers.IO) { RecycleBin.allUriStrings(context) }
        val loaded = withContext(Dispatchers.IO) {
            ImageRepository.loadImages(context).filterNot { it.uri.toString() in excluded }
        }
        allImages.clear()
        allImages.addAll(loaded)
        ocrMap = withContext(Dispatchers.IO) { OcrTextCache.snapshot(context) }
        segNames = withContext(Dispatchers.IO) { ClassifyEngine.loadSegmentNames(context) }
        val cachedAes = withContext(Dispatchers.IO) { AestheticEngine.loadCache(context) }
        aestheticScores = loaded.mapNotNull { item ->
            cachedAes[QualityScorer.fingerprintOf(item)]?.let { item.id to it }
        }.toMap()
        customAlbums = withContext(Dispatchers.IO) {
            CustomAlbums.all(context) + CustomAlbums.discovered(context)
        }
    }

    val snapshot = allImages.toList()

    // 分组与分类在 IO 协程计算：8000 张图时避免主线程大计算（ANR/闪退）。
    LaunchedEffect(snapshot, ocrMap, overrides, segNames, view, customAlbums) {
        withContext(Dispatchers.IO) {
            classifications = snapshot.associate {
                it.id to ClassifyEngine.classify(it, ocrMap[it.id].orEmpty())
            } + overrides.mapValues { (_, cat) -> Classification(cat, "手动归类：$cat") }
            groups = when (view) {
                0 -> ClassifyEngine.groupsByBucket(snapshot, classifications)
                1 -> ClassifyEngine.groupsByCategory(snapshot, classifications)
                2 -> ClassifyEngine.groupsForDocuments(snapshot, classifications)
                3 -> ClassifyEngine.tripSegments(snapshot, segNames)
                else -> ClassifyEngine.groupsByCustomAlbums(snapshot, customAlbums)
            }
            truncated = if (view == 3) ClassifyEngine.truncatedSegmentCount(snapshot) else 0
        }
    }

    LaunchedEffect(groups) {
        val visible = groups.flatMap { it.items }.map { it.id }.toSet()
        selected.removeAll { it !in visible }
    }

    /** 手动触发出行片段的离线 AI 美学评分；仅显示小分数，不改变勾选状态。 */
    fun runAestheticScoring() {
        if (aestheticRunning || view != 3) return
        val targets = groups.flatMap { it.items.take(AestheticEngine.maxItemsPerSegment()) }
        if (targets.isEmpty()) return
        aestheticRunning = true
        aestheticError = ""
        scope.launch {
            val cache = withContext(Dispatchers.IO) { AestheticEngine.loadCache(context) }
            val pending = ArrayList<ImageItem>()
            for (item in targets) {
                val cached = cache[QualityScorer.fingerprintOf(item)]
                if (cached != null) aestheticScores = aestheticScores + (item.id to cached)
                else pending.add(item)
            }
            aestheticProgress = 0 to pending.size
            for (item in pending) {
                val score = withContext(Dispatchers.IO) { AestheticEngine.score(context, item) }
                if (score != null) {
                    cache[QualityScorer.fingerprintOf(item)] = score
                    aestheticScores = aestheticScores + (item.id to score)
                }
                aestheticProgress = aestheticProgress.copy(first = aestheticProgress.first + 1)
            }
            AestheticEngine.lastError()?.let { aestheticError = it }
            withContext(Dispatchers.IO) { AestheticEngine.saveCache(context, cache) }
            aestheticRunning = false
        }
    }

    fun finalizeCopy() {
        val outcome = lastOutcome ?: return
        busy = false
        if (outcome.success > 0) {
            selected.clear()
            Toast.makeText(context, "已分类复制 ${outcome.success} 张", Toast.LENGTH_SHORT).show()
        }
        message = if (outcome.error != null) "分类失败：${outcome.error}"
        else "已${if (saveMode == 1) "移动" else "复制"} ${outcome.success} 张到「相册分类/${outcome.folderName}」（失败 ${outcome.failed} 张）"
    }

    fun runClassify() {
        val chosen = snapshot.filter { it.id in selected }
        val cat = targetCategory.ifBlank { "未分类" }
        if (chosen.isEmpty() || busy) return
        busy = true
        confirm = false
        saveCategory = cat
        message = "正在分类 ${chosen.size} 张…"
        val helperMode = if (saveMode == 0) OrganizeHelper.Mode.COPY else OrganizeHelper.Mode.MOVE
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                OrganizeHelper.organizeToGallery(
                    context, chosen, helperMode, cat, "相册分类"
                )
            }
            lastOutcome = result
            if (saveMode != 1 || result.error != null || result.movedUris.isEmpty()) {
                withContext(Dispatchers.Main) { finalizeCopy() }
                return@launch
            }
            moveTargets = chosen.filter { it.uri in result.movedUris.toSet() }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val pending = try {
                    MediaStore.createDeleteRequest(context.contentResolver, result.movedUris)
                } catch (_: Exception) { null }
                if (pending != null) {
                    withContext(Dispatchers.Main) {
                        deleteLauncher.launch(
                            IntentSenderRequest.Builder(pending.intentSender).build()
                        )
                    }
                    return@launch
                }
            }
            result.movedUris.forEach { uri ->
                try { context.contentResolver.delete(uri, null, null) } catch (_: Exception) {}
            }
            withContext(Dispatchers.Main) {
                DeleteRecords.addMovedBatch(
                    context,
                    moveTargets.map {
                        DeleteRecord(it.displayName, it.size, it.uri.toString(),
                            System.currentTimeMillis(), true, "相册分类/$cat")
                    }
                )
                val ids = moveTargets.map { it.id }.toSet()
                allImages.removeAll { it.id in ids }
                selected.clear()
                busy = false
                Toast.makeText(context, "已分类移动 ${result.success} 张", Toast.LENGTH_SHORT).show()
                message = "已移动 ${result.success} 张到「相册分类/$cat」"
                moveTargets = emptyList()
            }
        }
    }

    val requestWrite = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) runClassify()
        else message = "Android 9 及以下需要存储写入权限才能保存到系统相册"
    }

    fun requestClassify() {
        if (saveMode == 1 && Build.VERSION.SDK_INT <= Build.VERSION_CODES.P &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE)
            != PackageManager.PERMISSION_GRANTED
        ) {
            requestWrite.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else {
            runClassify()
        }
    }

    /** 底部「删除」按钮：勾选图片移入 App 回收站，可恢复。 */
    fun runDeleteSelected() {
        val targets = snapshot.filter { it.id in selected }
        val count = targets.size
        val ids = targets.map { it.id }.toSet()
        if (count == 0 || busy) return
        confirmDelete = false
        allImages.removeAll { it.id in ids }
        selected.clear()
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
                    val excluded = withContext(Dispatchers.IO) { RecycleBin.allUriStrings(context) }
                    val loaded = withContext(Dispatchers.IO) {
                        ImageRepository.loadImages(context).filterNot { it.uri.toString() in excluded }
                    }
                    allImages.clear()
                    allImages.addAll(loaded)
                }
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(if (selected.isEmpty()) "相册分类" else "已选 ${selected.size} 张")
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    if (selected.isNotEmpty()) {
                        TextButton(onClick = {
                            categoryInput = ""
                            categoryDialog = true
                        }) { Text("改类别") }
                    }
                }
            )
        },
        bottomBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                if (message.isNotBlank()) {
                    Text(
                        message,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = targetCategory,
                        onValueChange = { targetCategory = it },
                        label = { Text("保存到类别") },
                        placeholder = { Text("未分类") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        onClick = { saveMode = 0; confirm = true },
                        enabled = selected.isNotEmpty() && !busy,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                    ) { Text("复制") }
                    OutlinedButton(
                        onClick = { saveMode = 1; confirm = true },
                        enabled = selected.isNotEmpty() && !busy,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                    ) { Text("移动") }
                    OutlinedButton(
                        onClick = { confirmDelete = true },
                        enabled = selected.isNotEmpty() && !busy,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                    ) { Text("删除") }
                }
                Text(
                    "已选 ${selected.size} 张 · 落点 Pictures/相册分类/${targetCategory.ifBlank { "未分类" }}；移动会弹系统确认删除原图",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            val tabs = listOf("按相册", "类别建议", "卡证票据", "出行片段", "自定义相册")
            // 固定显示 3 个标签；选到第 4/5 个时占第 3 个槽位，右侧三角形「后面还有」展开全部
            val visibleIndices = listOf(0, 1, if (view >= 2) view else 2)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                visibleIndices.forEach { i ->
                    FilterChip(
                        selected = view == i,
                        onClick = { view = i },
                        label = { Text(tabs[i], maxLines = 1) }
                    )
                }
                Box {
                    IconButton(
                        onClick = { moreExpanded = true },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(Icons.Filled.ArrowDropDown, contentDescription = "后面还有")
                    }
                    DropdownMenu(
                        expanded = moreExpanded,
                        onDismissRequest = { moreExpanded = false }
                    ) {
                        Text(
                            "后面还有",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                        tabs.forEachIndexed { i, label ->
                            DropdownMenuItem(
                                text = { Text(label) },
                                leadingIcon = {
                                    if (view == i) {
                                        Icon(
                                            Icons.Filled.Check,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                },
                                onClick = {
                                    view = i
                                    moreExpanded = false
                                }
                            )
                        }
                    }
                }
            }
            Text(
                when (view) {
                    0 -> "沿用手机系统相册目录分组；每张显示分类依据，勾选后归档"
                    1 -> "仅对证照/票据/截图/工作文件给出建议，信号不足归未分类"
                    2 -> "集中复核证照与票据，适合单独备份或归类"
                    3 -> "连续日期内同相册图片自动成组，可整组命名；点「AI 美学评分」在照片旁标小分数"
                    else -> "自建相册保存在 Pictures/相册分类/；可新建相册、设为归档目标，勾选后复制或移动进去"
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
            )
            if (view == 4) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { albumInput = ""; albumDialog = true },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                    ) { Text("＋ 新建相册") }
                    Text(
                        "共 ${customAlbums.size} 个自建相册 · 点卡片「设为目标」后勾选归档",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
            if (view == 3) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedButton(
                        onClick = ::runAestheticScoring,
                        enabled = !aestheticRunning,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Icon(
                            Icons.Filled.AutoAwesome,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.size(4.dp))
                        Text(if (aestheticRunning) "评分中…" else "AI 美学评分")
                    }
                    Spacer(Modifier.size(8.dp))
                    Text(
                        when {
                            aestheticError.isNotBlank() -> "评分不可用：$aestheticError"
                            aestheticRunning && aestheticProgress.second > 0 ->
                                "离线分析中 ${aestheticProgress.first}/${aestheticProgress.second}"
                            aestheticScores.isNotEmpty() -> "照片旁显示 1–10 分，仅供旅行筛选参考"
                            else -> "点按钮离线评分，仅在照片旁标注小分数"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                }
                if (aestheticRunning && aestheticProgress.second > 0) {
                    LinearProgressIndicator(
                        progress = { aestheticProgress.first.toFloat() / aestheticProgress.second },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
            if (view == 3 && truncated > 0) {
                Text(
                    "共 ${truncated + 300} 个出行片段，仅显示最大的 300 个（按大小排序）",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                )
            }
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(
                    start = 12.dp, end = 12.dp, top = 6.dp, bottom = 16.dp
                )
            ) {
                // 不传 key（用 index）：防止潜在 key 重复导致 LazyColumn 崩溃
                items(groups) { group ->
                    ClassGroupCard(
                        group = group,
                        classifications = classifications,
                        aestheticScores = aestheticScores,
                        selectedIds = selected.toSet(),
                        expanded = group.key in expandedKeys,
                        limit = shownLimits[group.key] ?: 60,
                        canRename = view == 3,
                        onSetTarget = if (view == 4) ({ targetCategory = group.title }) else null,
                        onToggleExpand = {
                            expandedKeys = if (group.key in expandedKeys) expandedKeys - group.key
                            else expandedKeys + group.key
                        },
                        onSelectGroup = {
                            val ids = group.items.map { it.id }
                            val allChosen = ids.all { it in selected }
                            if (allChosen) selected.removeAll(ids.toSet())
                            else ids.forEach { if (it !in selected) selected.add(it) }
                        },
                        onSelectOne = { id ->
                            if (id in selected) selected.remove(id) else selected.add(id)
                        },
                        onShowMore = {
                            shownLimits = shownLimits + (group.key to (shownLimits[group.key] ?: 60) + 60)
                        },
                        onRename = {
                            renameGroup = group
                            renameInput = segNames[group.key] ?: ""
                        },
                        onView = { idx ->
                            viewer = group.items.take(shownLimits[group.key] ?: 60) to idx
                        }
                    )
                }
                if (groups.isEmpty()) {
                    item {
                        Text(
                            if (allImages.isEmpty()) "正在读取相册图片…" else "当前视图暂无图片",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 32.dp)
                        )
                    }
                }
            }
        }
    }

    viewer?.let { (list, idx) ->
        ImageViewerDialog(images = list, startIndex = idx, onDismiss = { viewer = null })
    }

    if (categoryDialog) {
        AlertDialog(
            onDismissRequest = { categoryDialog = false },
            title = { Text("把选中的图片改为类别") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = categoryInput,
                        onValueChange = { categoryInput = it },
                        label = { Text("新类别名（留空按建议）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        (ClassifyEngine.CATEGORIES + listOf("旅游", "家庭生活照")).forEach { c ->
                            FilterChip(
                                selected = categoryInput == c,
                                onClick = { categoryInput = c },
                                label = { Text(c) }
                            )
                        }
                    }
                    Text(
                        "改类别只影响分类视图与依据；落盘目录由底部「保存到类别」决定。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val cat = categoryInput.trim()
                    if (cat.isNotEmpty()) {
                        overrides = overrides + selected.map { it to cat }
                        selected.clear()
                    }
                    categoryDialog = false
                }) { Text("确定") }
            },
            dismissButton = {
                TextButton(onClick = { categoryDialog = false }) { Text("取消") }
            }
        )
    }

    renameGroup?.let { group ->
        AlertDialog(
            onDismissRequest = { renameGroup = null },
            title = { Text("命名这个出行片段") },
            text = {
                OutlinedTextField(
                    value = renameInput,
                    onValueChange = { renameInput = it },
                    label = { Text("片段名称（留空恢复默认）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    ClassifyEngine.saveSegmentName(context, group.key, renameInput)
                    segNames = ClassifyEngine.loadSegmentNames(context)
                    renameGroup = null
                }) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { renameGroup = null }) { Text("取消") }
            }
        )
    }

    if (albumDialog) {
        AlertDialog(
            onDismissRequest = { albumDialog = false },
            title = { Text("新建自定义相册") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = albumInput,
                        onValueChange = { albumInput = it },
                        label = { Text("相册名称") },
                        placeholder = { Text("如：旅游、宝宝、证件") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(
                        "新建后会自动设为底部归档目标；复制/移动的图片会存到 Pictures/相册分类/<相册名>",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val safe = CustomAlbums.sanitize(albumInput)
                    if (safe.isNotEmpty()) {
                        customAlbums = CustomAlbums.add(context, safe)
                        targetCategory = safe
                        message = "已新建相册「$safe」，勾选图片后点复制或移动即可归档"
                    }
                    albumDialog = false
                }) { Text("创建") }
            },
            dismissButton = {
                TextButton(onClick = { albumDialog = false }) { Text("取消") }
            }
        )
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("移入回收站") },
            text = { Text("将选中的 ${selected.size} 张图片移入 App 回收站？之后可在回收站恢复。") },
            confirmButton = {
                TextButton(onClick = { runDeleteSelected() }) { Text("删除") }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text("取消") }
            }
        )
    }

    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("确认分类整理") },
            text = {
                Text(
                    "将 ${selected.size} 张图片${if (saveMode == 0) "复制" else "移动"}到" +
                        " Pictures/相册分类/${targetCategory.ifBlank { "未分类" }}？\n\n" +
                        (if (saveMode == 1) "复制成功后会弹系统确认框，确认后原图从相册移除并记入删除记录。" else "原图保留在相册。")
                )
            },
            confirmButton = {
                TextButton(onClick = { requestClassify() }) { Text("开始") }
            },
            dismissButton = {
                TextButton(onClick = { confirm = false }) { Text("取消") }
            }
        )
    }
}

@Composable
private fun ClassGroupCard(
    group: ClassGroup,
    classifications: Map<Long, Classification>,
    aestheticScores: Map<Long, Float>,
    selectedIds: Set<Long>,
    expanded: Boolean,
    limit: Int,
    canRename: Boolean,
    onSetTarget: (() -> Unit)? = null,
    onToggleExpand: () -> Unit,
    onSelectGroup: () -> Unit,
    onSelectOne: (Long) -> Unit,
    onShowMore: () -> Unit,
    onRename: () -> Unit,
    onView: (Int) -> Unit
) {
    val visible = group.items.take(limit)
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (group.items.isNotEmpty()) {
                    Image(
                        painter = rememberAsyncImagePainter(group.items.first().uri),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                    )
                    Spacer(Modifier.size(10.dp))
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(group.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        group.subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (canRename) {
                    IconButton(onClick = onRename, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Filled.Edit, contentDescription = "命名片段", modifier = Modifier.size(18.dp))
                    }
                }
                if (onSetTarget != null) {
                    TextButton(onClick = onSetTarget) { Text("设为目标") }
                }
                TextButton(onClick = onSelectGroup) { Text("全选本组") }
                TextButton(onClick = onToggleExpand) {
                    Text(if (expanded) "收起" else "展开")
                }
            }
            if (expanded) {
                Spacer(Modifier.height(8.dp))
                visible.chunked(3).forEach { row ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        row.forEach { item ->
                            val idx = visible.indexOf(item)
                            Box(modifier = Modifier.weight(1f)) {
                                ClassifyThumb(
                                    item = item,
                                    reason = classifications[item.id]?.reason.orEmpty(),
                                    aestheticScore = aestheticScores[item.id],
                                    checked = item.id in selectedIds,
                                    onToggle = { onSelectOne(item.id) },
                                    onView = { onView(idx) }
                                )
                            }
                        }
                        repeat(3 - row.size) {
                            Spacer(Modifier.weight(1f))
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                }
                if (group.items.size > visible.size) {
                    TextButton(onClick = onShowMore) {
                        Text("显示更多（还有 ${group.items.size - visible.size} 张）")
                    }
                }
            }
        }
    }
}

@Composable
private fun ClassifyThumb(
    item: ImageItem,
    reason: String,
    aestheticScore: Float?,
    checked: Boolean,
    onToggle: () -> Unit,
    onView: () -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .clickable(onClick = onToggle)
        ) {
            Image(
                painter = rememberAsyncImagePainter(item.uri),
                contentDescription = item.displayName,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
            if (checked) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(4.dp)
                        .size(20.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Filled.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(13.dp))
                }
            }
            if (aestheticScore != null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(4.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(Color(0x99000000))
                        .padding(horizontal = 5.dp, vertical = 2.dp)
                ) {
                    Text(
                        AestheticEngine.displayScore(aestheticScore),
                        color = Color.White,
                        style = MaterialTheme.typography.labelSmall
                    )
                }
            }
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(4.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(Color(0x99000000))
                    .clickable(onClick = onView)
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            ) {
                Text("看", color = Color.White, style = MaterialTheme.typography.labelSmall)
            }
        }
        Text(
            reason,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 2.dp)
        )
    }
}
