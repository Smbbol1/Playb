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
        val vid = Regex("(?:v=|youtu[.]be/|shorts/)([A-Za-z0-9_-]{11})").find(ytUrl)?.groupValues?.getOrNull(1) ?: return Pair("", null)
        val clients = listOf(
            Triple("ANDROID_VR", "1.56.21", "com.google.android.apps.youtube.vr.oculus/1.56.21 (Linux; U; Android 12; Quest 3 Build/SQ3A.220605.009.A1) gzip"),
            Triple("TVHTML5_SIMPLY_EMBEDDED_PLAYER", "2.0", "Mozilla/5.0 (SMART-TV; Linux; Tizen 6.5) AppleWebKit/537.36 (KHTML, like Gecko) SamsungBrowser/5.0 Chrome/85.0.4183.93 TV Safari/537.36"),
            Triple("IOS", "19.29.1", "com.google.ios.youtube/19.29.1 (iPhone16,2; U; CPU iOS 17_5_1 like Mac OS X;)")
        )
        val freshClient = OkHttpClient.Builder().connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS).readTimeout(12, java.util.concurrent.TimeUnit.SECONDS).build()
        for ((cName, cVer, ua) in clients) {
            val res = runCatching {
                val clientObj = org.json.JSONObject().put("clientName", cName).put("clientVersion", cVer).put("hl", "es").put("gl", "US")
                val rootObj = org.json.JSONObject().put("videoId", vid).put("context", org.json.JSONObject().put("client", clientObj))
                if (cName.startsWith("TV")) rootObj.put("thirdParty", org.json.JSONObject().put("embedUrl", "https://www.youtube.com/"))
                val payload = rootObj.toString()
                val conn = (java.net.URL("https://www.youtube.com" + "/youtubei/v1/player?prettyPrint=false").openConnection() as java.net.HttpURLConnection).apply {
                    requestMethod = "POST"; connectTimeout = 10000; readTimeout = 12000; doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    setRequestProperty("User-Agent", ua)
                    setRequestProperty("X-YouTube-Client-Name", when (cName) { "IOS" -> "5"; "ANDROID_VR" -> "28"; else -> "85" })
                    setRequestProperty("X-YouTube-Client-Version", cVer)
            val ck = YouTubeAuthHelper.getCookieString()
            if (ck.isNotBlank()) setRequestProperty("Cookie", ck)
            YouTubeAuthHelper.getSapisidAuthHeader()?.let { setRequestProperty("Authorization", it); setRequestProperty("Origin", "https://www.youtube.com") }
                }
                conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                val sd = org.json.JSONObject(body).optJSONObject("streamingData") ?: return@runCatching Pair("", null)
                val af = sd.optJSONArray("adaptiveFormats") ?: sd.optJSONArray("formats") ?: return@runCatching Pair("", null)
                var bestA = ""; var maxB = 0L; var bestV: String? = null
                for (i in 0 until af.length()) {
                    val it = af.getJSONObject(i)
                    val mime = it.optString("mimeType")
                    val u = it.optString("url")
                    if (!u.startsWith("http")) continue
                    if (mime.contains("audio/")) {
                        val br = it.optLong("bitrate", 0L)
                        if (br >= maxB) { maxB = br; bestA = u }
                    } else if (!audioOnly && mime.contains("video/mp4") && it.optInt("height", 0) in 144..480) {
                        bestV = u
                    }
                }
                if (bestA.isNotBlank()) Pair(bestA, bestV) else Pair("", null)
            }.getOrDefault(Pair("", null))
            if (res.first.isNotBlank()) return res
        }
        val wvUrl = fetchViaHeadlessWebView(vid)
        return if (wvUrl.isNotBlank()) Pair(wvUrl, null) else Pair("", null)
    }

    private fun fetchViaHeadlessWebView(vid: String): String {
        val latch = java.util.concurrent.CountDownLatch(1)
        var captured = ""
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            runCatching {
                val wv = android.webkit.WebView(context)
                wv.settings.javaScriptEnabled = true
                wv.settings.domStorageEnabled = true
                wv.settings.mediaPlaybackRequiresUserGesture = false
                wv.webViewClient = object : android.webkit.WebViewClient() {
                    override fun onPageFinished(view: android.webkit.WebView?, url: String?) {
                        view?.evaluateJavascript("document.querySelector(video)?.play();document.querySelector(.ytp-large-play-button)?.click();", null)
                    }
                    override fun shouldInterceptRequest(view: android.webkit.WebView?, request: android.webkit.WebResourceRequest?): android.webkit.WebResourceResponse? {
                        val u = request?.url?.toString() ?: return null
                        if (captured.isBlank() && "googlevideo.com" in u && ("mime=audio" in u || "itag=18" in u || "itag=140" in u || "itag=251" in u)) {
                            captured = u.replace(Regex("&range=[^&]+"), "")
                            android.os.Handler(android.os.Looper.getMainLooper()).post { runCatching { wv.stopLoading(); wv.destroy() } }
                            latch.countDown()
                        }
                        return super.shouldInterceptRequest(view, request)
                    }
                }
                wv.loadUrl("https://youtube.com" + "/watch?v=" + vid)
            }.onFailure { latch.countDown() }
        }
        latch.await(12, java.util.concurrent.TimeUnit.SECONDS)
        return captured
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
