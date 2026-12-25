package com.example.app.data

import android.content.ContentUris
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.io.File

class MediaRepository(private val context: Context) {

    private var npInitialized = false
    private val cacheDir = File(context.filesDir, "yt_audio_cache").apply { mkdirs() }
    private val playlistFile = File(context.filesDir, "hybrid_playlist.json")
    private val httpClient = OkHttpClient()

    private fun ensureNewPipe() {
        if (!npInitialized) {
            NewPipe.init(
                OkHttpDownloader(),
                org.schabi.newpipe.extractor.localization.Localization("es", "ES"),
                org.schabi.newpipe.extractor.localization.ContentCountry("US")
            )
            npInitialized = true
        }
    }

    fun isWifiConnected(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }

    suspend fun scanLocalAudio(): List<TrackItem> = withContext(Dispatchers.IO) {
        val list = mutableListOf<TrackItem>()
        val uri = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val proj = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.DURATION
        )
        runCatching {
            val sel = "${MediaStore.Audio.Media.DURATION} > 4000"
            context.contentResolver.query(
                uri, proj, sel, null,
                "${MediaStore.Audio.Media.TITLE} ASC"
            )?.use { c ->
                val idCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val titleCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                val artistCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                val durCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                while (c.moveToNext()) {
                    val id = c.getLong(idCol)
                    val contentUri = ContentUris.withAppendedId(uri, id).toString()
                    list.add(
                        TrackItem(
                            id = "sd_$id",
                            title = c.getString(titleCol) ?: "Audio Local",
                            artist = c.getString(artistCol) ?: "Tarjeta SD",
                            uriOrUrl = contentUri,
                            isYoutube = false,
                            durationMs = c.getLong(durCol)
                        )
                    )
                }
            }
        }.onFailure {
            LiveAuditLog.log("SD_SCAN", "Fallo leyendo MediaStore", it, mapOf("SDK" to android.os.Build.VERSION.SDK_INT.toString()))
        }
        if (list.isEmpty()) {
            LiveAuditLog.log("SD_SCAN", "0 pistas detectadas en almacenamiento", null, mapOf("Tip" to "Verifica permiso READ_MEDIA_AUDIO/STORAGE o formatos soportados"))
        }
        list
    }

    suspend fun scanLocalVideos(): List<TrackItem> = withContext(Dispatchers.IO) {
        val list = mutableListOf<TrackItem>()
        val uri = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val proj = arrayOf(MediaStore.Video.Media._ID, MediaStore.Video.Media.TITLE, MediaStore.Video.Media.DURATION)
        runCatching {
            context.contentResolver.query(uri, proj, null, null, MediaStore.Video.Media.DATE_ADDED + " DESC")?.use { c ->
                val idCol = c.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
                val titleCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.TITLE)
                val durCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
                while (c.moveToNext()) {
                    val id = c.getLong(idCol)
                    list.add(TrackItem("vid_" + id, c.getString(titleCol) ?: "Video MP4", "Video Local", ContentUris.withAppendedId(uri, id).toString(), false, c.getLong(durCol), false, true))
                }
            }
        }
        list
    }

    suspend fun searchYoutube(query: String): List<TrackItem> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList()
        runCatching {
            ensureNewPipe()
            val extractor = ServiceList.YouTube.getSearchExtractor(query)
            extractor.fetchPage()
            extractor.initialPage.items.filterIsInstance<StreamInfoItem>().take(15).map { item ->
                val safeId = item.url.hashCode().toString()
                val cached = File(cacheDir, "$safeId.m4a").exists()
                TrackItem(
                    id = "yt_$safeId",
                    title = item.name ?: "Video YouTube",
                    artist = item.uploaderName ?: "YouTube",
                    uriOrUrl = item.url,
                    isYoutube = true,
                    durationMs = item.duration * 1000L,
                    isCached = cached
                )
            }
        }.getOrElse {
            LiveAuditLog.log("YT_SEARCH", it.message ?: "Error buscando en YouTube")
            emptyList()
        }
    }

    suspend fun resolvePlayableStream(track: TrackItem, audioOnly: Boolean): Pair<String, String?> = withContext(Dispatchers.IO) {
        if (!track.isYoutube || "googlevideo.com" in track.uriOrUrl) return@withContext Pair(track.uriOrUrl, null)
        val safeId = track.uriOrUrl.hashCode().toString()
        val cachedFile = File(cacheDir, "$safeId.m4a")
        if (audioOnly && cachedFile.exists() && cachedFile.length() > 1024) {
            return@withContext Pair(cachedFile.toURI().toString(), null)
        }
        var extRef: org.schabi.newpipe.extractor.stream.StreamExtractor? = null
        runCatching {
            ensureNewPipe()
            val ext = ServiceList.YouTube.getStreamExtractor(track.uriOrUrl)
            extRef = ext
            ext.fetchPage()
            val info = StreamInfo.getInfo(ext)
            val bestAudio = info.audioStreams.filter { !it.content.isNullOrBlank() }.maxByOrNull { it.averageBitrate }?.content
                ?: info.videoStreams.filter { !it.content.isNullOrBlank() }.minByOrNull { it.height }?.content
                ?: ""
            if (bestAudio.isBlank() || !isUrlPlayable(bestAudio)) {
                val allErrs = info.errors.mapIndexed { idx, e -> "#$idx ${e.javaClass.simpleName}: ${e.message}" }.joinToString(" | ")
                LiveAuditLog.log("YT_STREAM", "NewPipe sin stream valido, activando respaldo", info.errors.firstOrNull(), mapOf("URL" to track.uriOrUrl, "SubErrors" to allErrs.ifBlank { "HTTP/Vacio" }))
                val fb = fetchFallbackStreams(track.uriOrUrl, audioOnly)
                    if (fb.first.isNotBlank()) return@runCatching fb
            }
            val bestVideo = if (!audioOnly) {
                info.videoStreams.filter { !it.content.isNullOrBlank() && it.height <= 480 }.maxByOrNull { it.height }?.content
            } else null
            Pair(bestAudio, bestVideo)
        }.getOrElse {
            val subErrs = it.cause?.let { c -> "${c.javaClass.simpleName}: ${c.message}" } ?: "Sin sub-errores"
            LiveAuditLog.log("YT_STREAM", it.message ?: "Error extrayendo flujo", it, mapOf("URL" to track.uriOrUrl, "SubErrors" to subErrs))
            Pair("", null)
        }
    }

    suspend fun cacheYoutubeAudio(track: TrackItem, maxCacheMb: Int = 1024): Boolean = withContext(Dispatchers.IO) {
        if (!track.isYoutube) return@withContext false
        runCatching {
            val (audioUrl, _) = resolvePlayableStream(track, true)
            if (audioUrl.isBlank() || audioUrl.startsWith("file:")) return@withContext true
            enforceCacheLimit(maxCacheMb)
            val safeId = track.uriOrUrl.hashCode().toString()
            val target = File(cacheDir, "$safeId.m4a")
            val resp = httpClient.newCall(Request.Builder().url(audioUrl).header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36").header("Referer", "https://youtube.com").build()).execute()
            resp.body?.byteStream()?.use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            }
            target.exists() && target.length() > 1024
        }.getOrElse {
            LiveAuditLog.log("YT_CACHE", it.message ?: "Error guardando cache")
            false
        }
    }

    private fun isUrlPlayable(url: String): Boolean = runCatching {
        val req = Request.Builder().url(url).header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36").header("Referer", "https://youtube.com").header("Range", "bytes=0-1023").build()
        httpClient.newCall(req).execute().use { it.code in 200..206 }
    }.getOrDefault(false)

    private fun fetchFallbackStreams(ytUrl: String, audioOnly: Boolean): Pair<String, String?> {
        val vid = Regex("(?:v=|youtu\\.be/|shorts/)([A-Za-z0-9_-]{11})").find(ytUrl)?.groupValues?.getOrNull(1) ?: return Pair("", null)
        val hosts = listOf("https://kavin.rocks", "https://adminforge.de", "https://drgns.space", "https://private.coffee", "https://nerdvpn.de", "https://nadeko.net")
        for (h in hosts) {
            val res = runCatching {
                val target = if ("invidious" in h || "nadeko" in h) "$h/api/v1/videos/$vid" else "$h/streams/$vid"
                val body = httpClient.newCall(Request.Builder().url(target).header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/131.0.0.0 Mobile Safari/537.36").build()).execute().use { it.body?.string() ?: "" }
                val obj = org.json.JSONObject(body)
                val arr = obj.optJSONArray("audioStreams") ?: obj.optJSONArray("adaptiveFormats") ?: return@runCatching Pair("", null)
                var bestA = ""; var maxB = 0L
                for (i in 0 until arr.length()) {
                    val it = arr.getJSONObject(i)
                    val mime = it.optString("mimeType", it.optString("type"))
                    val u = it.optString("url")
                    val br = it.optLong("bitrate", 0L)
                    if (mime.contains("audio") && u.startsWith("http") && br >= maxB) { maxB = br; bestA = u }
                }
                var bestV: String? = null
                if (!audioOnly) {
                    val vArr = obj.optJSONArray("videoStreams") ?: arr
                    for (i in 0 until vArr.length()) {
                        val it = vArr.getJSONObject(i)
                        val mime = it.optString("mimeType", it.optString("type"))
                        val u = it.optString("url")
                        val ht = it.optInt("height", 0)
                        if (mime.contains("video") && u.startsWith("http") && ht in 144..480) { bestV = u; break }
                    }
                }
                if (bestA.isNotBlank() && isUrlPlayable(bestA)) Pair(bestA, bestV) else Pair("", null)
            }.getOrDefault(Pair("", null))
            if (res.first.isNotBlank()) return res
        }
        return Pair("", null)
    }

    private fun enforceCacheLimit(maxMb: Int) {
        val maxBytes = maxMb * 1024L * 1024L
        val files = cacheDir.listFiles()?.sortedBy { it.lastModified() }?.toMutableList() ?: return
        var total = files.sumOf { it.length() }
        while (total > maxBytes && files.isNotEmpty()) {
            val oldest = files.removeAt(0)
            total -= oldest.length()
            oldest.delete()
        }
    }

    fun loadHybridPlaylist(): List<TrackItem> {
        if (!playlistFile.exists()) return emptyList()
        return runCatching {
            val arr = JSONArray(playlistFile.readText(Charsets.UTF_8))
            (0 until arr.length()).map { TrackItem.fromJson(arr.getJSONObject(it)) }
        }.getOrDefault(emptyList())
    }

    fun saveHybridPlaylist(tracks: List<TrackItem>) {
        runCatching {
            val arr = JSONArray()
            tracks.forEach { arr.put(it.toJson()) }
            playlistFile.writeText(arr.toString(2), Charsets.UTF_8)
        }.onFailure { LiveAuditLog.log("PLAYLIST", it.message ?: "Error guardando lista") }
    }

    fun exportPlaylistJson(): String = if (playlistFile.exists()) playlistFile.readText(Charsets.UTF_8) else "[]"
}
