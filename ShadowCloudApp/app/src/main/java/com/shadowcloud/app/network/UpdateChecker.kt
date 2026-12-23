package com.shadowcloud.app.network

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.shadowcloud.app.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

data class AppUpdate(
    val version: String,
    val tagName: String,
    val downloadUrl: String,
    val assetName: String,
    val notes: String
)

object UpdateChecker {
    private const val RELEASES_API =
        "https://api.github.com/repos/ShadowBlade83/ShadowCloud/releases/latest"

    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()

    private fun parseSemver(s: String): List<Int> =
        s.trim().removePrefix("v").removePrefix("V")
            .split(".")
            .mapNotNull { part -> part.takeWhile { it.isDigit() }.toIntOrNull() }

    private fun isNewer(remoteTag: String, current: String): Boolean {
        val r = parseSemver(remoteTag)
        val c = parseSemver(current)
        val len = maxOf(r.size, c.size)
        for (i in 0 until len) {
            val rv = r.getOrElse(i) { 0 }
            val cv = c.getOrElse(i) { 0 }
            if (rv != cv) return rv > cv
        }
        return false
    }

    suspend fun checkForUpdate(): Result<AppUpdate?> = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder()
                .url(RELEASES_API)
                .header("User-Agent", "ShadowCloud-Android/${BuildConfig.VERSION_NAME}")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(Exception("GitHub API HTTP ${resp.code}"))
                }
                val json = JSONObject(resp.body?.string().orEmpty())
                val tag = json.optString("tag_name", "")
                if (!isNewer(tag, BuildConfig.VERSION_NAME)) {
                    return@withContext Result.success(null)
                }
                val assets = json.optJSONArray("assets") ?: return@withContext Result.success(null)
                var foundUrl = ""
                var foundName = ""
                for (i in 0 until assets.length()) {
                    val a = assets.getJSONObject(i)
                    val name = a.optString("name", "")
                    if (name.endsWith(".apk", ignoreCase = true)) {
                        foundName = name
                        foundUrl = a.optString("browser_download_url", "")
                        break
                    }
                }
                if (foundUrl.isBlank()) return@withContext Result.success(null)
                Result.success(
                    AppUpdate(
                        version = tag.removePrefix("v").removePrefix("V"),
                        tagName = tag,
                        downloadUrl = foundUrl,
                        assetName = foundName,
                        notes = json.optString("body", "")
                    )
                )
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun downloadAndInstall(context: Context, update: AppUpdate): Result<Unit> =
        withContext(Dispatchers.IO) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                    !context.packageManager.canRequestPackageInstalls()
                ) {
                    withContext(Dispatchers.Main) {
                        val permIntent = Intent(
                            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:${context.packageName}")
                        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        context.startActivity(permIntent)
                    }
                    return@withContext Result.failure(
                        Exception("Разрешите установку неизвестных приложений и нажмите «Обновить» снова")
                    )
                }

                val dir = File(context.cacheDir, "updates").apply { mkdirs() }
                val apkFile = File(dir, update.assetName.ifBlank { "ShadowCloud-update.apk" })
                val req = Request.Builder()
                    .url(update.downloadUrl)
                    .header("User-Agent", "ShadowCloud-Android/${BuildConfig.VERSION_NAME}")
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        return@withContext Result.failure(Exception("Download HTTP ${resp.code}"))
                    }
                    val body = resp.body ?: return@withContext Result.failure(Exception("Пустой ответ"))
                    apkFile.outputStream().use { out -> body.byteStream().copyTo(out) }
                }

                val uri = FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    apkFile
                )
                withContext(Dispatchers.Main) {
                    val installIntent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, "application/vnd.android.package-archive")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(installIntent)
                }
                Result.success(Unit)
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
}
