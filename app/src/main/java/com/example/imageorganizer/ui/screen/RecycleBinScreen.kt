package com.example.imageorganizer.ui.screen

import android.app.Activity
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.imageorganizer.data.RecycleBin
import com.example.imageorganizer.data.RecycledItem

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecycleBinScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var items by remember { mutableStateOf(RecycleBin.all(context)) }
    var confirmClear by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<List<RecycledItem>>(emptyList()) }

    val deleteLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && pendingDelete.isNotEmpty()) {
            val count = pendingDelete.size
            RecycleBin.removeRecords(context, pendingDelete)
            items = RecycleBin.all(context)
            Toast.makeText(context, "已永久删除 $count 张", Toast.LENGTH_SHORT).show()
        }
        pendingDelete = emptyList()
    }

    fun requestDelete(targets: List<RecycledItem>) {
        if (targets.isEmpty()) return
        pendingDelete = targets
        val intent = RecycleBin.createDeleteRequest(context, targets)
        if (intent == null) {
            // 旧版已直接删除，直接移除记录
            val count = targets.size
            RecycleBin.removeRecords(context, targets)
            items = RecycleBin.all(context)
            pendingDelete = emptyList()
            Toast.makeText(context, "已永久删除 $count 张", Toast.LENGTH_SHORT).show()
        } else {
            deleteLauncher.launch(IntentSenderRequest.Builder(intent.intentSender).build())
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("回收站") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    if (items.isNotEmpty()) {
                        TextButton(onClick = { confirmClear = true }) { Text("清空") }
                    }
                }
            )
        }
    ) { padding ->
        if (items.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentAlignment = Alignment.Center
            ) {
                Text("回收站是空的")
            }
            return@Scaffold
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            items(items, key = { it.uriString }) { item: RecycledItem ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = item.displayName,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${item.dimensions} · ${item.size / 1024} KB",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        TextButton(onClick = {
                            if (RecycleBin.restore(context, item)) {
                                items = RecycleBin.all(context)
                                Toast.makeText(context, "已恢复到相册", Toast.LENGTH_SHORT).show()
                            } else {
                                Toast.makeText(context, "恢复失败", Toast.LENGTH_SHORT).show()
                            }
                        }) { Text("恢复") }
                        TextButton(onClick = { requestDelete(listOf(item)) }) { Text("彻底删除") }
                    }
                }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("清空回收站") },
            text = { Text("将永久删除 ${items.size} 张备份图片，无法恢复。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    requestDelete(items)
                }) { Text("清空") }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text("取消") }
            }
        )
    }
}
