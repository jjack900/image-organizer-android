package com.example.imageorganizer.data

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.widget.Toast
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

    /** 用系统 DownloadManager 下载；完成后由 UpdateInstallReceiver 发通知提示安装 */
    fun downloadAndInstall(context: Context, url: String) {
        Toast.makeText(context, "已开始下载更新，完成后点通知栏安装", Toast.LENGTH_LONG).show()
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
        context.getSharedPreferences(UpdateInstallReceiver.PREFS, Context.MODE_PRIVATE)
            .edit()
            .putLong(UpdateInstallReceiver.KEY_ID, downloadId)
            .commit()
    }

    /** 兜底：用浏览器打开 Release 页手动下载 */
    fun openReleasePage(context: Context) {
        val intent = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("https://github.com/jjack900/image-organizer-android/releases/latest")
        ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
        try {
            context.startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(context, "无法打开浏览器", Toast.LENGTH_SHORT).show()
        }
    }
}
