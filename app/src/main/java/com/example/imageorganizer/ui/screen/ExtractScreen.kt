package com.example.imageorganizer.ui.screen

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.imageorganizer.data.DocumentExtractor
import com.example.imageorganizer.data.ExtractRecord
import com.example.imageorganizer.data.ExtractRecords
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExtractScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { context.getSharedPreferences("extract_settings", Context.MODE_PRIVATE) }

    fun displayName(uri: Uri): String {
        val cursor = context.contentResolver.query(uri, null, null, null, null)
        return cursor?.use {
            val idx = it.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && it.moveToFirst()) it.getString(idx) else "文档"
        } ?: "文档"
    }

    var targetTree by remember {
        mutableStateOf(prefs.getString("target_tree", null)?.let { Uri.parse(it) })
    }
    var docUri by remember { mutableStateOf<Uri?>(null) }
    var docName by remember { mutableStateOf("") }
    var extracting by remember { mutableStateOf(false) }
    var lastResult by remember { mutableStateOf("") }
    var records by remember { mutableStateOf(ExtractRecords.all(context)) }

    val pickDir = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            } catch (_: Exception) { }
            targetTree = uri
            prefs.edit().putString("target_tree", uri.toString()).apply()
        }
    }

    val pickDoc = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            val name = displayName(uri)
            if (DocumentExtractor.isSupported(name)) {
                docUri = uri
                docName = name
                lastResult = ""
            } else {
                Toast.makeText(context, "仅支持 docx / xlsx / pptx / pdf", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun runExtract() {
        val uri = docUri ?: return
        val tree = targetTree ?: return
        if (extracting) return
        extracting = true
        lastResult = "正在提取…"
        scope.launch {
            val outcome = withContext(Dispatchers.IO) {
                DocumentExtractor.extract(context, uri, docName, tree)
            }
            if (outcome.error == null && outcome.images.isNotEmpty()) {
                ExtractRecords.add(
                    context,
                    ExtractRecord(docName, outcome.images.size, outcome.folderName, System.currentTimeMillis())
                )
                records = ExtractRecords.all(context)
            }
            extracting = false
            lastResult = if (outcome.error != null) {
                "提取失败：${outcome.error}"
            } else {
                "已提取 ${outcome.images.size} 张图片到\n${outcome.folderName}"
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("文档提取图片") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = "返回")
                    }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Text("从 docx / xlsx / pptx 提取内嵌原图；pdf 逐页转成图片。图片保存到你选定的文件夹。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            item {
                OutlinedButton(onClick = { pickDir.launch(null) }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (targetTree == null) "1. 选择保存位置" else "1. 保存位置：已设置（点击更换）")
                }
            }

            item {
                OutlinedButton(onClick = { pickDoc.launch("*/*") }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (docName.isBlank()) "2. 选择文档" else "2. 文档：$docName")
                }
            }

            item {
                Button(
                    onClick = { runExtract() },
                    enabled = docUri != null && targetTree != null && !extracting,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (extracting) "提取中…" else "开始提取")
                }
            }

            if (extracting) {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        CircularProgressIndicator(modifier = Modifier.padding(4.dp))
                        Text("正在提取，文档较大时请稍候…")
                    }
                }
            }

            if (lastResult.isNotBlank()) {
                item { Text(lastResult, style = MaterialTheme.typography.bodyMedium) }
            }

            item { Text("提取记录", style = MaterialTheme.typography.titleMedium) }

            if (records.isEmpty()) {
                item { Text("暂无记录", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant) }
            } else {
                items(records) { r ->
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text(r.documentName, style = MaterialTheme.typography.bodyLarge)
                            Text("${r.imageCount} 张 · ${r.folderName}", style = MaterialTheme.typography.bodySmall)
                            Text(
                                java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault())
                                    .format(java.util.Date(r.time)),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}
