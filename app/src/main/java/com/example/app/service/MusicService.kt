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
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.example.app.data.LiveAuditLog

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

        fun setAudioOnlyMode(audioOnly: Boolean) {
            playerInstance?.let { p ->
                p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, audioOnly)
                    .build()
            }
        }
    }

    @OptIn(UnstableApi::class)
    override fun onCreate() {
        super.onCreate()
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
        val smartFactory = ResolvingDataSource.Factory(baseHttp) { spec -> val u = spec.uri.toString(); val ua = when { "c=IOS" in u -> "com.google.ios.youtube/19.29.1 (iPhone16,2; U; CPU iOS 17_5_1 like Mac OS X;)"; "c=ANDROID" in u -> "com.google.android.youtube/19.29.37 (Linux; U; Android 14) gzip"; else -> "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36" }; spec.buildUpon().setHttpRequestHeaders(mapOf("User-Agent" to ua, "Referer" to "https://youtube.com")).build() }
        val player = ExoPlayer.Builder(this, renderersFactory).setMediaSourceFactory(DefaultMediaSourceFactory(this).setDataSourceFactory(smartFactory))
            .setLoadControl(loadControl)
            .setAudioAttributes(audioAttrs, true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()

        player.skipSilenceEnabled = true
        playerInstance = player

        player.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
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
        super.onDestroy()
    }
}
