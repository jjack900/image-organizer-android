package com.example.imageorganizer.ui.screen

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ToolsScreen(onOpenRecycleBin: () -> Unit, onOpenSettings: () -> Unit) {
    val context = LocalContext.current
    val coming: () -> Unit = {
        Toast.makeText(context, "第三阶段接入工具功能", Toast.LENGTH_SHORT).show()
    }

    Scaffold(topBar = { TopAppBar(title = { Text("工具") }) }) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            FeatureCard("识别图中文字", "本地离线 OCR，中英文，可复制/保存 TXT", coming)
            FeatureCard("文档提取图片", "docx / xlsx / pptx / pdf 提取内嵌图片", coming)
            FeatureCard("删除与提取记录", "查看回收站、删除记录、提取记录", onOpenRecycleBin)
            FeatureCard("设置", "版本信息与检查更新", onOpenSettings)
        }
    }
}
