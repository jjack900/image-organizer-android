package com.example.imageorganizer.ui.screen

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
import android.widget.Toast

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CompareScreen() {
    val context = LocalContext.current
    val coming: () -> Unit = {
        Toast.makeText(context, "第二阶段接入分组对比与删除", Toast.LENGTH_SHORT).show()
    }

    Scaffold(topBar = { TopAppBar(title = { Text("对比") }) }) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).padding(16.dp),
            verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp)
        ) {
            FeatureCard("同大小文件", "按文件大小分组，勾选后对比删除", coming)
            FeatureCard("相似图片", "pHash 相似度 ≥90%，逐张预览确认", coming)
            FeatureCard("App 内回收站", "删除可恢复，写入删除记录", coming)
        }
    }
}
