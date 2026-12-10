package com.example.universalnovelreader.engine

import android.webkit.JavascriptInterface
import com.example.universalnovelreader.core.network.NativeHttpClient
import com.example.universalnovelreader.data.db.NovelRepository
import com.example.universalnovelreader.data.storage.ActivityLogStore
import com.example.universalnovelreader.data.storage.CacheManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONObject

class AppBridge(
    repository: NovelRepository,
    cacheManager: CacheManager,
    private val httpClient: NativeHttpClient,
    private val scope: CoroutineScope,
    private val onIndexSaved: ((topUrl: String, wasNotModified: Boolean) -> Unit)? = null,
    private val onEpisodeSaved: ((episodeUrl: String) -> Unit)? = null,
    private val onEpisodeLocked: ((episodeUrl: String, reason: String) -> Unit)? = null,
    private val onToggleMenu: (() -> Unit)? = null,
    private val onError: ((error: String) -> Unit)? = null,
    private val onHttpGetAsyncResult: ((reqId: String, body: String) -> Unit)? = null
) {
    private val persistence = ScriptPersistenceHandler(repository, cacheManager)

    /**
     * ネイティブによる高速HTTP GET通信（HTMLテキストのみ取得）
     */
    @JavascriptInterface
    fun httpGet(urlString: String, headersJson: String? = null): String {
        return kotlinx.coroutines.runBlocking {
            try {
                httpClient.getHtml(urlString, parseHeaders(headersJson))
            } catch (e: Exception) {
                e.printStackTrace()
                ""
            }
        }
    }

    /**
     * 非同期 HTTP GET（WebView レンダラースレッドをブロックせず IO スレッドで取得して JS Promise へ返す）
     */
    @JavascriptInterface
    fun httpGetAsync(reqId: String, urlString: String, headersJson: String? = null) {
        scope.launch(Dispatchers.IO) {
            val body = try {
                httpClient.getHtml(urlString, parseHeaders(headersJson))
            } catch (e: Exception) {
                e.printStackTrace()
                ""
            }
            onHttpGetAsyncResult?.invoke(reqId, body)
        }
    }

    /**
     * 指定小説の現在登録状態（話数・最終更新日時・末尾章等）を JSON で返す（高速差分チェック用）
     */
    @JavascriptInterface
    fun getNovelSummaryJson(topUrl: String): String {
        return kotlinx.coroutines.runBlocking(Dispatchers.IO) {
            persistence.getNovelSummaryJson(topUrl)
        }
    }

    /**
     * 目次に変更がなかったことを通知する（HTML目次巡回をスキップする高速チェック用）
     */
    @JavascriptInterface
    fun markIndexUnchanged(topUrl: String) {
        scope.launch(Dispatchers.IO) {
            try {
                persistence.markIndexUnchanged(topUrl)
                onIndexSaved?.invoke(topUrl, true)
            } catch (e: Exception) {
                e.printStackTrace()
                onError?.invoke("markIndexUnchanged error: ${e.message}")
            }
        }
    }

    /**
     * 末尾ページ差分取得の結果だけを既存小説へ高速反映する API
     */
    @JavascriptInterface
    fun upsertTailEpisodes(jsonString: String) {
        scope.launch(Dispatchers.IO) {
            try {
                val topUrl = persistence.upsertTailEpisodes(jsonString)
                onIndexSaved?.invoke(topUrl, false)
            } catch (e: Exception) {
                e.printStackTrace()
                onError?.invoke("upsertTailEpisodes error: ${e.message}")
            }
        }
    }

    /**
     * JS 側で未処理例外や取得不能エラーが発生した際に Kotlin 側へ即時通知する
     */
    @JavascriptInterface
    fun reportScriptError(message: String) {
        onError?.invoke(message.ifBlank { "JavaScript execution error" })
    }

    /**
     * ネイティブによる安全なスリープ待機
     */
    @JavascriptInterface
    fun sleep(ms: Long) {
        try {
            Thread.sleep(ms)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    /**
     * 該当話がすでにキャッシュ保存されているか判定
     */
    @JavascriptInterface
    fun isCached(episodeUrl: String): Boolean {
        return kotlinx.coroutines.runBlocking(Dispatchers.IO) {
            persistence.isCached(episodeUrl)
        }
    }

    /**
     * スクリプトからのデバッグログ
     */
    @JavascriptInterface
    fun log(message: String) {
        android.util.Log.d("AppBridgeScript", message)
        ActivityLogStore.log(message = message)
    }

    /**
     * リーダー画面で画面中央タップ時にメニューの表示/非表示を切り替える
     */
    @JavascriptInterface
    fun toggleReaderMenu() {
        onToggleMenu?.invoke()
    }

    /**
     * ① 目次・小説マスター保存 API
     */
    @JavascriptInterface
    fun saveNovelIndex(jsonString: String) {
        scope.launch(Dispatchers.IO) {
            try {
                val topUrl = persistence.saveNovelIndex(jsonString)
                onIndexSaved?.invoke(topUrl, false)
            } catch (e: Exception) {
                e.printStackTrace()
                onError?.invoke("saveNovelIndex error: ${e.message}")
            }
        }
    }

    /**
     * ② 1話本文キャッシュ保存 API
     */
    @JavascriptInterface
    fun saveEpisodeContent(jsonString: String) {
        scope.launch(Dispatchers.IO) {
            try {
                when (val out = persistence.saveEpisodeContent(jsonString)) {
                    is ScriptPersistenceHandler.SaveEpisodeOutcome.Saved -> onEpisodeSaved?.invoke(out.episodeUrl)
                    is ScriptPersistenceHandler.SaveEpisodeOutcome.Locked -> onEpisodeLocked?.invoke(out.episodeUrl, out.reason)
                    ScriptPersistenceHandler.SaveEpisodeOutcome.Ignored -> Unit
                }
            } catch (e: Exception) {
                e.printStackTrace()
                onError?.invoke("saveEpisodeContent error: ${e.message}")
            }
        }
    }

    /**
     * ③ 有料・閲覧制限エピソード通知 API
     */
    @JavascriptInterface
    fun reportEpisodeLocked(episodeUrl: String, reason: String? = null) {
        scope.launch(Dispatchers.IO) {
            try {
                val finalReason = persistence.markEpisodeLocked(episodeUrl, reason)
                onEpisodeLocked?.invoke(episodeUrl, finalReason)
            } catch (e: Exception) {
                e.printStackTrace()
                onError?.invoke("reportEpisodeLocked error: ${e.message}")
            }
        }
    }

    private fun parseHeaders(headersJson: String?): Map<String, String> {
        if (headersJson.isNullOrEmpty()) return emptyMap()
        val headers = mutableMapOf<String, String>()
        val json = JSONObject(headersJson)
        val keys = json.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            headers[key] = json.getString(key)
        }
        return headers
    }
}
