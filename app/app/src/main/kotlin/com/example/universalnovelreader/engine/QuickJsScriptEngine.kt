package com.example.universalnovelreader.engine

import android.util.Log
import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.binding.asyncFunction
import com.dokar.quickjs.binding.define
import com.example.universalnovelreader.core.network.NativeHttpClient
import com.example.universalnovelreader.core.parser.EpisodeLockedException
import com.example.universalnovelreader.data.db.NovelRepository
import com.example.universalnovelreader.data.storage.ActivityLogStore
import com.example.universalnovelreader.data.storage.CacheManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/**
 * WebView を使わずに QuickJS（軽量JSエンジン）＋ネイティブ Jsoup / OkHttp で
 * JavaScript サイト定義を高速・省メモリに実行するエンジン（パターンA）。
 *
 * - 通信（OkHttp）・HTMLパース（Jsoup）・待機（Kotlin delay）・DB/キャッシュ保存はすべてネイティブ側で実行
 * - 画面オフ時の WebView setTimeout 停止や Chromium レンダラー OOM の影響を受けない
 */
class QuickJsScriptEngine(
    repository: NovelRepository,
    cacheManager: CacheManager,
    private val httpClient: NativeHttpClient
) {
    private val persistence = ScriptPersistenceHandler(repository, cacheManager)

    @OptIn(ExperimentalCoroutinesApi::class)
    private val jsDispatcher = Dispatchers.IO.limitedParallelism(1)

    suspend fun executeIndexScript(
        url: String,
        scriptContent: String,
        isBatchSync: Boolean = false
    ): Result<Boolean> {
        val timeoutMs = if (isBatchSync) BATCH_INDEX_TIMEOUT_MS else SINGLE_INDEX_TIMEOUT_MS
        val htmlBridge = QuickJsHtmlBridge()
        var indexSaved = false
        var wasNotModified = false
        var reportedError: String? = null

        val completed = withTimeoutOrNull(timeoutMs) {
            withContext(jsDispatcher) {
                val qjs = QuickJs.create(jsDispatcher)
                try {
                    configureLimits(qjs, timeoutMs)
                    bindEnvironment(
                        qjs = qjs,
                        htmlBridge = htmlBridge,
                        onIndexSaved = { notMod ->
                            indexSaved = true
                            wasNotModified = notMod
                        },
                        onEpisodeSaved = null,
                        onEpisodeLocked = null,
                        onError = { msg -> reportedError = msg }
                    )

                    val hasFastCheck = scriptContent.contains("checkIndexFast")
                    val initialHtml = if (hasFastCheck) {
                        ""
                    } else {
                        runCatching { httpClient.getHtml(url) }.getOrDefault("")
                    }
                    val targetUrlJs = JSONObject.quote(url)
                    val initialHtmlJs = JSONObject.quote(initialHtml)
                    val batchFlagJs = if (isBatchSync) "true" else "false"

                    val runnerJs = buildString {
                        append("var __baseUrl = ").append(targetUrlJs).append(";\n")
                        append(QuickJsRuntimeShim.PRELUDE_JS).append("\n")
                        append("__initDocument(").append(initialHtmlJs).append(", ").append(targetUrlJs).append(");\n")
                        append(scriptContent).append("\n")
                        append(
                            """
                            (async function() {
                              try {
                                if (typeof SiteAdapter === 'undefined') {
                                  window.AppBridge.reportScriptError("SiteAdapter が定義されていません");
                                  return;
                                }
                                if (typeof SiteAdapter.checkIndexFast === 'function') {
                                  await SiteAdapter.checkIndexFast($targetUrlJs, $batchFlagJs);
                                } else if (typeof SiteAdapter.parseIndex === 'function') {
                                  await SiteAdapter.parseIndex($initialHtmlJs, $targetUrlJs, $batchFlagJs);
                                } else {
                                  window.AppBridge.reportScriptError("SiteAdapter.checkIndexFast / parseIndex が見つかりません");
                                }
                              } catch (e) {
                                window.AppBridge.reportScriptError(e && e.message ? e.message : String(e));
                              }
                            })();
                            """.trimIndent()
                        )
                    }

                    qjs.evaluate<Any?>(runnerJs, filename = "adapter_index.js")
                    true
                } catch (e: CancellationException) {
                    runCatching { qjs.interruptEvaluation() }
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "QuickJS executeIndexScript failed for $url: ${e.message}", e)
                    if (reportedError == null) {
                        reportedError = e.message ?: "QuickJS 実行エラー"
                    }
                    true
                } finally {
                    runCatching { qjs.close() }
                    htmlBridge.clear()
                }
            }
        }

        if (completed == null) {
            htmlBridge.clear()
            return Result.failure(Exception("目次取得がタイムアウトしました"))
        }
        reportedError?.let { return Result.failure(Exception(it)) }
        if (!indexSaved) {
            return Result.failure(Exception("スクリプトが目次保存APIを呼び出さずに終了しました"))
        }
        return Result.success(wasNotModified)
    }

    suspend fun executeEpisodeScript(
        episodeUrl: String,
        scriptContent: String
    ): Result<Unit> {
        val timeoutMs = EPISODE_TIMEOUT_MS
        val htmlBridge = QuickJsHtmlBridge()
        var episodeSaved = false
        var lockedReason: String? = null
        var reportedError: String? = null

        val completed = withTimeoutOrNull(timeoutMs) {
            withContext(jsDispatcher) {
                val qjs = QuickJs.create(jsDispatcher)
                try {
                    configureLimits(qjs, timeoutMs)
                    bindEnvironment(
                        qjs = qjs,
                        htmlBridge = htmlBridge,
                        onIndexSaved = null,
                        onEpisodeSaved = { episodeSaved = true },
                        onEpisodeLocked = { _, reason -> lockedReason = reason },
                        onError = { msg -> reportedError = msg }
                    )

                    val initialHtml = runCatching { httpClient.getHtml(episodeUrl) }.getOrDefault("")
                    val targetUrlJs = JSONObject.quote(episodeUrl)
                    val initialHtmlJs = JSONObject.quote(initialHtml)

                    val runnerJs = buildString {
                        append("var __baseUrl = ").append(targetUrlJs).append(";\n")
                        append(QuickJsRuntimeShim.PRELUDE_JS).append("\n")
                        append("__initDocument(").append(initialHtmlJs).append(", ").append(targetUrlJs).append(");\n")
                        append(scriptContent).append("\n")
                        append(
                            """
                            (async function() {
                              try {
                                if (typeof SiteAdapter !== 'undefined' && typeof SiteAdapter.parseEpisode === 'function') {
                                  await SiteAdapter.parseEpisode($initialHtmlJs, $targetUrlJs);
                                } else {
                                  window.AppBridge.reportScriptError("SiteAdapter.parseEpisode が見つかりません");
                                }
                              } catch (e) {
                                window.AppBridge.reportScriptError(e && e.message ? e.message : String(e));
                              }
                            })();
                            """.trimIndent()
                        )
                    }

                    qjs.evaluate<Any?>(runnerJs, filename = "adapter_episode.js")
                    true
                } catch (e: CancellationException) {
                    runCatching { qjs.interruptEvaluation() }
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "QuickJS executeEpisodeScript failed for $episodeUrl: ${e.message}", e)
                    if (reportedError == null) {
                        reportedError = e.message ?: "QuickJS 本文実行エラー"
                    }
                    true
                } finally {
                    runCatching { qjs.close() }
                    htmlBridge.clear()
                }
            }
        }

        if (completed == null) {
            htmlBridge.clear()
            return Result.failure(Exception("本文取得がタイムアウトしました"))
        }
        lockedReason?.let { return Result.failure(EpisodeLockedException(it, episodeUrl)) }
        reportedError?.let { return Result.failure(Exception(it)) }
        if (!episodeSaved) {
            return Result.failure(Exception("スクリプトが本文保存APIを呼び出さずに終了しました"))
        }
        return Result.success(Unit)
    }

    /**
     * 汎用一括事前チェック（SiteAdapter.checkBatch(urls)）。
     * 同一サイト定義に属する複数作品の URL 配列を渡し、詳細同期が必要な URL 配列だけを返却させる。
     * 未定義・例外・タイムアウト時は failure を返し、呼び出し元が安全に全件通常チェックへフォールバックする。
     */
    suspend fun executeBatchPrecheck(
        urls: List<String>,
        scriptContent: String
    ): Result<List<String>> {
        if (urls.isEmpty()) return Result.success(emptyList())
        val timeoutMs = BATCH_PRECHECK_TIMEOUT_MS
        val htmlBridge = QuickJsHtmlBridge()
        var batchResultJson: String? = null
        var reportedError: String? = null

        val completed = withTimeoutOrNull(timeoutMs) {
            withContext(jsDispatcher) {
                val qjs = QuickJs.create(jsDispatcher)
                try {
                    configureLimits(qjs, timeoutMs)
                    bindEnvironment(
                        qjs = qjs,
                        htmlBridge = htmlBridge,
                        onIndexSaved = null,
                        onEpisodeSaved = null,
                        onEpisodeLocked = null,
                        onError = { msg -> reportedError = msg }
                    )
                    qjs.define("__nativeBatch") {
                        function("submit") { args ->
                            batchResultJson = args.str(0)
                        }
                    }

                    val urlsJson = JSONArray(urls).toString()
                    val firstUrlJs = JSONObject.quote(urls.first())
                    val runnerJs = buildString {
                        append("var __baseUrl = ").append(firstUrlJs).append(";\n")
                        append(QuickJsRuntimeShim.PRELUDE_JS).append("\n")
                        append("__initDocument(\"\", ").append(firstUrlJs).append(");\n")
                        append(scriptContent).append("\n")
                        append(
                            """
                            (async function() {
                              try {
                                if (typeof SiteAdapter === 'undefined' || typeof SiteAdapter.checkBatch !== 'function') {
                                  window.AppBridge.reportScriptError("SiteAdapter.checkBatch が定義されていません");
                                  return;
                                }
                                var changed = await SiteAdapter.checkBatch($urlsJson);
                                if (!Array.isArray(changed)) {
                                  window.AppBridge.reportScriptError("SiteAdapter.checkBatch は URL 配列を返す必要があります");
                                  return;
                                }
                                __nativeBatch.submit(JSON.stringify(changed));
                              } catch (e) {
                                window.AppBridge.reportScriptError(e && e.message ? e.message : String(e));
                              }
                            })();
                            """.trimIndent()
                        )
                    }

                    qjs.evaluate<Any?>(runnerJs, filename = "adapter_batch.js")
                    true
                } catch (e: CancellationException) {
                    runCatching { qjs.interruptEvaluation() }
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "QuickJS executeBatchPrecheck failed: ${e.message}", e)
                    if (reportedError == null) {
                        reportedError = e.message ?: "QuickJS 一括チェックエラー"
                    }
                    true
                } finally {
                    runCatching { qjs.close() }
                    htmlBridge.clear()
                }
            }
        }

        if (completed == null) {
            htmlBridge.clear()
            return Result.failure(Exception("一括事前チェックがタイムアウトしました"))
        }
        reportedError?.let { return Result.failure(Exception(it)) }
        val rawJson = batchResultJson
            ?: return Result.failure(Exception("checkBatch が結果を返さずに終了しました"))
        return try {
            val arr = JSONArray(rawJson)
            val result = ArrayList<String>(arr.length())
            for (i in 0 until arr.length()) {
                val u = arr.optString(i, "").trim()
                if (u.isNotEmpty()) result.add(u)
            }
            Result.success(result)
        } catch (e: Exception) {
            Result.failure(Exception("checkBatch の戻り値解析に失敗しました: ${e.message}"))
        }
    }

    private fun configureLimits(qjs: QuickJs, timeoutMs: Long) {
        qjs.memoryLimit = MEMORY_LIMIT_BYTES
        qjs.maxStackSize = MAX_STACK_BYTES
        qjs.evaluationTimeoutMillis = timeoutMs
    }

    private fun bindEnvironment(
        qjs: QuickJs,
        htmlBridge: QuickJsHtmlBridge,
        onIndexSaved: ((wasNotModified: Boolean) -> Unit)?,
        onEpisodeSaved: (() -> Unit)?,
        onEpisodeLocked: ((episodeUrl: String, reason: String) -> Unit)?,
        onError: (String) -> Unit
    ) {
        qjs.define("console") {
            function("log") { args ->
                Log.d(TAG, args.joinToString(" ") { it?.toString() ?: "null" })
            }
            function("info") { args ->
                Log.i(TAG, args.joinToString(" ") { it?.toString() ?: "null" })
            }
            function("warn") { args ->
                Log.w(TAG, args.joinToString(" ") { it?.toString() ?: "null" })
            }
            function("error") { args ->
                Log.e(TAG, args.joinToString(" ") { it?.toString() ?: "null" })
            }
            function("debug") { args ->
                Log.d(TAG, args.joinToString(" ") { it?.toString() ?: "null" })
            }
        }

        qjs.define("__nativeHtml") {
            function("parse") { args ->
                htmlBridge.parse(args.str(0), args.str(1), pin = false)
            }
            function("parsePinned") { args ->
                htmlBridge.parse(args.str(0), args.str(1), pin = true)
            }
            function("title") { args -> htmlBridge.title(args.int(0)) }
            function("body") { args -> htmlBridge.body(args.int(0)) }
            function("outerHtml") { args -> htmlBridge.outerHtml(args.int(0)) }
            function("innerHtml") { args -> htmlBridge.innerHtml(args.int(0)) }
            function("text") { args -> htmlBridge.text(args.int(0)) }
            function("attr") { args -> htmlBridge.attr(args.int(0), args.str(1)) }
            function("matches") { args -> htmlBridge.matches(args.int(0), args.str(1)) }
            function("querySelector") { args -> htmlBridge.querySelector(args.int(0), args.str(1)) }
            function("querySelectorAllCsv") { args -> htmlBridge.querySelectorAllCsv(args.int(0), args.str(1)) }
            function("selectText") { args -> htmlBridge.selectText(args.int(0), args.str(1)) }
            function("selectHtml") { args -> htmlBridge.selectHtml(args.int(0), args.str(1)) }
            function("selectAttr") { args -> htmlBridge.selectAttr(args.int(0), args.str(1), args.str(2)) }
            function("remove") { args -> htmlBridge.remove(args.int(0)) }
            function("removeAll") { args -> htmlBridge.removeAll(args.int(0), args.str(1)) }
            function("clone") { args -> htmlBridge.clone(args.int(0)) }
            function("parent") { args -> htmlBridge.parent(args.int(0)) }
            function("closest") { args -> htmlBridge.closest(args.int(0), args.str(1)) }
            function("release") { args -> htmlBridge.release(args.int(0)) }
            function("resolveUrl") { args -> QuickJsHtmlBridge.resolveUrl(args.str(0), args.str(1)) }
            function("parseUrlJson") { args -> QuickJsHtmlBridge.parseUrlToJson(args.str(0), args.str(1)) }
        }

        qjs.asyncFunction("__nativeHttpGet") { args ->
            val targetUrl = args.str(0)
            val headers = parseHeadersJson(args.str(1))
            withContext(Dispatchers.IO) {
                runCatching { httpClient.getHtml(targetUrl, headers) }.getOrDefault("")
            }
        }

        qjs.asyncFunction("__nativeFetch") { args ->
            val targetUrl = args.str(0)
            val headers = parseHeadersJson(args.str(1))
            withContext(Dispatchers.IO) {
                try {
                    val res = httpClient.getRawResponse(targetUrl, headers)
                    JSONObject().apply {
                        put("status", res.statusCode)
                        put("ok", res.ok)
                        put("body", res.body)
                    }.toString()
                } catch (e: Exception) {
                    Log.w(TAG, "__nativeFetch error for $targetUrl: ${e.message}")
                    JSONObject().apply {
                        put("status", 0)
                        put("ok", false)
                        put("body", "")
                    }.toString()
                }
            }
        }

        qjs.asyncFunction("__nativeSleep") { args ->
            val ms = args.long(0).coerceIn(0L, 60_000L)
            if (ms > 0L) {
                delay(ms)
            }
        }

        qjs.define("AppBridge") {
            function("httpGet") { args ->
                val targetUrl = args.str(0)
                val headers = parseHeadersJson(args.str(1))
                runBlocking(Dispatchers.IO) {
                    runCatching { httpClient.getHtml(targetUrl, headers) }.getOrDefault("")
                }
            }
            function("sleep") { args ->
                val ms = args.long(0).coerceIn(0L, 60_000L)
                if (ms > 0L) {
                    runBlocking { delay(ms) }
                }
            }
            function("isCached") { args ->
                runBlocking(Dispatchers.IO) {
                    persistence.isCached(args.str(0))
                }
            }
            function("getNovelSummaryJson") { args ->
                runBlocking(Dispatchers.IO) {
                    persistence.getNovelSummaryJson(args.str(0))
                }
            }
            function("markIndexUnchanged") { args ->
                val topUrl = args.str(0)
                runBlocking(Dispatchers.IO) {
                    try {
                        persistence.markIndexUnchanged(topUrl)
                        onIndexSaved?.invoke(true)
                    } catch (e: Exception) {
                        onError("markIndexUnchanged error: ${e.message}")
                    }
                }
            }
            function("upsertTailEpisodes") { args ->
                val jsonString = args.str(0)
                runBlocking(Dispatchers.IO) {
                    try {
                        persistence.upsertTailEpisodes(jsonString)
                        onIndexSaved?.invoke(false)
                    } catch (e: Exception) {
                        onError("upsertTailEpisodes error: ${e.message}")
                    }
                }
            }
            function("saveNovelIndex") { args ->
                val jsonString = args.str(0)
                runBlocking(Dispatchers.IO) {
                    try {
                        persistence.saveNovelIndex(jsonString)
                        onIndexSaved?.invoke(false)
                    } catch (e: Exception) {
                        onError("saveNovelIndex error: ${e.message}")
                    }
                }
            }
            function("saveEpisodeContent") { args ->
                val jsonString = args.str(0)
                runBlocking(Dispatchers.IO) {
                    try {
                        when (val out = persistence.saveEpisodeContent(jsonString)) {
                            is ScriptPersistenceHandler.SaveEpisodeOutcome.Saved -> onEpisodeSaved?.invoke()
                            is ScriptPersistenceHandler.SaveEpisodeOutcome.Locked -> onEpisodeLocked?.invoke(out.episodeUrl, out.reason)
                            ScriptPersistenceHandler.SaveEpisodeOutcome.Ignored -> Unit
                        }
                    } catch (e: Exception) {
                        onError("saveEpisodeContent error: ${e.message}")
                    }
                }
            }
            function("reportEpisodeLocked") { args ->
                val epUrl = args.str(0)
                val reason = args.str(1).takeIf { it.isNotBlank() }
                runBlocking(Dispatchers.IO) {
                    try {
                        val finalReason = persistence.markEpisodeLocked(epUrl, reason)
                        onEpisodeLocked?.invoke(epUrl, finalReason)
                    } catch (e: Exception) {
                        onError("reportEpisodeLocked error: ${e.message}")
                    }
                }
            }
            function("reportScriptError") { args ->
                onError(args.str(0).ifBlank { "JavaScript execution error" })
            }
            function("log") { args ->
                val msg = args.str(0)
                Log.d("AppBridgeScript", msg)
                ActivityLogStore.log(message = msg)
            }
        }
    }

    private fun parseHeadersJson(headersJson: String): Map<String, String> {
        if (headersJson.isBlank()) return emptyMap()
        return try {
            val obj = JSONObject(headersJson)
            val map = LinkedHashMap<String, String>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                map[k] = obj.optString(k, "")
            }
            map
        } catch (_: Exception) {
            emptyMap()
        }
    }

    private fun Array<Any?>.str(index: Int): String =
        if (index < size) this[index]?.toString() ?: "" else ""

    private fun Array<Any?>.int(index: Int): Int {
        if (index >= size) return 0
        val v = this[index]
        return (v as? Number)?.toInt() ?: v?.toString()?.toIntOrNull() ?: 0
    }

    private fun Array<Any?>.long(index: Int): Long {
        if (index >= size) return 0L
        val v = this[index]
        return (v as? Number)?.toLong() ?: v?.toString()?.toLongOrNull() ?: 0L
    }

    companion object {
        private const val TAG = "QuickJsEngine"
        private const val MEMORY_LIMIT_BYTES = 128L * 1024 * 1024
        private const val MAX_STACK_BYTES = 2L * 1024 * 1024
        private const val BATCH_PRECHECK_TIMEOUT_MS = 45_000L
        private const val BATCH_INDEX_TIMEOUT_MS = 120_000L
        private const val SINGLE_INDEX_TIMEOUT_MS = 7_200_000L
        private const val EPISODE_TIMEOUT_MS = 30_000L
    }
}
