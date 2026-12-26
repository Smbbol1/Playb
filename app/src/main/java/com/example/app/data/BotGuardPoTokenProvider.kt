package com.example.app.data
import android.content.Context
import android.os.*
import android.webkit.*
import org.schabi.newpipe.extractor.services.youtube.*
import java.util.concurrent.*

class BotGuardPoTokenProvider(private val context: Context) : PoTokenProvider {
    companion object { @Volatile private var cached: PoTokenResult? = null; @Volatile private var cachedAt = 0L; @Volatile var lastVisitorData: String? = null; @Volatile var lastPoToken: String? = null }
    override fun getWebClientPoToken(v: String) = resolvePoToken(v)
    private fun resolvePoToken(videoId: String): PoTokenResult? {
        val now = System.currentTimeMillis(); cached?.let { if (now - cachedAt < 1800000L) return it }
        val latch = CountDownLatch(1); var pot = ""; var vData = ""
        Handler(Looper.getMainLooper()).post {
            runCatching {
                val wv = WebView(context)
                wv.settings.javaScriptEnabled = true; wv.settings.domStorageEnabled = true; wv.settings.mediaPlaybackRequiresUserGesture = false
                CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true)
                YouTubeAuthHelper.primeConsentCookies()
                wv.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(v: WebView?, u: String?) { v?.evaluateJavascript("window.ytcfg&&ytcfg.get?ytcfg.get('VISITOR_DATA'):''") { r -> val c = r?.trim('"') ?: ""; if (c.length > 8 && c != "null") vData = c } }
                    override fun shouldInterceptRequest(v: WebView?, req: WebResourceRequest?): WebResourceResponse? {
                        val u = req?.url?.toString() ?: return null
                        if (pot.isBlank() && u.contains("pot=")) { val pv = Regex("[?&]pot=([^&]+)").find(u)?.groupValues?.getOrNull(1) ?: ""; if (pv.length > 12) { pot = java.net.URLDecoder.decode(pv, "UTF-8"); Handler(Looper.getMainLooper()).post { runCatching { wv.stopLoading(); wv.destroy() } }; latch.countDown() } }
                        return super.shouldInterceptRequest(v, req)
                    }
                }
                wv.loadUrl("https://youtube.com" + "/embed/" + videoId + "?autoplay=1&playsinline=1")
            }.onFailure { latch.countDown() }
        }
        latch.await(20, TimeUnit.SECONDS)
        return if (pot.isNotBlank() && vData.isNotBlank()) PoTokenResult(vData, pot, null).also { cached = it; cachedAt = now; lastVisitorData = vData; lastPoToken = pot } else null
    }
}
