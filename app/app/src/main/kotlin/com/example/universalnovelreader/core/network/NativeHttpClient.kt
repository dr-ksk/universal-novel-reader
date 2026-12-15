package com.example.universalnovelreader.core.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

class HttpStatusException(
    val statusCode: Int,
    val url: String
) : IOException("HTTP error code: $statusCode for URL: $url") {
    fun isRateLimitOrOverloaded(): Boolean {
        return statusCode == 429 || statusCode == 502 || statusCode == 503 || statusCode == 504
    }
}

data class ConditionalHtmlResponse(
    val statusCode: Int,
    val notModified: Boolean,
    val body: String? = null,
    val etag: String? = null,
    val lastModified: String? = null
)

data class RawHttpResponse(
    val statusCode: Int,
    val ok: Boolean,
    val body: String
)

class NativeHttpClient(
    private val cookieProvider: ((String) -> String?)? = null
) {

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    suspend fun getHtml(url: String, customHeaders: Map<String, String> = emptyMap()): String {
        val res = getHtmlConditional(url = url, customHeaders = customHeaders)
        return res.body ?: ""
    }

    /**
     * ステータスコードを含めて生レスポンスを返す（JS の fetch() 互換用。4xx/5xx でも例外にしない）。
     */
    suspend fun getRawResponse(
        url: String,
        customHeaders: Map<String, String> = emptyMap()
    ): RawHttpResponse = withContext(Dispatchers.IO) {
        val requestBuilder = Request.Builder().url(url)
        val defaultHeaders = mutableMapOf(
            "User-Agent" to "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36",
            "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
            "Accept-Language" to "ja,en-US;q=0.9,en;q=0.8"
        )
        defaultHeaders.putAll(customHeaders)
        val hasExplicitCookie = defaultHeaders.keys.any { it.equals("Cookie", ignoreCase = true) }
        if (!hasExplicitCookie) {
            val savedCookie = runCatching { cookieProvider?.invoke(url) }.getOrNull()
            if (!savedCookie.isNullOrBlank()) {
                defaultHeaders["Cookie"] = savedCookie
            }
        }
        val headersBuilder = Headers.Builder()
        for ((k, v) in defaultHeaders) {
            headersBuilder.add(k, v)
        }
        requestBuilder.headers(headersBuilder.build())
        client.newCall(requestBuilder.build()).execute().use { response ->
            RawHttpResponse(
                statusCode = response.code,
                ok = response.isSuccessful,
                body = response.body?.string() ?: ""
            )
        }
    }

    /**
     * HTTP 条件付きリクエスト (If-None-Match / If-Modified-Since) 対応の HTML 取得。
     * 304 Not Modified が返った場合は本文転送・パースを省略できる。
     */
    suspend fun getHtmlConditional(
        url: String,
        customHeaders: Map<String, String> = emptyMap(),
        etag: String? = null,
        lastModified: String? = null
    ): ConditionalHtmlResponse = withContext(Dispatchers.IO) {
        val requestBuilder = Request.Builder().url(url)

        // デフォルトヘッダー
        val defaultHeaders = mutableMapOf(
            "User-Agent" to "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36",
            "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
            "Accept-Language" to "ja,en-US;q=0.9,en;q=0.8"
        )
        // カスタムヘッダー（Cookieやサイト別UA）を上書き・合成
        defaultHeaders.putAll(customHeaders)
        val hasExplicitCookie = defaultHeaders.keys.any { it.equals("Cookie", ignoreCase = true) }
        if (!hasExplicitCookie) {
            val savedCookie = runCatching { cookieProvider?.invoke(url) }.getOrNull()
            if (!savedCookie.isNullOrBlank()) {
                defaultHeaders["Cookie"] = savedCookie
            }
        }
        if (!etag.isNullOrBlank()) {
            defaultHeaders["If-None-Match"] = etag
        }
        if (!lastModified.isNullOrBlank()) {
            defaultHeaders["If-Modified-Since"] = lastModified
        }

        val headersBuilder = Headers.Builder()
        for ((k, v) in defaultHeaders) {
            headersBuilder.add(k, v)
        }
        requestBuilder.headers(headersBuilder.build())

        client.newCall(requestBuilder.build()).execute().use { response ->
            val respEtag = response.header("ETag")?.takeIf { it.isNotBlank() }
            val respLastModified = response.header("Last-Modified")?.takeIf { it.isNotBlank() }
            if (response.code == 304) {
                return@withContext ConditionalHtmlResponse(
                    statusCode = 304,
                    notModified = true,
                    body = null,
                    etag = respEtag ?: etag,
                    lastModified = respLastModified ?: lastModified
                )
            }
            if (!response.isSuccessful) {
                throw HttpStatusException(response.code, url)
            }
            ConditionalHtmlResponse(
                statusCode = response.code,
                notModified = false,
                body = response.body?.string() ?: "",
                etag = respEtag,
                lastModified = respLastModified
            )
        }
    }

    suspend fun getBytes(url: String, customHeaders: Map<String, String> = emptyMap()): ByteArray = withContext(Dispatchers.IO) {
        val requestBuilder = Request.Builder().url(url)
        for ((k, v) in customHeaders) {
            requestBuilder.addHeader(k, v)
        }
        client.newCall(requestBuilder.build()).execute().use { response ->
            if (!response.isSuccessful) {
                throw HttpStatusException(response.code, url)
            }
            response.body?.bytes() ?: ByteArray(0)
        }
    }
}

