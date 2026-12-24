package com.example.app.data

import androidx.compose.runtime.mutableStateListOf
import org.json.JSONArray
import org.json.JSONObject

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
    fun log(tag: String, msg: String) {
        val entry = "[$tag] $msg"
        if (errors.size > 25) errors.removeAt(0)
        errors.add(entry)
    }
    fun dumpAll(): String = errors.joinToString("\n")
    fun clear() = errors.clear()
}
