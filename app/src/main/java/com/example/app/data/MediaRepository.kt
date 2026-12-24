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
            NewPipe.init(OkHttpDownloader())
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
        }.onFailure { LiveAuditLog.log("SD_SCAN", it.message ?: "Error leyendo SD") }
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
        if (!track.isYoutube) return@withContext Pair(track.uriOrUrl, null)
        val safeId = track.uriOrUrl.hashCode().toString()
        val cachedFile = File(cacheDir, "$safeId.m4a")
        if (audioOnly && cachedFile.exists() && cachedFile.length() > 1024) {
            return@withContext Pair(cachedFile.toURI().toString(), null)
        }
        runCatching {
            ensureNewPipe()
            val info = StreamInfo.getInfo(ServiceList.YouTube, track.uriOrUrl)
            val bestAudio = info.audioStreams.maxByOrNull { it.averageBitrate }?.content ?: ""
            val bestVideo = if (!audioOnly) {
                info.videoOnlyStreams.filter { it.height <= 480 }.maxByOrNull { it.height }?.content
            } else null
            Pair(bestAudio, bestVideo)
        }.getOrElse {
            LiveAuditLog.log("YT_STREAM", it.message ?: "Error extrayendo flujo")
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
            val resp = httpClient.newCall(Request.Builder().url(audioUrl).build()).execute()
            resp.body?.byteStream()?.use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            }
            target.exists() && target.length() > 1024
        }.getOrElse {
            LiveAuditLog.log("YT_CACHE", it.message ?: "Error guardando cache")
            false
        }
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
