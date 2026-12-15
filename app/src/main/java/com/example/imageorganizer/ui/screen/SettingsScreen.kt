package com.example.imageorganizer.ui.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.imageorganizer.data.UpdateChecker
import com.example.imageorganizer.data.UpdateChecker.UpdateInfo
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf<UpdateInfo?>(null) }
    var message by remember { mutableStateOf("") }

    fun checkUpdate(manual: Boolean) {
        if (checking) return
        checking = true
        message = "正在检查更新…"
        scope.launch {
            val result = UpdateChecker.check(context)
            checking = false
            if (result != null) {
                info = result
                message = "发现新版本 v${result.versionCode}"
            } else {
                info = null
                message = if (manual) "已是最新版本" else ""
            }
        }
    }

    LaunchedEffect(Unit) { checkUpdate(manual = false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("设置") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = "返回")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "当前版本：${UpdateChecker.currentVersionName(context)}（${UpdateChecker.currentVersionCode(context)}）",
                style = MaterialTheme.typography.bodyLarge
            )
            if (message.isNotBlank()) {
                Text(text = message, style = MaterialTheme.typography.bodyMedium)
            }
            Button(
                onClick = { checkUpdate(manual = true) },
                enabled = !checking
            ) {
                Text(if (checking) "检查中…" else "检查更新")
            }

            val update = info
            if (update != null) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text("新版本 v${update.versionCode}", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = update.notes.take(300).ifBlank { "暂无更新说明" },
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(top = 8.dp)
                        )
                        Button(
                            onClick = { UpdateChecker.downloadAndInstall(context, update.downloadUrl) },
                            modifier = Modifier.padding(top = 12.dp)
                        ) {
                            Text("下载并安装")
                        }
                        androidx.compose.material3.TextButton(
                            onClick = { UpdateChecker.openReleasePage(context) },
                            modifier = Modifier.padding(top = 4.dp)
                        ) {
                            Text("浏览器下载")
                        }
                    }
                }
            }
        }
    }
}
