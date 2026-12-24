package com.shadowcloud.app.data

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import com.shadowcloud.app.network.SoundCloudClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.Request
import java.io.File
import java.io.IOException

@Serializable
data class DownloadedTrack(
    val track: Track,
    val filePath: String,
    val extension: String,
    val sizeBytes: Long,
    val downloadedAtMs: Long = System.currentTimeMillis()
)

class OfflineTrackStore(private val context: Context) {
    companion object {
        private const val TAG = "OfflineTrackStore"
        private val json = Json { ignoreUnknownKeys = true }
    }

    private val dir = File(context.filesDir, "downloads").apply { mkdirs() }
    private val indexFile = File(dir, "index.json")

    private val _downloads = MutableStateFlow<List<DownloadedTrack>>(loadIndex())
    val downloads: StateFlow<List<DownloadedTrack>> = _downloads.asStateFlow()

    private fun loadIndex(): List<DownloadedTrack> {
        if (!indexFile.exists()) return emptyList()
        return try {
            val list = json.decodeFromString<List<DownloadedTrack>>(indexFile.readText())
            list.filter { File(it.filePath).exists() }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to read downloads index: ${e.message}")
            emptyList()
        }
    }

    private fun saveIndex(list: List<DownloadedTrack>) {
        try {
            indexFile.writeText(json.encodeToString(list))
        } catch (e: Exception) {
            Log.w(TAG, "Failed to write downloads index: ${e.message}")
        }
    }

    fun isDownloaded(trackId: Long): Boolean =
        _downloads.value.any { it.track.id == trackId && File(it.filePath).exists() }

    fun getLocalFile(trackId: Long): File? {
        val entry = _downloads.value.firstOrNull { it.track.id == trackId } ?: return null
        val file = File(entry.filePath)
        return if (file.exists() && file.length() > 0L) file else null
    }

    fun deleteDownload(trackId: Long) {
        val current = _downloads.value
        val entry = current.firstOrNull { it.track.id == trackId } ?: return
        runCatching { File(entry.filePath).delete() }
        val updated = current.filterNot { it.track.id == trackId }
        _downloads.value = updated
        saveIndex(updated)
    }

    private fun sanitizeFileName(name: String): String =
        name.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().take(80).ifBlank { "track" }

    private fun exportToPublicMusic(src: File, track: Track, ext: String) {
        try {
            val fileName = "${sanitizeFileName("${track.artist} - ${track.title}")}.$ext"
            val mime = if (ext == "mp3") "audio/mpeg" else "audio/mp4"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Audio.Media.DISPLAY_NAME, fileName)
                    put(MediaStore.Audio.Media.MIME_TYPE, mime)
                    put(MediaStore.Audio.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MUSIC}/ShadowCloud")
                    put(MediaStore.Audio.Media.ARTIST, track.artist)
                    put(MediaStore.Audio.Media.TITLE, track.title)
                    put(MediaStore.Audio.Media.IS_MUSIC, 1)
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values) ?: return
                resolver.openOutputStream(uri)?.use { out ->
                    src.inputStream().use { inp -> inp.copyTo(out) }
                }
            } else {
                @Suppress("DEPRECATION")
                val pubDir = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC),
                    "ShadowCloud"
                ).apply { mkdirs() }
                src.copyTo(File(pubDir, fileName), overwrite = true)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Public Music export skipped: ${e.message}")
        }
    }

    private suspend fun fetchBytesWithRetry(client: SoundCloudClient, url: String, maxRetries: Int = 4): ByteArray {
        var lastError: Exception? = null
        for (attempt in 0 until maxRetries) {
            try {
                val req = Request.Builder().url(url).build()
                client.mediaHttpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        val code = resp.code
                        if (code < 500 && code != 429) {
                            throw IOException("HTTP $code")
                        }
                        throw IOException("HTTP $code")
                    }
                    return resp.body?.bytes() ?: throw IOException("Пустой ответ сервера")
                }
            } catch (e: Exception) {
                lastError = e
                if (attempt < maxRetries - 1) {
                    delay(350L * (1 shl attempt))
                }
            }
        }
        throw lastError ?: IOException("Не удалось скачать аудио")
    }

    suspend fun downloadTrack(client: SoundCloudClient, track: Track): Result<DownloadedTrack> =
        withContext(Dispatchers.IO) {
            try {
                // Prefer progressive MP3 so the exported file is a real .mp3 whenever available.
                val stream = try {
                    client.resolveStream(track, preferHighQuality = false)
                } catch (_: Exception) {
                    client.resolveStream(track, preferHighQuality = true)
                }

                val isHls = stream.hls || stream.url.contains(".m3u8")
                val ext = if (!isHls || stream.codec == StreamCodec.MP3) "mp3" else "m4a"
                val outFile = File(dir, "${track.id}.$ext")
                val tmpFile = File(dir, "${track.id}.$ext.part")

                if (!isHls) {
                    val bytes = fetchBytesWithRetry(client, stream.url)
                    tmpFile.writeBytes(bytes)
                } else {
                    val m3u8Text = String(fetchBytesWithRetry(client, stream.url), Charsets.UTF_8)
                    val baseDir = stream.url.substringBeforeLast('/', "") + "/"
                    fun abs(seg: String) = if (seg.startsWith("http")) seg else baseDir + seg

                    val segUrls = mutableListOf<String>()
                    for (raw in m3u8Text.lineSequence()) {
                        val line = raw.trim()
                        if (line.isEmpty()) continue
                        if (line.startsWith("#EXT-X-MAP:")) {
                            val idx = line.indexOf("URI=\"")
                            if (idx >= 0) {
                                val after = line.substring(idx + 5)
                                val end = after.indexOf('"')
                                if (end > 0) segUrls.add(abs(after.substring(0, end)))
                            }
                            continue
                        }
                        if (line.startsWith("#")) continue
                        segUrls.add(abs(line))
                    }
                    if (segUrls.isEmpty()) {
                        throw IOException("HLS плейлист пуст")
                    }
                    tmpFile.outputStream().use { out ->
                        for (seg in segUrls) {
                            out.write(fetchBytesWithRetry(client, seg))
                        }
                    }
                }

                if (tmpFile.length() == 0L) {
                    tmpFile.delete()
                    throw IOException("Скачанный файл пуст")
                }
                if (outFile.exists()) outFile.delete()
                tmpFile.renameTo(outFile)

                exportToPublicMusic(outFile, track, ext)

                val entry = DownloadedTrack(
                    track = track,
                    filePath = outFile.absolutePath,
                    extension = ext,
                    sizeBytes = outFile.length()
                )
                val updated = listOf(entry) + _downloads.value.filterNot { it.track.id == track.id }
                _downloads.value = updated
                saveIndex(updated)
                Result.success(entry)
            } catch (e: Exception) {
                Log.e(TAG, "Download failed for ${track.title}: ${e.message}")
                Result.failure(e)
            }
        }
}
