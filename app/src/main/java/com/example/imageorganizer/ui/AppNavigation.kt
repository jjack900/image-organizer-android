package com.example.imageorganizer.ui

import android.net.Uri
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Compare
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.imageorganizer.ui.screen.CompareScreen
import com.example.imageorganizer.ui.screen.ImageDetailScreen
import com.example.imageorganizer.ui.screen.ImagesScreen
import com.example.imageorganizer.ui.screen.OrganizeScreen
import com.example.imageorganizer.ui.screen.RecycleBinScreen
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

    Scaffold(
        bottomBar = {
            if (currentRoute != "detail/{uri}" && currentRoute != "recyclebin") {
                NavigationBar {
                    navItems.forEach { item ->
                        NavigationBarItem(
                            selected = currentRoute == item.route,
                            onClick = {
                                navController.navigate(item.route) {
                                    popUpTo("images") { inclusive = false }
                                    launchSingleTop = true
                                }
                            },
                            icon = { Icon(item.icon, contentDescription = item.label) },
                            label = { Text(item.label) }
                        )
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
            composable("compare") { CompareScreen() }
            composable("organize") { OrganizeScreen() }
            composable("tools") {
                ToolsScreen(onOpenRecycleBin = { navController.navigate("recyclebin") })
            }
            composable("recyclebin") {
                RecycleBinScreen(onBack = { navController.popBackStack() })
            }
        }
    }
}
