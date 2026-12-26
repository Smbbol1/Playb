package com.example.app.data

import android.webkit.CookieManager
import java.security.MessageDigest

object YouTubeAuthHelper {
    private const val YT_URL = "https://www.youtube.com"
    fun getCookieString(): String = runCatching { CookieManager.getInstance().getCookie(YT_URL) ?: "" }.getOrDefault("")
    fun hasSession(): Boolean {
        val c = getCookieString()
        return c.contains("SAPISID=") || c.contains("__Secure-3PAPISID=") || c.contains("LOGIN_INFO=")
    }
    fun clearSession() {
        runCatching {
            val cm = CookieManager.getInstance()
            cm.removeAllCookies(null)
            cm.flush()
        }
    }
    fun getSapisidAuthHeader(): String? {
        val cookies = getCookieString()
        val sapisid = cookies.split(";").map { it.trim() }.firstOrNull { it.startsWith("SAPISID=") || it.startsWith("__Secure-3PAPISID=") }?.substringAfter("=") ?: return null
        val ts = System.currentTimeMillis() / 1000L
        val raw = "$ts $sapisid $YT_URL"
        val hash = MessageDigest.getInstance("SHA-1").digest(raw.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        return "SAPISIDHASH ${ts}_${hash}"
    }


 fun primeConsentCookies() {
 runCatching {
 val cm = CookieManager.getInstance()
 cm.setCookie(YT_URL, "SOCS=CAI; path=/; domain=.youtube.com")
 cm.setCookie(YT_URL, "CONSENT=YES+cb.20210328-17-p0.en+FX+144")
 }
 }
}
