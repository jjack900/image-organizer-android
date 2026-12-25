package com.example.imageorganizer.ui.screen

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import coil.compose.rememberAsyncImagePainter
import com.example.imageorganizer.data.OcrEngine
import com.example.imageorganizer.data.OcrTextCache
import com.example.imageorganizer.model.ImageItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OcrScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var imageUri by remember { mutableStateOf<Uri?>(null) }
    // 用显式 state 引用：ActivityResult 保存回调可能捕获旧 lambda，读 .value 保证拿到编辑后的最新文字
    val resultTextState = remember { mutableStateOf("") }
    var resultText by resultTextState
    var recognizing by remember { mutableStateOf(false) }
    var saveDialog by remember { mutableStateOf(false) }
    var showViewer by remember { mutableStateOf(false) }

    val pickImage = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri -> if (uri != null) imageUri = uri }

    val saveLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain")
    ) { uri ->
        if (uri != null) {
            scope.launch(Dispatchers.IO) {
                try {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(resultTextState.value.toByteArray(Charsets.UTF_8))
                    }
                    withContext(Dispatchers.Main) {
                        Toast.makeText(context, "已保存 TXT", Toast.LENGTH_SHORT).show()
                    }
                } catch (e: Exception) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(context, "保存失败：${e.message}", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    fun runOcr() {
        val uri = imageUri ?: return
        if (recognizing) return
        recognizing = true
        resultText = ""
        scope.launch {
            val res = withContext(Dispatchers.IO) { OcrEngine.recognize(context, uri) }
            val ocrText = res.getOrNull()
            if (!ocrText.isNullOrBlank()) {
                withContext(Dispatchers.IO) {
                    val id = try {
                        context.contentResolver.query(
                            uri, arrayOf(android.provider.MediaStore.Images.Media._ID),
                            null, null, null
                        )?.use { c -> if (c.moveToFirst()) c.getLong(0) else -1L } ?: -1L
                    } catch (_: Exception) { -1L }
                    if (id > 0) OcrTextCache.put(context, id, ocrText)
                }
            }
            recognizing = false
            resultText = ocrText?.ifBlank { "未识别到文字" }
                ?: "识别失败：${res.exceptionOrNull()?.message ?: "未知错误"}"
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("识别图中文字") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    if (resultText.isNotBlank()) {
                        IconButton(onClick = {
                            val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cb.setPrimaryClip(ClipData.newPlainText("OCR", resultText))
                            Toast.makeText(context, "已复制", Toast.LENGTH_SHORT).show()
                        }) {
                            Icon(Icons.Filled.ContentCopy, contentDescription = "复制")
                        }
                        IconButton(onClick = { saveDialog = true }) {
                            Icon(Icons.Filled.Save, contentDescription = "保存 TXT")
                        }
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("本地离线识别，中英文均可；图片不会上传", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)

            OutlinedButton(onClick = { pickImage.launch("image/*") }, modifier = Modifier.fillMaxWidth()) {
                Text("选择图片")
            }

            imageUri?.let { uri ->
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 280.dp)
                        .clickable { showViewer = true },
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        painter = rememberAsyncImagePainter(uri),
                        contentDescription = "待识别图片（点击放大）",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                Text(
                    "点击图片可全屏放大，双指缩放核对文字",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Button(onClick = { runOcr() }, enabled = !recognizing, modifier = Modifier.fillMaxWidth()) {
                    Text(if (recognizing) "识别中…" else "开始识别")
                }
            }

            if (recognizing) {
                Row(verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    CircularProgressIndicator(modifier = Modifier.padding(4.dp))
                    Text("正在识别…", style = MaterialTheme.typography.bodyMedium)
                }
            }

            if (resultText.isNotBlank()) {
                Text("识别结果（可直接修改）", style = MaterialTheme.typography.titleMedium)
                OutlinedTextField(
                    value = resultText,
                    onValueChange = { resultText = it },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 8,
                    label = { Text("识别文字") },
                    supportingText = {
                        Text("可直接编辑校正；复制/保存会使用修改后的文字 · ${resultText.length} 字")
                    }
                )
            }
        }
    }

    // 全屏放大查看：双击放大、双指缩放、拖动平移（复用图片页的 ImageViewerDialog）
    if (showViewer) {
        imageUri?.let { uri ->
            ImageViewerDialog(
                images = listOf(
                    ImageItem(
                        id = 0L,
                        uri = uri,
                        displayName = "待识别图片",
                        size = 0L,
                        width = 0,
                        height = 0,
                        dateAdded = 0L,
                        bucket = ""
                    )
                ),
                startIndex = 0,
                onDismiss = { showViewer = false }
            )
        }
    }

    if (saveDialog) {
        AlertDialog(
            onDismissRequest = { saveDialog = false },
            title = { Text("保存为 TXT") },
            text = { Text("选择保存位置，文件名可自定义；内容为你修改后的文字") },
            confirmButton = {
                TextButton(onClick = {
                    saveDialog = false
                    saveLauncher.launch("ocr_${System.currentTimeMillis()}.txt")
                }) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { saveDialog = false }) { Text("取消") }
            }
        )
    }
}
