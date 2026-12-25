package com.example.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.example.app.data.LiveAuditLog
import com.example.app.data.TrackItem
import com.example.app.service.MusicService

@Composable
fun LiveErrorAuditBanner() {
    val ctx = LocalContext.current
    if (LiveAuditLog.errors.isNotEmpty()) {
        Card(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
            colors = CardDefaults.cardColors(containerColor = Color(0xFF1F0A0A)),
            border = BorderStroke(1.dp, ErrorRed),
            shape = RoundedCornerShape(12.dp)
        ) {
            Column(modifier = Modifier.padding(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Auditor en Vivo (${LiveAuditLog.errors.size})", color = ErrorRed, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    Row {
                        TextButton(onClick = {
                            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("PlayBError", LiveAuditLog.buildFullReport(ctx)))
                            Toast.makeText(ctx, "Reporte copiado y guardado", Toast.LENGTH_SHORT).show()
                        }) {
                            Icon(Icons.Rounded.ContentCopy, null, tint = Color.White, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Copiar error", color = Color.White, fontSize = 12.sp)
                        }
                        IconButton(onClick = { LiveAuditLog.clear() }, modifier = Modifier.size(28.dp)) {
                            Icon(Icons.Rounded.Close, "Cerrar", tint = Color.Gray, modifier = Modifier.size(16.dp))
                        }
                    }
                }
                Text(
                    text = LiveAuditLog.errors.lastOrNull() ?: "",
                    color = Color.LightGray,
                    fontSize = 11.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
fun TrackRowItem(
    track: TrackItem,
    isCurrent: Boolean,
    onPlay: () -> Unit,
    onAddPlaylist: () -> Unit,
    onCache: (() -> Unit)? = null
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .clickable { onPlay() },
        color = if (isCurrent) Color(0xFF16291D) else DarkSurface,
        border = BorderStroke(1.dp, if (isCurrent) AccentGreen else DarkBorder),
        shape = RoundedCornerShape(14.dp)
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = if (track.isYoutube) Icons.Rounded.OndemandVideo else Icons.Rounded.SdStorage,
                contentDescription = null,
                tint = if (track.isYoutube) Color(0xFFFF5252) else AccentGreen,
                modifier = Modifier.size(24.dp)
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = track.title,
                    color = if (isCurrent) AccentGreen else Color.White,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = if (track.isCached) "${track.artist} - En Cache" else track.artist,
                    color = Color.Gray,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (track.isYoutube && onCache != null) {
                IconButton(onClick = onCache) {
                    Icon(
                        imageVector = if (track.isCached) Icons.Rounded.DownloadDone else Icons.Rounded.DownloadForOffline,
                        contentDescription = "Cache",
                        tint = if (track.isCached) AccentGreen else Color.Gray
                    )
                }
            }
            IconButton(onClick = onAddPlaylist) {
                Icon(Icons.Rounded.PlaylistAdd, contentDescription = "Agregar a lista", tint = Color.White)
            }
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
fun FullPlayerSheet(
    track: TrackItem?,
    player: Player?,
    isPlaying: Boolean,
    audioOnly: Boolean,
    wifiOnly: Boolean,
    sleepMinutesLeft: Int,
    onToggleAudioOnly: () -> Unit,
    onToggleWifiOnly: () -> Unit,
    onSetSleepTimer: (Int) -> Unit,
    onExportPlaylist: () -> Unit,
    onClose: () -> Unit,
    isPipMode: Boolean = false,
    onEnterPip: () -> Unit = {}
) {
    var showEqDialog by remember { mutableStateOf(false) }
    var showSleepDialog by remember { mutableStateOf(false) }
    var showYtLoginDialog by remember { mutableStateOf(false) }
    var ytLoggedIn by remember { mutableStateOf(com.example.app.data.YouTubeAuthHelper.hasSession()) }
    var progress by remember { mutableFloatStateOf(0f) }
    var showVideoControls by remember { mutableStateOf(false) }
    val isVideoMode = track?.isVideo == true
    val showOverlay = !isPipMode && (!isVideoMode || showVideoControls)
    val view = androidx.compose.ui.platform.LocalView.current
    DisposableEffect(isVideoMode, showVideoControls, isPipMode) { val w = (view.context as? android.app.Activity)?.window; val c = w?.let { androidx.core.view.WindowCompat.getInsetsController(it, view) }; if (isVideoMode && !showVideoControls && !isPipMode) c?.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars()) else c?.show(androidx.core.view.WindowInsetsCompat.Type.systemBars()); onDispose { c?.show(androidx.core.view.WindowInsetsCompat.Type.systemBars()) } }

    LaunchedEffect(player, isPlaying) {
        while (true) {
            if (player != null && player.duration > 0) {
                progress = (player.currentPosition.toFloat() / player.duration.toFloat()).coerceIn(0f, 1f)
            }
            kotlinx.coroutines.delay(500)
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(AmoledBlack).clickable { if (isVideoMode && !isPipMode) showVideoControls = !showVideoControls }) {
        if (isVideoMode && player != null) {
            AndroidView(
                factory = { ctx -> PlayerView(ctx).apply { this.player = player; useController = false; resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT } },
                update = { pv -> pv.player = player; pv.resizeMode = if (isPipMode) AspectRatioFrameLayout.RESIZE_MODE_FIT else AspectRatioFrameLayout.RESIZE_MODE_FIT },
                modifier = Modifier.fillMaxSize()
            )
        }
        if (showOverlay) {
            Column(
                modifier = Modifier.fillMaxSize().background(if (isVideoMode) Color(0x88000000) else AmoledBlack).padding(18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onClose) { Icon(Icons.Rounded.KeyboardArrowDown, "Minimizar", tint = Color.White) }
                    Surface(color = DarkSurface, shape = RoundedCornerShape(16.dp), border = BorderStroke(1.dp, DarkBorder)) {
                        Row(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(if (track?.isYoutube == true) Icons.Rounded.CloudQueue else Icons.Rounded.SdStorage, null, tint = AccentGreen, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (track?.isYoutube == true) "YouTube Stream" else "Tarjeta SD Local", color = Color.LightGray, fontSize = 12.sp)
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (isVideoMode || track?.isYoutube == true) {
                            IconButton(onClick = onEnterPip) { Icon(Icons.Rounded.PictureInPictureAlt, "PiP", tint = AccentGreen) }
                        }
                        IconButton(onClick = { showEqDialog = true }) { Icon(Icons.Rounded.Equalizer, "Ecualizador", tint = AccentGreen) }
                    }
                }
                if (!isVideoMode) {
                    Box(modifier = Modifier.fillMaxWidth().height(230.dp).clip(RoundedCornerShape(20.dp)).background(DarkSurface), contentAlignment = Alignment.Center) {
                        if (track?.isYoutube == true && !audioOnly && player != null) {
                            AndroidView(factory = { ctx -> PlayerView(ctx).apply { this.player = player; useController = false } }, modifier = Modifier.fillMaxSize())
                        } else {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(Icons.Rounded.Headphones, null, tint = AccentGreen, modifier = Modifier.size(84.dp))
                                Spacer(Modifier.height(8.dp))
                                Text("Modo Ultra Ahorro Activo", color = Color.Gray, fontSize = 12.sp)
                            }
                        }
                    }
                }
                if (track?.isYoutube == true) {
                    FilterChip(
                        selected = audioOnly, onClick = onToggleAudioOnly,
                        label = { Text(if (audioOnly) "Solo Audio (Pantalla Fria)" else "Video Activo (480p Ahorro)") },
                        leadingIcon = { Icon(if (audioOnly) Icons.Rounded.Headphones else Icons.Rounded.Videocam, null, modifier = Modifier.size(18.dp)) },
                        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = AccentGreen.copy(alpha = 0.2f), selectedLabelColor = AccentGreen, selectedLeadingIconColor = AccentGreen)
                    )
                }
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(track?.title ?: "Sin pista activa", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(track?.artist ?: "Selecciona una cancion", color = Color.Gray, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(8.dp))
                    Slider(value = progress, onValueChange = { v -> progress = v; if (player != null && player.duration > 0) player.seekTo((v * player.duration).toLong()) }, colors = SliderDefaults.colors(thumbColor = AccentGreen, activeTrackColor = AccentGreen, inactiveTrackColor = DarkSurface))
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { player?.let { it.shuffleModeEnabled = !it.shuffleModeEnabled } }) { Icon(Icons.Rounded.Shuffle, "Aleatorio", tint = if (player?.shuffleModeEnabled == true) AccentGreen else Color.Gray) }
                    IconButton(onClick = { player?.seekToPrevious() }, modifier = Modifier.size(48.dp)) { Icon(Icons.Rounded.SkipPrevious, "Anterior", tint = Color.White, modifier = Modifier.size(36.dp)) }
                    FilledIconButton(onClick = { if (isPlaying) player?.pause() else player?.play() }, modifier = Modifier.size(66.dp), shape = CircleShape, colors = IconButtonDefaults.filledIconButtonColors(containerColor = AccentGreen)) { Icon(if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, "Play/Pausa", tint = AmoledBlack, modifier = Modifier.size(38.dp)) }
                    IconButton(onClick = { player?.seekToNext() }, modifier = Modifier.size(48.dp)) { Icon(Icons.Rounded.SkipNext, "Siguiente", tint = Color.White, modifier = Modifier.size(36.dp)) }
                    IconButton(onClick = { player?.let { it.repeatMode = if (it.repeatMode == Player.REPEAT_MODE_ONE) Player.REPEAT_MODE_ALL else Player.REPEAT_MODE_ONE } }) { Icon(Icons.Rounded.RepeatOne, "Repetir", tint = if (player?.repeatMode == Player.REPEAT_MODE_ONE) AccentGreen else Color.Gray) }
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceAround) {
                    TextButton(onClick = { showSleepDialog = true }) { Icon(Icons.Rounded.Bedtime, null, tint = if (sleepMinutesLeft > 0) AccentGreen else Color.Gray); Spacer(Modifier.width(4.dp)); Text(if (sleepMinutesLeft > 0) "${sleepMinutesLeft}m" else "Timer", color = Color.LightGray, fontSize = 12.sp) }
                    TextButton(onClick = onToggleWifiOnly) { Icon(if (wifiOnly) Icons.Rounded.WifiLock else Icons.Rounded.Wifi, null, tint = if (wifiOnly) AccentGreen else Color.Gray); Spacer(Modifier.width(4.dp)); Text(if (wifiOnly) "Solo Wi-Fi" else "Red Libre", color = Color.LightGray, fontSize = 12.sp) }
                    TextButton(onClick = onExportPlaylist) { Icon(Icons.Rounded.SaveAlt, null, tint = Color.Gray); Spacer(Modifier.width(4.dp)); Text("Respaldar", color = Color.LightGray, fontSize = 12.sp) }
        TextButton(onClick = { showYtLoginDialog = true }) { Icon(Icons.Rounded.AccountCircle, null, tint = if (ytLoggedIn) AccentGreen else Color.Gray); Spacer(Modifier.width(4.dp)); Text(if (ytLoggedIn) "YT Activo" else "Cuenta YT", color = if (ytLoggedIn) AccentGreen else Color.LightGray, fontSize = 12.sp) }
                }
            }
        }
    }
    if (showYtLoginDialog) {
        AlertDialog(
            onDismissRequest = { ytLoggedIn = com.example.app.data.YouTubeAuthHelper.hasSession(); showYtLoginDialog = false },
            containerColor = DarkSurface,
            title = { Text("Cuenta YouTube (Anti-VPN)", color = Color.White) },
            text = {
                Column {
                    Text("Inicia sesion una vez para evitar bloqueos de IP en VPN.", color = Color.LightGray, fontSize = 12.sp)
                    Spacer(Modifier.height(8.dp))
                    AndroidView(factory = { ctx ->
                        android.webkit.WebView(ctx).apply {
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            android.webkit.CookieManager.getInstance().setAcceptCookie(true)
                            android.webkit.CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                            webViewClient = object : android.webkit.WebViewClient() { override fun onPageFinished(v: android.webkit.WebView?, u: String?) { android.webkit.CookieManager.getInstance().flush(); ytLoggedIn = com.example.app.data.YouTubeAuthHelper.hasSession() } }
                            loadUrl("https://youtube.com")
                        }
                    }, modifier = Modifier.fillMaxWidth().height(340.dp))
                }
            },
            dismissButton = { TextButton(onClick = { com.example.app.data.YouTubeAuthHelper.clearSession(); ytLoggedIn = false }) { Text("Cerrar sesion", color = ErrorRed) } },
            confirmButton = { TextButton(onClick = { android.webkit.CookieManager.getInstance().flush(); ytLoggedIn = com.example.app.data.YouTubeAuthHelper.hasSession(); showYtLoginDialog = false }) { Text("Listo", color = AccentGreen) } }
        )
    }
    if (showSleepDialog) {
        AlertDialog(
            onDismissRequest = { showSleepDialog = false },
            containerColor = DarkSurface,
            title = { Text("Temporizador de Apagado", color = Color.White) },
            text = {
                Column {
                    listOf(0 to "Desactivar", 15 to "15 minutos", 30 to "30 minutos", 60 to "60 minutos").forEach { (mins, label) ->
                        TextButton(onClick = { onSetSleepTimer(mins); showSleepDialog = false }, modifier = Modifier.fillMaxWidth()) {
                            Text(label, color = AccentGreen)
                        }
                    }
                }
            },
            confirmButton = {}
        )
    }

    if (showEqDialog) {
        val eq = MusicService.equalizer
        AlertDialog(
            onDismissRequest = { showEqDialog = false },
            containerColor = DarkSurface,
            title = { Text("Ecualizador Hardware", color = Color.White) },
            text = {
                if (eq == null) {
                    Text("Reproduce una pista primero para activar el chip de audio.", color = Color.Gray)
                } else {
                    val bands = eq.numberOfBands.toInt()
                    val minLvl = eq.bandLevelRange[0].toFloat()
                    val maxLvl = eq.bandLevelRange[1].toFloat()
                    Column {
                        for (b in 0 until bands) {
                            val freqHz = eq.getCenterFreq(b.toShort()) / 1000
                            var lvl by remember { mutableFloatStateOf(eq.getBandLevel(b.toShort()).toFloat()) }
                            Text("${freqHz} Hz", color = Color.LightGray, fontSize = 12.sp)
                            Slider(
                                value = lvl,
                                valueRange = minLvl..maxLvl,
                                onValueChange = {
                                    lvl = it
                                    runCatching { eq.setBandLevel(b.toShort(), it.toInt().toShort()) }
                                }
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showEqDialog = false }) { Text("Listo", color = AccentGreen) }
            }
        )
    }
}
