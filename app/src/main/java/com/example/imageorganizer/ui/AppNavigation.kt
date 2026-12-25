package com.example.imageorganizer.ui

import android.Manifest
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Compare
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.imageorganizer.data.UpdateChecker
import com.example.imageorganizer.data.UpdateChecker.UpdateInfo
import com.example.imageorganizer.ui.screen.ClassifyScreen
import com.example.imageorganizer.ui.screen.CompareScreen
import com.example.imageorganizer.ui.screen.DateArchiveScreen
import com.example.imageorganizer.ui.screen.DeleteRecordsScreen
import com.example.imageorganizer.ui.screen.ExtractRecordsScreen
import com.example.imageorganizer.ui.screen.ExtractScreen
import com.example.imageorganizer.ui.screen.ImageDetailScreen
import com.example.imageorganizer.ui.screen.ImagesScreen
import com.example.imageorganizer.ui.screen.OcrScreen
import com.example.imageorganizer.ui.screen.OrganizeScreen
import com.example.imageorganizer.ui.screen.OrganizeSelectedScreen
import com.example.imageorganizer.ui.screen.RecycleBinScreen
import com.example.imageorganizer.ui.screen.RecordsScreen
import com.example.imageorganizer.ui.screen.SettingsScreen
import com.example.imageorganizer.ui.screen.ToolsScreen

private data class NavItem(
    val route: String,
    val label: String,
    val icon: ImageVector
)

private val navItems = listOf(
    NavItem("images", "图片", Icons.Filled.PhotoLibrary),
    NavItem("compare", "对比", Icons.Filled.Compare),
    NavItem("organize", "整理", Icons.Filled.Folder),
    NavItem("tools", "工具", Icons.Filled.Build)
)

@Composable
fun AppNavigation() {
    val navController: NavHostController = rememberNavController()
    val currentRoute = navController.currentBackStackEntryAsState().value?.destination?.route
    val context = LocalContext.current
    var updateInfo by remember { mutableStateOf<UpdateInfo?>(null) }
    val requestNotifications = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    LaunchedEffect(Unit) {
        updateInfo = UpdateChecker.check(context)
    }

    Scaffold(
        bottomBar = {
            if (currentRoute != "detail/{uri}" && currentRoute != "recyclebin" &&
                currentRoute != "ocr" && currentRoute != "extract" && currentRoute != "settings" &&
                currentRoute != "deleterecords" && currentRoute != "extractrecords" &&
                currentRoute != "organize_selected" && currentRoute != "organize_date" &&
                currentRoute != "classify") {
                // 胶囊式悬浮底栏（Material 3 × Ardot Mobile System）
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 21.dp, end = 21.dp, top = 12.dp, bottom = 21.dp)
                        .height(62.dp)
                        .clip(RoundedCornerShape(36.dp))
                        .background(MaterialTheme.colorScheme.surface)
                        .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(36.dp))
                ) {
                    Row(
                        modifier = Modifier.fillMaxSize().padding(4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        navItems.forEach { item ->
                            val selected = currentRoute == item.route
                            val tint = if (selected) Color.White else MaterialTheme.colorScheme.onSurfaceVariant
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                                    .clip(RoundedCornerShape(26.dp))
                                    .background(
                                        if (selected) MaterialTheme.colorScheme.primary else Color.Transparent
                                    )
                                    .clickable {
                                        navController.navigate(item.route) {
                                            popUpTo("images") { inclusive = false }
                                            launchSingleTop = true
                                        }
                                    },
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center
                            ) {
                                Icon(
                                    item.icon,
                                    contentDescription = item.label,
                                    modifier = Modifier.size(18.dp),
                                    tint = tint
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    item.label,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = tint
                                )
                            }
                        }
                    }
                }
            }
        }
    ) { padding ->
        NavHost(
            navController = navController,
            startDestination = "images",
            modifier = Modifier.padding(padding)
        ) {
            composable("images") {
                ImagesScreen(
                    onImageClick = { item ->
                        navController.navigate("detail/${Uri.encode(item.uri.toString())}")
                    },
                    onOpenRecycleBin = { navController.navigate("recyclebin") }
                )
            }
            composable("detail/{uri}") { entry ->
                val encoded = entry.arguments?.getString("uri").orEmpty()
                val uri = Uri.parse(Uri.decode(encoded))
                ImageDetailScreen(uri = uri, onBack = { navController.popBackStack() })
            }
            composable("compare") {
                CompareScreen(onOpenRecycleBin = { navController.navigate("recyclebin") })
            }
            composable("organize") {
                OrganizeScreen(
                    onOpenRecycleBin = { navController.navigate("recyclebin") },
                    onOpenDateArchive = { navController.navigate("organize_date") },
                    onOpenSelected = { navController.navigate("organize_selected") },
                    onOpenClassify = { navController.navigate("classify") }
                )
            }
            composable("organize_date") {
                DateArchiveScreen(onBack = { navController.popBackStack() })
            }
            composable("organize_selected") {
                OrganizeSelectedScreen(onBack = { navController.popBackStack() })
            }
            composable("classify") {
                ClassifyScreen(onBack = { navController.popBackStack() })
            }
            composable("tools") {
                ToolsScreen(
                    onOpenRecycleBin = { navController.navigate("recyclebin") },
                    onOpenSettings = { navController.navigate("settings") },
                    onOpenOcr = { navController.navigate("ocr") },
                    onOpenExtract = { navController.navigate("extract") },
                    onOpenRecords = { navController.navigate("records") }
                )
            }
            composable("ocr") {
                OcrScreen(onBack = { navController.popBackStack() })
            }
            composable("extract") {
                ExtractScreen(onBack = { navController.popBackStack() })
            }
            composable("recyclebin") {
                RecycleBinScreen(onBack = { navController.popBackStack() })
            }
            composable("records") {
                RecordsScreen(
                    onBack = { navController.popBackStack() },
                    onOpenDeleteRecords = { navController.navigate("deleterecords") },
                    onOpenExtractRecords = { navController.navigate("extractrecords") }
                )
            }
            composable("deleterecords") {
                DeleteRecordsScreen(onBack = { navController.popBackStack() })
            }
            composable("extractrecords") {
                ExtractRecordsScreen(onBack = { navController.popBackStack() })
            }
            composable("settings") {
                SettingsScreen(onBack = { navController.popBackStack() })
            }
        }
    }

    val pending = updateInfo
    if (pending != null) {
        AlertDialog(
            onDismissRequest = { updateInfo = null },
            title = { Text("发现新版本") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("v${pending.versionCode} 已发布，是否下载安装？")
                    TextButton(onClick = {
                        UpdateChecker.openReleasePage(context)
                        updateInfo = null
                    }) { Text("浏览器下载") }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        requestNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                    UpdateChecker.downloadAndInstall(context, pending.downloadUrl)
                    updateInfo = null
                }) { Text("立即更新") }
            },
            dismissButton = {
                TextButton(onClick = { updateInfo = null }) { Text("稍后") }
            }
        )
    }
}
