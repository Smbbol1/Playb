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
    val isCached: Boolean = false
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("title", title)
        put("artist", artist)
        put("uriOrUrl", uriOrUrl)
        put("isYoutube", isYoutube)
        put("durationMs", durationMs)
    }

    companion object {
        fun fromJson(obj: JSONObject): TrackItem = TrackItem(
            id = obj.optString("id"),
            title = obj.optString("title", "Sin titulo"),
            artist = obj.optString("artist", "Desconocido"),
            uriOrUrl = obj.optString("uriOrUrl"),
            isYoutube = obj.optBoolean("isYoutube", false),
            durationMs = obj.optLong("durationMs", 0L)
        )
    }
}

object LiveAuditLog {
    val errors = mutableStateListOf<String>()

    fun log(tag: String, msg: String, throwable: Throwable? = null) {
        val ts = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        val trace = throwable?.stackTraceToString()?.lines()?.take(4)?.joinToString(" | ") ?: ""
        val entry = "[$ts][$tag] $msg" + if (trace.isNotEmpty()) "\n  -> $trace" else ""
        if (errors.size > 30) errors.removeAt(0)
        errors.add(entry)
    }

    fun buildFullReport(): String {
        val rt = Runtime.getRuntime()
        val usedMb = (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024)
        val header = buildString {
            appendLine("=== INFORME AUDITOR PLAYB v1.0 ===")
            appendLine("Dispositivo: ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("Android SDK: ${Build.VERSION.SDK_INT} (${Build.VERSION.RELEASE})")
            appendLine("RAM App Usada: ${usedMb} MB")
            appendLine("Total Eventos: ${errors.size}")
            appendLine("----------------------------------")
        }
        val body = if (errors.isEmpty()) "Sin errores registrados en esta sesion." else errors.joinToString("\n\n")
        return header + body
    }

    fun clear() = errors.clear()
}
