package com.example.imageorganizer.ui.screen

import android.widget.Toast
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OrganizeScreen(
    onOpenRecycleBin: () -> Unit,
    onOpenDateArchive: () -> Unit,
    onOpenSelected: () -> Unit,
    onOpenClassify: () -> Unit
) {
    val context = LocalContext.current
    val coming: () -> Unit = {
        Toast.makeText(context, "第三阶段接入整理功能", Toast.LENGTH_SHORT).show()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("整理") },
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
            FeatureCard("按日期归档", "按年份/月份归档到目标文件夹", onOpenDateArchive)
            FeatureCard("按勾选整理", "可筛选起止日期，勾选图片复制或移动", onOpenSelected)
            FeatureCard("相册分类", "按系统相册分组 + 分类依据 + 卡证票据筛选", onOpenClassify)
        }
    }
}
