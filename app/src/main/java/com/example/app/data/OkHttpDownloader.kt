package com.example.app.data

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request as NpRequest
import org.schabi.newpipe.extractor.downloader.Response as NpResponse
import java.util.concurrent.TimeUnit

class OkHttpDownloader : Downloader() {
    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .followRedirects(true)
        .retryOnConnectionFailure(true)
        .build()

    override fun execute(request: NpRequest): NpResponse {
        val builder = Request.Builder().url(request.url())
        val hasUa = request.headers().keys.any { it.equals("User-Agent", true) }
        val ytCookie = YouTubeAuthHelper.getCookieString()
        if (!request.headers().keys.any { it.equals("Cookie", true) }) {
            builder.header("Cookie", if (ytCookie.isNotBlank()) ytCookie else "SOCS=CAI; CONSENT=YES+")
        }
        YouTubeAuthHelper.getSapisidAuthHeader()?.let { auth ->
            builder.header("Authorization", auth)
            builder.header("Origin", "https://www.youtube.com")
            builder.header("X-Origin", "https://www.youtube.com")
        }
        if (!hasUa) {
            builder.header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36")
        }
        request.headers().forEach { (k, vals) ->
            vals.forEach { v -> builder.addHeader(k, v) }
        }

        val body = request.dataToSend()?.toRequestBody(null)
        when (request.httpMethod()) {
            "POST" -> builder.post(body ?: ByteArray(0).toRequestBody(null))
            "HEAD" -> builder.head()
            else -> builder.get()
        }

        val resp = client.newCall(builder.build()).execute()
        val respBody = resp.body?.string() ?: ""
        return NpResponse(resp.code, resp.message, resp.headers.toMultimap(), respBody, resp.request.url.toString())
    }
}
