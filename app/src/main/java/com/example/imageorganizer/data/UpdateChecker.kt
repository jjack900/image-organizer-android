package com.example.imageorganizer.data

import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.Environment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * 从 GitHub Releases 检查更新并下载安装。
 * 版本号与 CI 的 github.run_number 对齐：Release tag 为 vN，versionCode 为 N。
 */
object UpdateChecker {
    private const val LATEST_RELEASE_API =
        "https://api.github.com/repos/jjack900/image-organizer-android/releases/latest"

    data class UpdateInfo(
        val versionCode: Int,
        val versionName: String,
        val downloadUrl: String,
        val notes: String
    )

    suspend fun check(context: Context): UpdateInfo? = withContext(Dispatchers.IO) {
        try {
            val connection = URL(LATEST_RELEASE_API).openConnection() as HttpURLConnection
            connection.requestMethod = "GET"
            connection.connectTimeout = 10000
            connection.readTimeout = 10000
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            connection.setRequestProperty("User-Agent", "image-organizer-android")
            try {
                if (connection.responseCode != HttpURLConnection.HTTP_OK) return@withContext null
                val text = connection.inputStream.bufferedReader().use { it.readText() }
                val json = JSONObject(text)

                val remoteCode = json.optString("tag_name", "")
                    .removePrefix("v")
                    .toIntOrNull() ?: return@withContext null
                if (remoteCode <= currentVersionCode(context)) return@withContext null

                val assets = json.optJSONArray("assets")
                var url = ""
                if (assets != null) {
                    for (i in 0 until assets.length()) {
                        val asset = assets.getJSONObject(i)
                        if (asset.optString("name").endsWith(".apk")) {
                            url = asset.optString("browser_download_url")
                            break
                        }
                    }
                }
                if (url.isBlank()) return@withContext null

                UpdateInfo(
                    versionCode = remoteCode,
                    versionName = json.optString("name", "v$remoteCode"),
                    downloadUrl = url,
                    notes = json.optString("body", "")
                )
            } finally {
                connection.disconnect()
            }
        } catch (e: Exception) {
            null
        }
    }

    fun currentVersionName(context: Context): String {
        return try {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "未知"
        } catch (e: Exception) {
            "未知"
        }
    }

    fun currentVersionCode(context: Context): Int {
        return try {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(context.packageName, 0).versionCode
        } catch (e: Exception) {
            0
        }
    }

    /** 用系统 DownloadManager 下载，完成后拉起安装器 */
    fun downloadAndInstall(context: Context, url: String) {
        val request = DownloadManager.Request(Uri.parse(url)).apply {
            setTitle("图片整理助手更新")
            setDescription("正在下载新版本…")
            setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            setDestinationInExternalFilesDir(
                context,
                Environment.DIRECTORY_DOWNLOADS,
                "image-organizer-update.apk"
            )
            setAllowedOverMetered(true)
            setAllowedOverRoaming(true)
        }
        val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val downloadId = manager.enqueue(request)

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                val id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L)
                if (id != downloadId) return
                c.unregisterReceiver(this)
                val uri = manager.getUriForDownloadedFile(downloadId) ?: return
                val install = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                try {
                    c.startActivity(install)
                } catch (e: Exception) {
                    // 用户未允许「安装未知应用」时忽略
                }
            }
        }
        val filter = IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            context.registerReceiver(receiver, filter)
        }
    }
}
