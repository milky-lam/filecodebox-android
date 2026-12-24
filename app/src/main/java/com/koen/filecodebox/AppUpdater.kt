package com.koen.filecodebox

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit

data class ReleaseInfo(
    val tagName: String,
    val versionName: String,
    val releaseNotes: String,
    val apkUrl: String,
    val htmlUrl: String,
    val sizeBytes: Long
)

class AppUpdater {
    companion object {
        private const val LATEST_RELEASE_API =
            "https://api.github.com/repos/milky-lam/filecodebox-android/releases/latest"

        fun currentVersionName(context: Context): String {
            return try {
                val pInfo = context.packageManager.getPackageInfo(context.packageName, 0)
                pInfo.versionName ?: "1.0.0"
            } catch (_: Exception) {
                "1.0.0"
            }
        }

        /**
         * 比较语义化版本号（如 "1.0.4" 与 "1.0.3"），若 remote > local 返回 true。
         */
        fun isNewerVersion(remote: String, local: String): Boolean {
            val rParts = remote.trim().removePrefix("v").split(".").map { it.toIntOrNull() ?: 0 }
            val lParts = local.trim().removePrefix("v").split(".").map { it.toIntOrNull() ?: 0 }
            val maxLen = maxOf(rParts.size, lParts.size)
            for (i in 0 until maxLen) {
                val r = rParts.getOrElse(i) { 0 }
                val l = lParts.getOrElse(i) { 0 }
                if (r != l) return r > l
            }
            return false
        }
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    fun checkLatestRelease(): ReleaseInfo? {
        val req = Request.Builder()
            .url(LATEST_RELEASE_API)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "FileCodeBox-Android-Updater")
            .get()
            .build()

        client.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw IOException("检查更新失败 (HTTP ${resp.code})")
            val json = JSONObject(raw)
            val tag = json.optString("tag_name").trim()
            val ver = tag.removePrefix("v")
            val body = json.optString("body").ifBlank { "常规功能优化与体验改进" }
            val htmlUrl = json.optString("html_url")
            val assets = json.optJSONArray("assets") ?: return null

            var apkUrl = ""
            var sizeBytes = 0L
            for (i in 0 until assets.length()) {
                val item = assets.getJSONObject(i)
                val name = item.optString("name")
                if (name.endsWith(".apk", ignoreCase = true)) {
                    apkUrl = item.optString("browser_download_url")
                    sizeBytes = item.optLong("size", 0L)
                    break
                }
            }
            if (apkUrl.isBlank()) return null
            return ReleaseInfo(tag, ver, body, apkUrl, htmlUrl, sizeBytes)
        }
    }

    fun downloadApk(
        context: Context,
        apkUrl: String,
        onProgress: (percent: Int, downloadedMb: Double, totalMb: Double) -> Unit
    ): File {
        val updateDir = File(context.cacheDir, "updates").apply { mkdirs() }
        val targetFile = File(updateDir, "app-update.apk")
        if (targetFile.exists()) targetFile.delete()

        val req = Request.Builder()
            .url(apkUrl)
            .header("User-Agent", "FileCodeBox-Android-Updater")
            .get()
            .build()

        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("下载安装包失败 (HTTP ${resp.code})")
            val body = resp.body ?: throw IOException("安装包响应为空")
            val total = body.contentLength()
            var downloaded = 0L

            body.byteStream().use { input ->
                FileOutputStream(targetFile).use { output ->
                    val buf = ByteArray(16 * 1024)
                    var read: Int
                    var lastPct = -1
                    while (input.read(buf).also { read = it } != -1) {
                        output.write(buf, 0, read)
                        downloaded += read
                        val pct = if (total > 0) ((downloaded * 100) / total).toInt().coerceIn(0, 100) else 0
                        if (pct != lastPct) {
                            lastPct = pct
                            onProgress(
                                pct,
                                downloaded / 1024.0 / 1024.0,
                                if (total > 0) total / 1024.0 / 1024.0 else 0.0
                            )
                        }
                    }
                    output.flush()
                }
            }
        }
        return targetFile
    }

    fun canInstallPackages(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else {
            true
        }
    }

    fun buildInstallIntent(context: Context, apkFile: File): Intent {
        val uri: Uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}
