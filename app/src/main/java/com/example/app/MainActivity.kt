package com.example.app
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.app.PictureInPictureParams
import android.os.Bundle
import android.util.Rational
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.example.app.data.LiveAuditLog
import com.example.app.data.MediaRepository
import com.example.app.data.TrackItem
import com.example.app.service.MusicService
import com.example.app.ui.*
import com.google.common.util.concurrent.MoreExecutors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val extUri = mutableStateOf<android.net.Uri?>(null)
    private val isPipState = mutableStateOf(false)
    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean) { super.onPictureInPictureModeChanged(isInPictureInPictureMode); isPipState.value = isInPictureInPictureMode }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) extUri.value = intent?.data
        setContent {
            PlayBTheme { PlayBAppRoot(extUri.value, isPipState.value) { extUri.value = null } }
        }
    }
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        extUri.value = intent.data
    }
}

@Composable
fun PlayBAppRoot(externalUri: android.net.Uri? = null, isPipMode: Boolean = false, onConsumeUri: () -> Unit = {}) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val repo = remember { MediaRepository(ctx) }
    val pm = remember { ctx.getSystemService(Context.POWER_SERVICE) as PowerManager }
    var isBgOk by remember { mutableStateOf(pm.isIgnoringBatteryOptimizations(ctx.packageName)) }
    val lco = LocalLifecycleOwner.current
    DisposableEffect(lco) { val o = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) isBgOk = pm.isIgnoringBatteryOptimizations(ctx.packageName) }; lco.lifecycle.addObserver(o); onDispose { lco.lifecycle.removeObserver(o) } }

    var controller by remember { mutableStateOf<MediaController?>(null) }
    var isPlaying by remember { mutableStateOf(false) }
    var currentTrack by remember { mutableStateOf<TrackItem?>(null) }
    var activeQueue by remember { mutableStateOf<List<TrackItem>>(emptyList()) }
    var retriedTrackId by remember { mutableStateOf<String?>(null) }
    var selectedTab by remember { mutableIntStateOf(0) }
    var showFullPlayer by remember { mutableStateOf(false) }

    var localTracks by remember { mutableStateOf<List<TrackItem>>(emptyList()) }
    var localVideos by remember { mutableStateOf<List<TrackItem>>(emptyList()) }
    var ytTracks by remember { mutableStateOf<List<TrackItem>>(emptyList()) }
    var hybridPlaylist by remember { mutableStateOf(repo.loadHybridPlaylist()) }
    var searchQuery by remember { mutableStateOf("") }
    var isLoading by remember { mutableStateOf(false) }

    var audioOnly by remember { mutableStateOf(true) }
    var wifiOnly by remember { mutableStateOf(false) }
    var sleepMinutesLeft by remember { mutableIntStateOf(0) }

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        scope.launch { localTracks = repo.scanLocalAudio(); localVideos = repo.scanLocalVideos() }
    }

    LaunchedEffect(Unit) {
        val perms = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 33) {
            perms.add(Manifest.permission.READ_MEDIA_AUDIO)
            perms.add(Manifest.permission.READ_MEDIA_VIDEO)
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            perms.add(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        permLauncher.launch(perms.toTypedArray())

        val token = SessionToken(ctx, ComponentName(ctx, MusicService::class.java))
        val future = MediaController.Builder(ctx, token).buildAsync()
        future.addListener({
            runCatching {
                val mc = future.get()
                controller = mc
                mc.addListener(object : Player.Listener {
                    override fun onIsPlayingChanged(playing: Boolean) { isPlaying = playing }
                    override fun onPlaybackStateChanged(state: Int) {
                        if (state == Player.STATE_ENDED && mc.repeatMode != Player.REPEAT_MODE_ONE) MusicService.onNextTrack?.invoke()
                    }
                })
            }.onFailure { LiveAuditLog.log("SESSION", it.message ?: "Error MediaController") }
        }, MoreExecutors.directExecutor())
    }

    LaunchedEffect(sleepMinutesLeft) {
        if (sleepMinutesLeft > 0) {
            delay(60_000L)
            sleepMinutesLeft -= 1
            if (sleepMinutesLeft == 0) {
                controller?.pause()
                Toast.makeText(ctx, "Temporizador finalizado", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun playTrack(track: TrackItem, queue: List<TrackItem>? = null, isRetry: Boolean = false) {
        if (queue != null) activeQueue = queue
        if (!isRetry) retriedTrackId = null
        currentTrack = track
        MusicService.playFromService(track, activeQueue, audioOnly)
    }
    LaunchedEffect(Unit) {
        MusicService.onTrackChanged = { t -> currentTrack = t }
    }
    LaunchedEffect(activeQueue, currentTrack) {
        MusicService.onNextTrack = {
            val idx = activeQueue.indexOfFirst { it.id == currentTrack?.id }
            if (idx >= 0 && idx + 1 < activeQueue.size) playTrack(activeQueue[idx + 1])
            else if (activeQueue.isNotEmpty() && controller?.repeatMode == Player.REPEAT_MODE_ALL) playTrack(activeQueue[0])
        }
        MusicService.onPrevTrack = {
            val idx = activeQueue.indexOfFirst { it.id == currentTrack?.id }
            if (idx > 0) playTrack(activeQueue[idx - 1])
            else controller?.seekTo(0L)
        }
        MusicService.onPlaybackFailed = {
            val cur = currentTrack
            if (cur != null && cur.isYoutube && retriedTrackId != cur.id) {
                retriedTrackId = cur.id
                audioOnly = true
                playTrack(cur, isRetry = true)
            }
        }
    }
    LaunchedEffect(externalUri, controller) {
        if (externalUri != null && controller != null) {
            val name = externalUri.lastPathSegment?.substringAfterLast(47.toChar()) ?: "Audio Externo"
            val isVid = (ctx.contentResolver.getType(externalUri)?.startsWith("video/") == true) || name.lowercase().endsWith(".mp4")
            if (isVid) { audioOnly = false; showFullPlayer = true }
            playTrack(TrackItem("ext_" + externalUri.hashCode(), name, if (isVid) "Video MP4" else "Archivo Externo", externalUri.toString(), false, 0L, false, isVid))
            onConsumeUri()
        }
    }

    if (showFullPlayer) {
        FullPlayerSheet(
            track = currentTrack,
            player = controller,
            isPlaying = isPlaying,
            audioOnly = audioOnly,
            wifiOnly = wifiOnly,
            sleepMinutesLeft = sleepMinutesLeft,
            onToggleAudioOnly = {
                audioOnly = !audioOnly
                MusicService.setAudioOnlyMode(audioOnly)
                currentTrack?.let { if (it.isYoutube) playTrack(it) }
            },
            onToggleWifiOnly = { wifiOnly = !wifiOnly },
            onSetSleepTimer = { sleepMinutesLeft = it },
            onExportPlaylist = {
                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("PlayB_Backup", repo.exportPlaylistJson()))
                Toast.makeText(ctx, "Lista JSON copiada al portapapeles", Toast.LENGTH_SHORT).show()
            },
            isPipMode = isPipMode,
            onClose = { showFullPlayer = false },
            onEnterPip = { (ctx as? android.app.Activity)?.let { act -> val vs = controller?.videoSize; val r = if (vs != null && vs.width > 0 && vs.height > 0) { val ratio = vs.width.toFloat() / vs.height.toFloat(); when { ratio > 2.38f -> Rational(238, 100); ratio < 0.42f -> Rational(100, 238); else -> Rational(vs.width, vs.height) } } else Rational(16, 9); act.enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(r).build()) } }
        )
        return
    }

    Scaffold(
        containerColor = AmoledBlack,
        topBar = {
            Column(modifier = Modifier.background(AmoledBlack)) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("PlayB", color = AccentGreen, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (isLoading) {
                            CircularProgressIndicator(color = AccentGreen, modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(10.dp))
                        }
                        Surface(color = if (isBgOk) AccentGreen.copy(0.22f) else DarkSurface, shape = RoundedCornerShape(12.dp), border = BorderStroke(1.dp, if (isBgOk) AccentGreen else DarkBorder), modifier = Modifier.clickable { runCatching { ctx.startActivity(Intent(if (!isBgOk) Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS else Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}"))) }.onFailure { runCatching { ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } } }) { Text(if (isBgOk) "2do Plano ON" else "2do Plano OFF", color = if (isBgOk) AccentGreen else Color.LightGray, fontWeight = if (isBgOk) FontWeight.Bold else FontWeight.Normal, fontSize = 11.sp, modifier = Modifier.padding(9.dp, 4.dp)) }; Spacer(Modifier.width(6.dp)); Surface(color = DarkSurface, shape = RoundedCornerShape(12.dp), border = BorderStroke(1.dp, DarkBorder)) {
                            Text(
                                text = if (audioOnly) "AMOLED - Solo Audio" else "AMOLED - Video",
                                color = Color.LightGray,
                                fontSize = 11.sp,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                            )
                        }
                    }
                }
                LiveErrorAuditBanner()
            }
        },
        bottomBar = {
            Column(modifier = Modifier.background(AmoledBlack)) {
                if (currentTrack != null) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                            .clickable { showFullPlayer = true },
                        color = DarkSurface,
                        border = BorderStroke(1.dp, AccentGreen),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.GraphicEq, null, tint = AccentGreen)
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(currentTrack?.title ?: "", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(currentTrack?.artist ?: "", color = Color.Gray, fontSize = 11.sp, maxLines = 1)
                            }
                            IconButton(onClick = { if (isPlaying) controller?.pause() else controller?.play() }) {
                                Icon(if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, "Play", tint = AccentGreen)
                            }
                            IconButton(onClick = { controller?.seekToNext() }) {
                                Icon(Icons.Rounded.SkipNext, "Siguiente", tint = Color.White)
                            }
                        }
                    }
                }
                NavigationBar(containerColor = AmoledBlack) {
                    NavigationBarItem(selected = selectedTab == 0, onClick = { selectedTab = 0 }, icon = { Icon(Icons.Rounded.SdStorage, null) }, label = { Text("Tarjeta SD") })
                    NavigationBarItem(selected = selectedTab == 1, onClick = { selectedTab = 1 }, icon = { Icon(Icons.Rounded.OndemandVideo, null) }, label = { Text("YouTube") })
                    NavigationBarItem(selected = selectedTab == 2, onClick = { selectedTab = 2 }, icon = { Icon(Icons.Rounded.QueueMusic, null) }, label = { Text("Hibridas (${hybridPlaylist.size})") })
                NavigationBarItem(selected = selectedTab == 3, onClick = { selectedTab = 3 }, icon = { Icon(Icons.Rounded.VideoLibrary, null) }, label = { Text("Videos") })
                }
            }
        }
    ) { pad ->
        Column(modifier = Modifier.fillMaxSize().padding(pad)) {
            when (selectedTab) {
                0 -> {
                    Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("Canciones Locales (${localTracks.size})", color = Color.LightGray, fontSize = 13.sp)
                        TextButton(onClick = { scope.launch { localTracks = repo.scanLocalAudio() } }) {
                            Icon(Icons.Rounded.Refresh, null, tint = AccentGreen, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Escanear", color = AccentGreen, fontSize = 12.sp)
                        }
                    }
                    LazyColumn(modifier = Modifier.fillMaxSize()) {
                        items(localTracks) { t ->
                            TrackRowItem(
                                track = t,
                                isCurrent = currentTrack?.id == t.id,
                                onPlay = { playTrack(t, localTracks) },
                                onAddPlaylist = {
                                    hybridPlaylist = hybridPlaylist + t
                                    repo.saveHybridPlaylist(hybridPlaylist)
                                    Toast.makeText(ctx, "Agregada a lista hibrida", Toast.LENGTH_SHORT).show()
                                }
                            )
                        }
                    }
                }
                1 -> {
                    Row(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            placeholder = { Text("Buscar musica en YouTube...", color = Color.Gray) },
                            modifier = Modifier.weight(1f),
                            singleLine = true
                        )
                        Spacer(Modifier.width(8.dp))
                        FilledIconButton(
                            onClick = {
                                scope.launch {
                                    isLoading = true
                                    ytTracks = repo.searchYoutube(searchQuery)
                                    isLoading = false
                                }
                            },
                            colors = IconButtonDefaults.filledIconButtonColors(containerColor = AccentGreen)
                        ) {
                            Icon(Icons.Rounded.Search, "Buscar", tint = AmoledBlack)
                        }
                    }
                    LazyColumn(modifier = Modifier.fillMaxSize()) {
                        items(ytTracks) { t ->
                            TrackRowItem(
                                track = t,
                                isCurrent = currentTrack?.id == t.id,
                                onPlay = { playTrack(t, ytTracks) },
                                onAddPlaylist = {
                                    hybridPlaylist = hybridPlaylist + t
                                    repo.saveHybridPlaylist(hybridPlaylist)
                                    Toast.makeText(ctx, "Agregada a lista hibrida", Toast.LENGTH_SHORT).show()
                                },
                                onCache = {
                                    scope.launch {
                                        Toast.makeText(ctx, "Guardando audio en cache...", Toast.LENGTH_SHORT).show()
                                        val ok = repo.cacheYoutubeAudio(t)
                                        if (ok) {
                                            ytTracks = ytTracks.map { if (it.id == t.id) it.copy(isCached = true) else it }
                                            Toast.makeText(ctx, "Guardado offline", Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                }
                            )
                        }
                    }
                }
                3 -> {
                    LazyColumn(modifier = Modifier.fillMaxSize()) {
                        items(localVideos) { t -> TrackRowItem(track = t, isCurrent = currentTrack?.id == t.id, onPlay = { audioOnly = false; showFullPlayer = true; playTrack(t, localVideos) }, onAddPlaylist = { hybridPlaylist = hybridPlaylist + t; repo.saveHybridPlaylist(hybridPlaylist) }) }
                    }
                }
                2 -> {
                    LazyColumn(modifier = Modifier.fillMaxSize()) {
                        items(hybridPlaylist) { t ->
                            TrackRowItem(
                                track = t,
                                isCurrent = currentTrack?.id == t.id,
                                onPlay = { playTrack(t, hybridPlaylist) },
                                onAddPlaylist = {
                                    hybridPlaylist = hybridPlaylist.filterNot { it.id == t.id }
                                    repo.saveHybridPlaylist(hybridPlaylist)
                                    Toast.makeText(ctx, "Eliminada de la lista", Toast.LENGTH_SHORT).show()
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}
