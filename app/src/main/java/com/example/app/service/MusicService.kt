package com.example.app.service

import android.content.Intent
import android.media.audiofx.Equalizer
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import android.content.Context
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.PowerManager
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import com.example.app.data.LiveAuditLog
import com.example.app.data.MediaRepository
import com.example.app.data.TrackItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class MusicService : MediaSessionService() {

    private var mediaSession: MediaSession? = null

    companion object {
        var equalizer: Equalizer? = null
            private set
        var playerInstance: ExoPlayer? = null
            private set
        var onNextTrack: (() -> Unit)? = null
        var onPrevTrack: (() -> Unit)? = null
        var onPlaybackFailed: ((PlaybackException) -> Unit)? = null
        var serviceQueue: List<TrackItem> = emptyList()
        var currentServiceTrack: TrackItem? = null
        private var lastRetriedId: String? = null
        var serviceAudioOnly: Boolean = false
        var onTrackChanged: ((TrackItem) -> Unit)? = null
        var onLoadingChanged: ((Boolean) -> Unit)? = null
        private var serviceInstance: MusicService? = null
        fun playFromService(track: TrackItem, queue: List<TrackItem>? = null, audioOnly: Boolean = serviceAudioOnly) {
            if (queue != null) serviceQueue = queue
            serviceAudioOnly = audioOnly
            currentServiceTrack = track
            onTrackChanged?.invoke(track)
            serviceInstance?.launchTrack(track, audioOnly)
        }

        fun setAudioOnlyMode(audioOnly: Boolean) {
            playerInstance?.let { p ->
                p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, audioOnly)
                    .build()
            }
        }
    }

    @OptIn(UnstableApi::class)
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var loadJob: Job? = null
    private var preloadJob: Job? = null
    private var preloadedPair: Pair<String, Pair<String, String?>>? = null
    private var cpuWakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private val repo by lazy { MediaRepository(applicationContext) }
    private fun preloadNext() {
        preloadJob?.cancel()
        val idx = serviceQueue.indexOfFirst { it.id == currentServiceTrack?.id }
        val next = when {
            idx >= 0 && idx + 1 < serviceQueue.size -> serviceQueue[idx + 1]
            serviceQueue.isNotEmpty() && playerInstance?.repeatMode == Player.REPEAT_MODE_ALL -> serviceQueue[0]
            else -> null
        } ?: return
        if (!next.isYoutube || preloadedPair?.first == next.id) return
        preloadJob = serviceScope.launch {
            val res = repo.resolvePlayableStream(next, serviceAudioOnly)
            if (res != null && res.first.isNotBlank()) preloadedPair = Pair(next.id, res)
        }
    }
    private fun launchTrack(track: TrackItem, audioOnly: Boolean) {
        loadJob?.cancel()
        loadJob = serviceScope.launch {
            onLoadingChanged?.invoke(true)
            val cached = preloadedPair?.takeIf { it.first == track.id }?.second
            val streamPair = when {
                !track.isYoutube -> Pair(track.uriOrUrl, null)
                cached != null -> cached
                else -> repo.resolvePlayableStream(track, audioOnly)
            }
            onLoadingChanged?.invoke(false)
            if (streamPair == null || streamPair.first.isBlank()) { onNextTrack?.invoke(); return@launch }
            val resolved = track.copy(uriOrUrl = streamPair.first, id = if (track.isYoutube) track.uriOrUrl else track.id)
            currentServiceTrack = resolved
            onTrackChanged?.invoke(resolved)
            val p = playerInstance ?: return@launch
            val meta = MediaMetadata.Builder().setTitle(resolved.title).setArtist(resolved.artist).build()
            val item = MediaItem.Builder().setMediaId(resolved.id).setUri(streamPair.first).setMimeType(streamPair.second).setMediaMetadata(meta).build()
            setAudioOnlyMode(audioOnly)
            p.setMediaItem(item)
            p.prepare()
            p.play()
            preloadNext()
        }
    }
    override fun onCreate() {
        super.onCreate()
        serviceInstance = this
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        cpuWakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PlayB::BgPlaybackLock").apply { setReferenceCounted(false); acquire() }
        val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        @Suppress("DEPRECATION")
        wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "PlayB::BgWifiLock").apply { setReferenceCounted(false); acquire() }
        val renderersFactory = DefaultRenderersFactory(this)
            .setEnableDecoderFallback(true)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)

        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(15000, 45000, 1500, 3000)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        val audioAttrs = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()

        val baseHttp = DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(true)
        val baseDs = DefaultDataSource.Factory(this, baseHttp)
        val smartFactory = ResolvingDataSource.Factory(baseDs) { spec -> val u = spec.uri.toString(); val ua = when { "c=IOS" in u -> "com.google.ios.youtube/19.29.1 (iPhone16,2; U; CPU iOS 17_5_1 like Mac OS X;)"; "c=ANDROID" in u -> "com.google.android.youtube/19.29.37 (Linux; U; Android 14) gzip"; else -> "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36" }; val h = mutableMapOf("User-Agent" to ua, "Referer" to "https://youtube.com", "Origin" to "https://youtube.com"); val ck = com.example.app.data.YouTubeAuthHelper.getCookieString(); if (ck.isNotBlank()) h["Cookie"] = ck; spec.buildUpon().setHttpRequestHeaders(h).build() }
        val player = ExoPlayer.Builder(this, renderersFactory).setMediaSourceFactory(DefaultMediaSourceFactory(this).setDataSourceFactory(smartFactory))
            .setLoadControl(loadControl)
            .setAudioAttributes(audioAttrs, true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()

        player.skipSilenceEnabled = true
        playerInstance = player

        player.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                val cur = currentServiceTrack
                if (cur != null && cur.isYoutube && cur.id.startsWith("http") && lastRetriedId != cur.id) { lastRetriedId = cur.id; launchTrack(cur.copy(uriOrUrl = cur.id), serviceAudioOnly); return }
                val item = player.currentMediaItem
                val uriStr = item?.localConfiguration?.uri?.toString() ?: "desconocida"
                val mime = item?.localConfiguration?.mimeType ?: "auto"
                onPlaybackFailed?.invoke(error)
                LiveAuditLog.log(
                    "PLAYER_ERR",
                    "Fallo reproduccion (${error.errorCodeName})",
                    error,
                    mapOf("Titulo" to (item?.mediaMetadata?.title?.toString() ?: "?"), "URI" to uriStr, "MIME" to mime, "Code" to error.errorCode.toString())
                )
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED && player.repeatMode != Player.REPEAT_MODE_ONE) {
                    val idx = serviceQueue.indexOfFirst { it.id == currentServiceTrack?.id }
                    if (idx >= 0 && idx + 1 < serviceQueue.size) playFromService(serviceQueue[idx + 1])
                    else if (serviceQueue.isNotEmpty() && player.repeatMode == Player.REPEAT_MODE_ALL) playFromService(serviceQueue[0])
                }
            }
            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                if (audioSessionId != C.AUDIO_SESSION_ID_UNSET && audioSessionId > 0) {
                    runCatching {
                        equalizer?.release()
                        equalizer = Equalizer(0, audioSessionId).apply { enabled = true }
                    }
                }
            }
        })

        val sessionPlayer = object : ForwardingPlayer(player) {
            override fun getAvailableCommands(): Player.Commands = super.getAvailableCommands().buildUpon().addAll(Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM).build()
            override fun isCommandAvailable(command: Int): Boolean = command in listOf(Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM) || super.isCommandAvailable(command)
            override fun seekToNext() { onNextTrack?.invoke() }
            override fun seekToNextMediaItem() { onNextTrack?.invoke() }
            override fun seekToPrevious() { onPrevTrack?.invoke() }
            override fun seekToPreviousMediaItem() { onPrevTrack?.invoke() }
        }
        mediaSession = MediaSession.Builder(this, sessionPlayer).build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = mediaSession?.player
        if (player != null && (!player.playWhenReady || player.mediaItemCount == 0)) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        runCatching { equalizer?.release() }
        equalizer = null
        playerInstance = null
        mediaSession?.run {
            player.release()
            release()
            mediaSession = null
        }
        serviceInstance = null
        preloadJob?.cancel()
        serviceScope.cancel()
        runCatching { if (cpuWakeLock?.isHeld == true) cpuWakeLock?.release() }
        runCatching { if (wifiLock?.isHeld == true) wifiLock?.release() }
        super.onDestroy()
    }
}
