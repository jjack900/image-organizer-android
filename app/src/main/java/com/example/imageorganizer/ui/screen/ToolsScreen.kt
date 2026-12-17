package com.example.imageorganizer.ui.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ToolsScreen(
    onOpenRecycleBin: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenOcr: () -> Unit,
    onOpenExtract: () -> Unit,
    onOpenRecords: () -> Unit
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("工具") },
                actions = {
                    IconButton(onClick = onOpenRecycleBin) {
                        Icon(Icons.Filled.DeleteSweep, contentDescription = "回收站")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            FeatureCard("识别图中文字", "本地离线 OCR，中英文，可复制 / 保存 TXT", onOpenOcr)
            FeatureCard("文档提取图片", "docx / xlsx / pptx 内嵌原图，pdf 逐页转图", onOpenExtract)
            FeatureCard("删除与提取记录", "删除记录、提取记录", onOpenRecords)
            FeatureCard("设置", "版本信息与检查更新", onOpenSettings)
        }
    }
}
