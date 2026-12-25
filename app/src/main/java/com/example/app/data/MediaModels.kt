package com.example.app.data

import android.os.Build
import androidx.compose.runtime.mutableStateListOf
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class TrackItem(
    val id: String,
    val title: String,
    val artist: String,
    val uriOrUrl: String,
    val isYoutube: Boolean,
    val durationMs: Long = 0L,
    val isCached: Boolean = false,
    val isVideo: Boolean = false
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("title", title)
        put("artist", artist)
        put("uriOrUrl", uriOrUrl)
        put("isYoutube", isYoutube)
        put("durationMs", durationMs)
        put("isVideo", isVideo)
    }

    companion object {
        fun fromJson(obj: JSONObject): TrackItem = TrackItem(
            id = obj.optString("id"),
            title = obj.optString("title", "Sin titulo"),
            artist = obj.optString("artist", "Desconocido"),
            uriOrUrl = obj.optString("uriOrUrl"),
            isYoutube = obj.optBoolean("isYoutube", false),
            durationMs = obj.optLong("durationMs", 0L),
            isVideo = obj.optBoolean("isVideo", false)
        )
    }
}

object LiveAuditLog {
    val errors = mutableStateListOf<String>()

    fun log(tag: String, msg: String, throwable: Throwable? = null, extra: Map<String, String> = emptyMap()) {
        val ts = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        val sb = StringBuilder("[$ts][$tag] $msg")
        if (extra.isNotEmpty()) {
            extra.forEach { (k, v) -> sb.append("\n  * $k: $v") }
        }
        var cur = throwable
        var depth = 0
        while (cur != null && depth < 4) {
            val st = cur.stackTrace.firstOrNull { it.className.startsWith("com.example") || it.className.contains("newpipe") || it.className.contains("media3") } ?: cur.stackTrace.firstOrNull()
            sb.append("\n  -> Causa[$depth]: ${cur.javaClass.simpleName}: ${cur.message} (${st?.fileName}:${st?.lineNumber})")
            cur = cur.cause
            depth++
        }
        if (errors.size > 50) errors.removeAt(0)
        errors.add(sb.toString())
    }

    fun buildFullReport(ctx: android.content.Context? = null): String {
        val rt = Runtime.getRuntime()
        val usedMb = (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024)
        val maxMb = rt.maxMemory() / (1024 * 1024)
        val freeDiskMb = ctx?.filesDir?.usableSpace?.div(1024 * 1024) ?: -1L
        val header = buildString {
            appendLine("=== INFORME AUDITOR PROFUNDO PLAYB v2.0 ===")
            appendLine("Dispositivo: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.SUPPORTED_ABIS.joinToString()})")
            appendLine("Android SDK: ${Build.VERSION.SDK_INT} (${Build.VERSION.RELEASE})")
            appendLine("RAM App: ${usedMb}MB / ${maxMb}MB | Disco Libre: ${freeDiskMb}MB")
            appendLine("Total Eventos: ${errors.size}")
            appendLine("------------------------------------------")
        }
        val body = if (errors.isEmpty()) "Sin errores registrados en esta sesion." else errors.joinToString("\n\n")
        val full = header + body
        if (ctx != null) {
            runCatching {
                val f = java.io.File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "PlayB_Auditor_Reporte.txt")
                f.writeText(full, Charsets.UTF_8)
            }
        }
        return full
    }

    fun clear() = errors.clear()
}
