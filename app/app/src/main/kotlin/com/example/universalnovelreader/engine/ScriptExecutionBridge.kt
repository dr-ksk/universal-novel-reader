package com.example.universalnovelreader.engine

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import com.example.universalnovelreader.core.network.NativeHttpClient
import com.example.universalnovelreader.core.parser.EpisodeLockedException
import com.example.universalnovelreader.data.db.NovelRepository
import com.example.universalnovelreader.data.storage.CacheManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import kotlin.coroutines.resume

class ScriptExecutionBridge(
    private val context: Context,
    private val repository: NovelRepository,
    private val cacheManager: CacheManager,
    private val httpClient: NativeHttpClient
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val mainHandler = Handler(Looper.getMainLooper())

    /**
     * 使い回し可能な about:blank ヘッドレス WebView ホルダー。
     * 多作品の一括チェックで WebView を毎回生成・破棄すると Chromium レンダラー詰まりや
     * ConnectivityService コールバック過多で停止するため、1つの WebView を安全に再利用する。
     */
    private inner class ReusableBlankWebView {
        private var webView: WebView? = null
        private var ready: Boolean = false
        var onIndexSaved: ((String, Boolean) -> Unit)? = null
        var onError: ((String) -> Unit)? = null

        @SuppressLint("SetJavaScriptEnabled")
        suspend fun ensureReady(): WebView = withContext(Dispatchers.Main) {
            val existing = webView
            if (existing != null && ready) {
                return@withContext existing
            }
            destroy()
            suspendCancellableCoroutine { cont ->
                val wv = WebView(context)
                runCatching {
                    val cm = CookieManager.getInstance()
                    cm.setAcceptCookie(true)
                    cm.setAcceptThirdPartyCookies(wv, true)
                }
                wv.settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    loadsImagesAutomatically = false
                    blockNetworkImage = true
                }
                val bridge = AppBridge(
                    repository = repository,
                    cacheManager = cacheManager,
                    httpClient = httpClient,
                    scope = scope,
                    onIndexSaved = { url, notMod -> onIndexSaved?.invoke(url, notMod) },
                    onError = { err -> onError?.invoke(err) },
                    onHttpGetAsyncResult = { reqId, body ->
                        mainHandler.post {
                            if (webView !== wv) return@post
                            try {
                                wv.evaluateJavascript(
                                    "window.__unrResolveHttp(${JSONObject.quote(reqId)}, ${JSONObject.quote(body)});",
                                    null
                                )
                            } catch (e: Exception) {
                                android.util.Log.w("HeadlessJS", "httpGetAsync callback skipped: ${e.message}")
                            }
                        }
                    }
                )
                wv.addJavascriptInterface(bridge, "AppBridge")
                wv.webChromeClient = consoleLoggerClient()
                wv.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView?, url: String?) {
                        super.onPageFinished(view, url)
                        if (!ready && webView === wv) {
                            ready = true
                            if (cont.isActive) cont.resume(wv)
                        }
                    }

                    override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                        android.util.Log.w("HeadlessJS", "Reusable WebView render process gone; resetting")
                        val errCb = onError
                        destroy()
                        errCb?.invoke("WebView renderer restarted")
                        return true
                    }
                }
                webView = wv
                wv.loadUrl("about:blank")
            }
        }

        fun resetCallbacks() {
            onIndexSaved = null
            onError = null
        }

        fun destroy() {
            val old = webView
            webView = null
            ready = false
            resetCallbacks()
            if (old != null) {
                mainHandler.post {
                    try {
                        old.destroy()
                    } catch (_: Exception) {
                    }
                }
            }
        }
    }

    private val quickJsEngine = QuickJsScriptEngine(repository, cacheManager, httpClient)
    private val fastIndexMutex = Mutex()
    private val fastIndexWebView = ReusableBlankWebView()

    private val asyncHelperJs = """
        window.__unrHttpCbs = window.__unrHttpCbs || {};
        window.__unrResolveHttp = function(id, body) {
            var cb = window.__unrHttpCbs[id];
            if (cb) {
                delete window.__unrHttpCbs[id];
                cb(body);
            }
        };
        window.AppBridgeAsync = {
            httpGet: function(url, headersObj) {
                return new Promise(function(resolve) {
                    var id = 'r_' + Date.now() + '_' + Math.random().toString(36).slice(2);
                    window.__unrHttpCbs[id] = resolve;
                    var headersStr = headersObj ? (typeof headersObj === 'string' ? headersObj : JSON.stringify(headersObj)) : '';
                    window.AppBridge.httpGetAsync(id, url, headersStr);
                });
            },
            sleep: function(ms) {
                return new Promise(function(resolve) { setTimeout(resolve, ms); });
            }
        };
    """.trimIndent()

    fun supportsBatchPrecheck(scriptContent: String): Boolean {
        return ScriptEngineRouting.supportsBatchPrecheck(scriptContent)
    }

    suspend fun executeBatchPrecheck(
        urls: List<String>,
        scriptContent: String
    ): Result<List<String>> {
        return quickJsEngine.executeBatchPrecheck(urls, scriptContent)
    }

    /**
     * 目次（小説トップ）ページを解析する（parseIndex または高速 checkIndexFast を実行）。
     * デフォルトは WebView を使わない QuickJS＋ネイティブJsoup エンジンで高速実行し、
     * ブラウザ実レンダリング／WebView Cookie が必要な定義のみ WebView へフォールバックする。
     * @param isBatchSync true = 本棚一括更新・定期更新（軽量チェック優先）、false = 1作品の手動更新・新規登録
     * @return Result<Boolean> (true = 変更なしスキップ / false = 目次更新あり)
     */
    suspend fun executeIndexScript(
        url: String,
        scriptContent: String,
        isBatchSync: Boolean = false
    ): Result<Boolean> {
        if (!ScriptEngineRouting.shouldUseWebViewForIndex(scriptContent)) {
            return quickJsEngine.executeIndexScript(url, scriptContent, isBatchSync)
        }
        val useFastCheck = scriptContent.contains("checkIndexFast")
        return if (useFastCheck) {
            executeFastIndexReusable(url, scriptContent, isBatchSync)
        } else {
            executeFullIndexOneShot(url, scriptContent, isBatchSync)
        }
    }

    /**
     * checkIndexFast 対応スクリプトを、使い回し WebView 上で安全・高速に実行する
     */
    private suspend fun executeFastIndexReusable(
        url: String,
        scriptContent: String,
        isBatchSync: Boolean
    ): Result<Boolean> = fastIndexMutex.withLock {
        val timeoutMs = if (isBatchSync) BATCH_INDEX_TIMEOUT_MS else SINGLE_INDEX_TIMEOUT_MS
        val result = withTimeoutOrNull(timeoutMs) {
            withContext(Dispatchers.Main) {
                val wv = fastIndexWebView.ensureReady()
                suspendCancellableCoroutine<Result<Boolean>> { continuation ->
                    fastIndexWebView.onIndexSaved = { _, wasNotModified ->
                        fastIndexWebView.resetCallbacks()
                        if (continuation.isActive) {
                            continuation.resume(Result.success(wasNotModified))
                        }
                    }
                    fastIndexWebView.onError = { err ->
                        fastIndexWebView.resetCallbacks()
                        if (continuation.isActive) {
                            continuation.resume(Result.failure(Exception(err)))
                        }
                    }
                    continuation.invokeOnCancellation {
                        fastIndexWebView.resetCallbacks()
                    }

                    val targetUrlJs = JSONObject.quote(url)
                    val batchFlagJs = if (isBatchSync) "true" else "false"
                    val jsCode = """
                        (async function() {
                            try {
                                $asyncHelperJs
                                $scriptContent
                                if (typeof SiteAdapter !== 'undefined' && typeof SiteAdapter.checkIndexFast === 'function') {
                                    await SiteAdapter.checkIndexFast($targetUrlJs, $batchFlagJs);
                                } else if (typeof SiteAdapter !== 'undefined' && SiteAdapter.parseIndex) {
                                    var fetchedHtml = await window.AppBridgeAsync.httpGet($targetUrlJs);
                                    await SiteAdapter.parseIndex(fetchedHtml, $targetUrlJs, $batchFlagJs);
                                } else {
                                    window.AppBridge.reportScriptError("SiteAdapter.checkIndexFast / parseIndex が見つかりません");
                                }
                            } catch(e) {
                                console.error("checkIndexFast error: " + e.message);
                                window.AppBridge.reportScriptError("checkIndexFast error: " + (e && e.message ? e.message : String(e)));
                            }
                        })();
                    """.trimIndent()
                    wv.evaluateJavascript(jsCode, null)
                }
            }
        }
        if (result == null) {
            android.util.Log.w("HeadlessJS", "executeFastIndexReusable timed out for $url; resetting WebView")
            fastIndexWebView.destroy()
            Result.failure(Exception("目次チェックがタイムアウトしました"))
        } else {
            result
        }
    }

    /**
     * 従来型の parseIndex（ページ実ロードが必要なJS定義）を 1 回限り WebView で実行
     */
    private suspend fun executeFullIndexOneShot(
        url: String,
        scriptContent: String,
        isBatchSync: Boolean
    ): Result<Boolean> {
        var activeWebView: WebView? = null
        fun cleanup() {
            val target = activeWebView
            activeWebView = null
            if (target != null) {
                mainHandler.post {
                    try {
                        target.destroy()
                    } catch (_: Exception) {
                    }
                }
            }
        }

        val timeoutMs = if (isBatchSync) BATCH_FULL_INDEX_TIMEOUT_MS else SINGLE_INDEX_TIMEOUT_MS
        val result = withTimeoutOrNull(timeoutMs) {
            withContext(Dispatchers.Main) {
                suspendCancellableCoroutine<Result<Boolean>> { continuation ->
                    createOneShotHeadlessWebView(
                        onIndexSaved = { _, wasNotModified ->
                            if (continuation.isActive) {
                                continuation.resume(Result.success(wasNotModified))
                                cleanup()
                            }
                        },
                        onError = { err ->
                            if (continuation.isActive) {
                                continuation.resume(Result.failure(Exception(err)))
                                cleanup()
                            }
                        }
                    ) { wv ->
                        activeWebView = wv
                        var executed = false
                        wv.webViewClient = object : WebViewClient() {
                            override fun onPageFinished(view: WebView?, loadedUrl: String?) {
                                super.onPageFinished(view, loadedUrl)
                                if (executed) return
                                executed = true
                                val targetUrlJs = JSONObject.quote(url)
                                val batchFlagJs = if (isBatchSync) "true" else "false"
                                val jsCode = """
                                    (async function() {
                                        try {
                                            $asyncHelperJs
                                            $scriptContent
                                            if (typeof SiteAdapter !== 'undefined' && SiteAdapter.parseIndex) {
                                                await SiteAdapter.parseIndex(document.documentElement.outerHTML, $targetUrlJs, $batchFlagJs);
                                            } else {
                                                window.AppBridge.reportScriptError("SiteAdapter.parseIndex が見つかりません");
                                            }
                                        } catch(e) {
                                            console.error("parseIndex error: " + e.message);
                                            window.AppBridge.reportScriptError("parseIndex error: " + (e && e.message ? e.message : String(e)));
                                        }
                                    })();
                                """.trimIndent()
                                view?.evaluateJavascript(jsCode, null)
                            }

                            override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                                if (continuation.isActive) {
                                    continuation.resume(Result.failure(Exception("WebView renderer exited")))
                                }
                                cleanup()
                                return true
                            }
                        }
                        wv.loadUrl(url)
                    }
                }
            }
        }
        return if (result == null) {
            cleanup()
            Result.failure(Exception("目次取得がタイムアウトしました"))
        } else {
            result
        }
    }

    /**
     * 各話本文ページを解析してキャッシュ保存させる。
     * デフォルトは QuickJS＋ネイティブJsoup（WebView 不要・高速）で実行し、
     * ブラウザ実レンダリングが必要な定義のみ WebView へフォールバックする。
     */
    suspend fun executeEpisodeScript(episodeUrl: String, scriptContent: String): Result<Unit> {
        if (!ScriptEngineRouting.shouldUseWebViewForEpisode(scriptContent)) {
            return quickJsEngine.executeEpisodeScript(episodeUrl, scriptContent)
        }
        var activeWebView: WebView? = null
        fun cleanup() {
            val target = activeWebView
            activeWebView = null
            if (target != null) {
                mainHandler.post {
                    try {
                        target.destroy()
                    } catch (_: Exception) {
                    }
                }
            }
        }

        val result = withTimeoutOrNull(EPISODE_TIMEOUT_MS) {
            withContext(Dispatchers.Main) {
                suspendCancellableCoroutine<Result<Unit>> { continuation ->
                    createOneShotHeadlessWebView(
                        onEpisodeSaved = { _ ->
                            if (continuation.isActive) {
                                continuation.resume(Result.success(Unit))
                                cleanup()
                            }
                        },
                        onEpisodeLocked = { lockedUrl, reason ->
                            if (continuation.isActive) {
                                continuation.resume(Result.failure(EpisodeLockedException(reason, lockedUrl)))
                                cleanup()
                            }
                        },
                        onError = { err ->
                            if (continuation.isActive) {
                                continuation.resume(Result.failure(Exception(err)))
                                cleanup()
                            }
                        }
                    ) { wv ->
                        activeWebView = wv
                        var executed = false
                        wv.webViewClient = object : WebViewClient() {
                            override fun onPageFinished(view: WebView?, loadedUrl: String?) {
                                super.onPageFinished(view, loadedUrl)
                                if (executed) return
                                executed = true
                                val targetEpUrlJs = JSONObject.quote(episodeUrl)
                                val jsCode = """
                                    (async function() {
                                        try {
                                            $asyncHelperJs
                                            $scriptContent
                                            if (typeof SiteAdapter !== 'undefined' && SiteAdapter.parseEpisode) {
                                                await SiteAdapter.parseEpisode(document.documentElement.outerHTML, $targetEpUrlJs);
                                            } else {
                                                window.AppBridge.reportScriptError("SiteAdapter.parseEpisode が見つかりません");
                                            }
                                        } catch(e) {
                                            console.error("parseEpisode error: " + e.message);
                                            window.AppBridge.reportScriptError("parseEpisode error: " + (e && e.message ? e.message : String(e)));
                                        }
                                    })();
                                """.trimIndent()
                                view?.evaluateJavascript(jsCode, null)
                            }

                            override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                                if (continuation.isActive) {
                                    continuation.resume(Result.failure(Exception("WebView renderer exited")))
                                }
                                cleanup()
                                return true
                            }
                        }
                        wv.loadUrl(episodeUrl)
                    }
                }
            }
        }
        return if (result == null) {
            cleanup()
            Result.failure(Exception("本文取得がタイムアウトしました"))
        } else {
            result
        }
    }

    private fun consoleLoggerClient(): WebChromeClient = object : WebChromeClient() {
        override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
            consoleMessage?.let {
                android.util.Log.d("HeadlessJS", "[${it.messageLevel()}] ${it.message()} (${it.sourceId()}:${it.lineNumber()})")
            }
            return super.onConsoleMessage(consoleMessage)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createOneShotHeadlessWebView(
        onIndexSaved: ((String, Boolean) -> Unit)? = null,
        onEpisodeSaved: ((String) -> Unit)? = null,
        onEpisodeLocked: ((String, String) -> Unit)? = null,
        onError: ((String) -> Unit)? = null,
        onReady: (WebView) -> Unit
    ) {
        val webView = WebView(context)
        runCatching {
            val cm = CookieManager.getInstance()
            cm.setAcceptCookie(true)
            cm.setAcceptThirdPartyCookies(webView, true)
        }
        var isDestroyed = false
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            loadsImagesAutomatically = false
            blockNetworkImage = true
        }

        val bridge = AppBridge(
            repository = repository,
            cacheManager = cacheManager,
            httpClient = httpClient,
            scope = scope,
            onIndexSaved = { savedUrl, wasNotModified ->
                isDestroyed = true
                onIndexSaved?.invoke(savedUrl, wasNotModified)
            },
            onEpisodeSaved = { savedEpUrl ->
                isDestroyed = true
                onEpisodeSaved?.invoke(savedEpUrl)
            },
            onEpisodeLocked = { lockedUrl, reason ->
                isDestroyed = true
                onEpisodeLocked?.invoke(lockedUrl, reason)
            },
            onError = { err ->
                isDestroyed = true
                onError?.invoke(err)
            },
            onHttpGetAsyncResult = { reqId, body ->
                mainHandler.post {
                    if (isDestroyed) return@post
                    try {
                        val js = "window.__unrResolveHttp(${JSONObject.quote(reqId)}, ${JSONObject.quote(body)});"
                        webView.evaluateJavascript(js, null)
                    } catch (e: Exception) {
                        android.util.Log.w("HeadlessJS", "httpGetAsync callback skipped: ${e.message}")
                    }
                }
            }
        )
        webView.addJavascriptInterface(bridge, "AppBridge")
        webView.webChromeClient = consoleLoggerClient()

        onReady(webView)
    }

    companion object {
        private const val BATCH_INDEX_TIMEOUT_MS = 60_000L
        private const val BATCH_FULL_INDEX_TIMEOUT_MS = 90_000L
        private const val SINGLE_INDEX_TIMEOUT_MS = 7_200_000L
        private const val EPISODE_TIMEOUT_MS = 30_000L
    }
}
