package com.example.universalnovelreader.engine

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.example.universalnovelreader.core.network.NativeHttpClient
import com.example.universalnovelreader.core.parser.EpisodeLockedException
import com.example.universalnovelreader.data.db.NovelRepository
import com.example.universalnovelreader.data.storage.CacheManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.Collections
import kotlin.coroutines.resume

class ScriptExecutionBridge(
    private val context: Context,
    private val repository: NovelRepository,
    private val cacheManager: CacheManager,
    private val httpClient: NativeHttpClient
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private data class BackgroundIndexTask(
        val topUrl: String,
        val scriptContent: String
    )

    private val backgroundQueue = Channel<BackgroundIndexTask>(Channel.UNLIMITED)
    private val queuedTopUrls = Collections.synchronizedSet(mutableSetOf<String>())

    init {
        // バックグラウンド後続タスク（afterIndexSaved）を 1 作品ずつ直列実行するワーカー
        scope.launch(Dispatchers.Default) {
            for (task in backgroundQueue) {
                try {
                    runBackgroundAfterIndexTask(task)
                } catch (e: Exception) {
                    android.util.Log.w("HeadlessJS", "Background task error for ${task.topUrl}: ${e.message}")
                } finally {
                    queuedTopUrls.remove(task.topUrl)
                }
            }
        }
    }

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

    /**
     * 目次（小説トップ）ページをロードし、スクリプトの parseIndex（または高速 checkIndexFast）を実行する。
     * スクリプトに afterIndexSaved が定義されている場合は、完了後にUIをブロックせず直列バックグラウンドキューへ自動登録する。
     * @return Result<Boolean> (true = 変更なしスキップ / false = 目次更新あり)
     */
    suspend fun executeIndexScript(url: String, scriptContent: String): Result<Boolean> = withContext(Dispatchers.Main) {
        suspendCancellableCoroutine { continuation ->
            var webView: WebView? = null
            fun cleanup() {
                Handler(Looper.getMainLooper()).post {
                    webView?.destroy()
                    webView = null
                }
            }

            val useFastCheck = scriptContent.contains("checkIndexFast")

            createHeadlessWebView(
                onIndexSaved = { savedUrl, wasNotModified ->
                    if (continuation.isActive) {
                        continuation.resume(Result.success(wasNotModified))
                        cleanup()
                        if (scriptContent.contains("afterIndexSaved")) {
                            enqueueBackgroundTask(savedUrl, scriptContent)
                        }
                    }
                },
                onError = { err ->
                    if (continuation.isActive) {
                        continuation.resume(Result.failure(Exception(err)))
                        cleanup()
                    }
                }
            ) { wv ->
                webView = wv
                var executed = false
                wv.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView?, loadedUrl: String?) {
                        super.onPageFinished(view, loadedUrl)
                        if (executed) return
                        executed = true
                        val targetUrlJs = JSONObject.quote(url)
                        val jsCode = if (useFastCheck) {
                            """
                                (async function() {
                                    try {
                                        $asyncHelperJs
                                        $scriptContent
                                        if (typeof SiteAdapter !== 'undefined' && typeof SiteAdapter.checkIndexFast === 'function') {
                                            await SiteAdapter.checkIndexFast($targetUrlJs);
                                        } else if (typeof SiteAdapter !== 'undefined' && SiteAdapter.parseIndex) {
                                            var fetchedHtml = await window.AppBridgeAsync.httpGet($targetUrlJs);
                                            await SiteAdapter.parseIndex(fetchedHtml, $targetUrlJs);
                                        }
                                    } catch(e) {
                                        console.error("checkIndexFast error: " + e.message);
                                    }
                                })();
                            """.trimIndent()
                        } else {
                            """
                                (async function() {
                                    try {
                                        $asyncHelperJs
                                        $scriptContent
                                        if (typeof SiteAdapter !== 'undefined' && SiteAdapter.parseIndex) {
                                            await SiteAdapter.parseIndex(document.documentElement.outerHTML, $targetUrlJs);
                                        }
                                    } catch(e) {
                                        console.error("parseIndex error: " + e.message);
                                    }
                                })();
                            """.trimIndent()
                        }
                        view?.evaluateJavascript(jsCode, null)
                    }
                }
                wv.loadUrl(if (useFastCheck) "about:blank" else url)
            }
        }
    }

    private fun enqueueBackgroundTask(topUrl: String, scriptContent: String) {
        if (queuedTopUrls.add(topUrl)) {
            backgroundQueue.trySend(BackgroundIndexTask(topUrl, scriptContent))
        }
    }

    private suspend fun runBackgroundAfterIndexTask(task: BackgroundIndexTask) = withContext(Dispatchers.Main) {
        suspendCancellableCoroutine<Unit> { continuation ->
            var webView: WebView? = null
            fun finishOnce() {
                if (continuation.isActive) {
                    continuation.resume(Unit)
                    Handler(Looper.getMainLooper()).post {
                        webView?.destroy()
                        webView = null
                    }
                }
            }

            createHeadlessWebView(
                onBackgroundTaskFinished = { finishOnce() },
                onError = { err ->
                    android.util.Log.w("HeadlessJS", "afterIndexSaved error: $err")
                }
            ) { wv ->
                webView = wv
                var executed = false
                wv.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView?, loadedUrl: String?) {
                        super.onPageFinished(view, loadedUrl)
                        if (executed) return
                        executed = true
                        val targetUrlJs = JSONObject.quote(task.topUrl)
                        val jsCode = """
                            (async function() {
                                try {
                                    $asyncHelperJs
                                    ${task.scriptContent}
                                    if (typeof SiteAdapter !== 'undefined' && typeof SiteAdapter.afterIndexSaved === 'function') {
                                        await SiteAdapter.afterIndexSaved($targetUrlJs);
                                    }
                                } catch(e) {
                                    console.error("afterIndexSaved error: " + e.message);
                                } finally {
                                    window.AppBridge.finishBackgroundTask();
                                }
                            })();
                        """.trimIndent()
                        view?.evaluateJavascript(jsCode, null)
                    }
                }
                wv.loadUrl("about:blank")
            }
        }
    }

    /**
     * 各話本文ページをロードし、スクリプトの parseEpisode を実行してキャッシュ保存させる
     */
    suspend fun executeEpisodeScript(episodeUrl: String, scriptContent: String): Result<Unit> = withContext(Dispatchers.Main) {
        suspendCancellableCoroutine { continuation ->
            var webView: WebView? = null
            fun cleanup() {
                Handler(Looper.getMainLooper()).post {
                    webView?.destroy()
                    webView = null
                }
            }

            createHeadlessWebView(
                onEpisodeSaved = { savedEpisodeUrl ->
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
                webView = wv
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
                                    }
                                } catch(e) {
                                    console.error("parseEpisode error: " + e.message);
                                }
                            })();
                        """.trimIndent()
                        view?.evaluateJavascript(jsCode, null)
                    }
                }
                wv.loadUrl(episodeUrl)
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createHeadlessWebView(
        onIndexSaved: ((String, Boolean) -> Unit)? = null,
        onEpisodeSaved: ((String) -> Unit)? = null,
        onEpisodeLocked: ((String, String) -> Unit)? = null,
        onError: ((String) -> Unit)? = null,
        onBackgroundTaskFinished: (() -> Unit)? = null,
        onReady: (WebView) -> Unit
    ) {
        val webView = WebView(context)
        var isDestroyed = false
        val settings = webView.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.loadsImagesAutomatically = false
        settings.blockNetworkImage = true
        settings.userAgentString = "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"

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
                onError?.invoke(err)
            },
            onHttpGetAsyncResult = { reqId, body ->
                Handler(Looper.getMainLooper()).post {
                    if (isDestroyed) return@post
                    try {
                        val js = "window.__unrResolveHttp(${JSONObject.quote(reqId)}, ${JSONObject.quote(body)});"
                        webView.evaluateJavascript(js, null)
                    } catch (e: Exception) {
                        android.util.Log.w("HeadlessJS", "httpGetAsync callback skipped: ${e.message}")
                    }
                }
            },
            onBackgroundTaskFinished = {
                isDestroyed = true
                onBackgroundTaskFinished?.invoke()
            }
        )
        webView.addJavascriptInterface(bridge, "AppBridge")

        webView.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                consoleMessage?.let {
                    android.util.Log.d("HeadlessJS", "[${it.messageLevel()}] ${it.message()} (${it.sourceId()}:${it.lineNumber()})")
                }
                return super.onConsoleMessage(consoleMessage)
            }
        }

        onReady(webView)
    }
}
