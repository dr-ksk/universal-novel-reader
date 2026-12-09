package com.example.universalnovelreader.engine

import android.webkit.JavascriptInterface
import com.example.universalnovelreader.core.network.NativeHttpClient
import com.example.universalnovelreader.core.parser.DEFAULT_EPISODE_LOCK_REASON
import com.example.universalnovelreader.data.db.NovelRepository
import com.example.universalnovelreader.data.model.Episode
import com.example.universalnovelreader.data.model.Novel
import com.example.universalnovelreader.data.storage.CacheManager
import com.example.universalnovelreader.data.util.DateTimeNormalizer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class AppBridge(
    private val repository: NovelRepository,
    private val cacheManager: CacheManager,
    private val httpClient: NativeHttpClient,
    private val scope: CoroutineScope,
    private val onIndexSaved: ((topUrl: String, wasNotModified: Boolean) -> Unit)? = null,
    private val onEpisodeSaved: ((episodeUrl: String) -> Unit)? = null,
    private val onEpisodeLocked: ((episodeUrl: String, reason: String) -> Unit)? = null,
    private val onToggleMenu: (() -> Unit)? = null,
    private val onError: ((error: String) -> Unit)? = null,
    private val onHttpGetAsyncResult: ((reqId: String, body: String) -> Unit)? = null,
    private val onBackgroundTaskFinished: (() -> Unit)? = null
) {

    /**
     * ネイティブによる高速HTTP GET通信（HTMLテキストのみ取得）
     * CORS制限なし、OkHttpによる高速通信。
     */
    @JavascriptInterface
    fun httpGet(urlString: String, headersJson: String? = null): String {
        return kotlinx.coroutines.runBlocking {
            try {
                val headers = mutableMapOf<String, String>()
                if (!headersJson.isNullOrEmpty()) {
                    val json = JSONObject(headersJson)
                    val keys = json.keys()
                    while (keys.hasNext()) {
                        val key = keys.next()
                        headers[key] = json.getString(key)
                    }
                }
                httpClient.getHtml(urlString, headers)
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
                val headers = mutableMapOf<String, String>()
                if (!headersJson.isNullOrEmpty()) {
                    val json = JSONObject(headersJson)
                    val keys = json.keys()
                    while (keys.hasNext()) {
                        val key = keys.next()
                        headers[key] = json.getString(key)
                    }
                }
                httpClient.getHtml(urlString, headers)
            } catch (e: Exception) {
                e.printStackTrace()
                ""
            }
            onHttpGetAsyncResult?.invoke(reqId, body)
        }
    }

    /**
     * 指定小説の保存済みエピソード一覧を JSON 配列で返す（afterIndexSaved 等の後続処理用）
     */
    @JavascriptInterface
    fun getEpisodesJson(topUrl: String): String {
        return kotlinx.coroutines.runBlocking(Dispatchers.IO) {
            try {
                val novel = repository.findNovelByNormalizedUrl(topUrl) ?: return@runBlocking "[]"
                val episodes = repository.getEpisodesForNovel(novel.id)
                val arr = org.json.JSONArray()
                for (ep in episodes) {
                    arr.put(
                        JSONObject().apply {
                            put("index", ep.episodeIndex)
                            put("title", ep.title)
                            put("url", ep.url)
                            put("isCached", ep.cachedAt != null)
                            put("isLocked", ep.isLocked)
                        }
                    )
                }
                arr.toString()
            } catch (e: Exception) {
                e.printStackTrace()
                "[]"
            }
        }
    }

    /**
     * 指定小説の現在登録状態（話数・未キャッシュ数・最終更新日時等）を JSON で返す（高速差分チェック用）
     */
    @JavascriptInterface
    fun getNovelSummaryJson(topUrl: String): String {
        return kotlinx.coroutines.runBlocking(Dispatchers.IO) {
            try {
                val novel = repository.findNovelByNormalizedUrl(topUrl)
                    ?: return@runBlocking """{"exists":false}"""
                val episodes = repository.getEpisodesForNovel(novel.id)
                val uncachedCount = episodes.count { it.cachedAt == null && !it.isLocked }
                val lastChapter = episodes.lastOrNull { !it.chapterTitle.isNullOrBlank() }?.chapterTitle ?: ""
                JSONObject().apply {
                    put("exists", true)
                    put("novelId", novel.id)
                    put("title", novel.title)
                    put("episodeCount", novel.lastEpisodeIndex)
                    put("storedEpisodeCount", episodes.size)
                    put("uncachedCount", uncachedCount)
                    put("lastUpdatedAt", novel.lastUpdatedAt ?: "")
                    put("lastChapter", lastChapter)
                }.toString()
            } catch (e: Exception) {
                e.printStackTrace()
                """{"exists":false}"""
            }
        }
    }

    /**
     * 目次に変更がなかったことを通知する（HTML目次巡回をスキップしつつ、未キャッシュ話があれば afterIndexSaved を実行可能）
     */
    @JavascriptInterface
    fun markIndexUnchanged(topUrl: String) {
        scope.launch(Dispatchers.IO) {
            try {
                val novel = repository.findNovelByNormalizedUrl(topUrl)
                if (novel != null) {
                    val now = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
                    val adapter = repository.findAdapterForUrl(topUrl)
                    repository.updateNovel(
                        novel.copy(
                            siteAdapterId = adapter?.id ?: novel.siteAdapterId,
                            lastCheckedAt = now
                        )
                    )
                }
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
                val json = JSONObject(jsonString)
                val topUrl = json.getString("topUrl")
                val totalCount = json.getInt("totalCount")
                val remoteLastUp = json.optString("lastUpdatedAt").takeIf { it.isNotBlank() }
                val episodesArray = json.getJSONArray("episodes")

                val novel = repository.findNovelByNormalizedUrl(topUrl)
                    ?: throw IllegalStateException("Target novel not found for tail upsert")
                val adapter = repository.findAdapterForUrl(topUrl)
                val now = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())

                val episodesToUpsert = mutableListOf<Episode>()
                val epUpdatedDates = mutableListOf<String?>()
                if (remoteLastUp != null) epUpdatedDates.add(remoteLastUp)

                for (i in 0 until episodesArray.length()) {
                    val epObj = episodesArray.getJSONObject(i)
                    val epUrl = epObj.getString("url")
                    val epTitle = epObj.getString("title")
                    val epIndex = epObj.getInt("index")
                    val chapter = epObj.optString("chapter").takeIf { it.isNotEmpty() }
                    val updatedAt = epObj.optString("updatedAt").takeIf { it.isNotEmpty() }
                    val isLocked = epObj.optBoolean("isLocked", false)
                    val lockReason = epObj.optString("lockReason").takeIf { it.isNotEmpty() }
                        ?: if (isLocked) DEFAULT_EPISODE_LOCK_REASON else null
                    epUpdatedDates.add(updatedAt)
                    episodesToUpsert.add(
                        Episode(
                            novelId = novel.id,
                            episodeIndex = epIndex,
                            chapterTitle = chapter,
                            title = epTitle,
                            url = epUrl,
                            updatedAtSite = updatedAt,
                            isLocked = isLocked,
                            lockReason = lockReason
                        )
                    )
                }

                val resolvedUpdatedAt = DateTimeNormalizer.resolveNovelUpdatedAt(
                    episodeUpdatedAts = epUpdatedDates,
                    previousEpisodeCount = novel.lastEpisodeIndex,
                    newEpisodeCount = totalCount,
                    existingLastUpdatedAt = novel.lastUpdatedAt,
                    checkTimestamp = now
                )

                repository.updateNovel(
                    novel.copy(
                        siteAdapterId = adapter?.id ?: novel.siteAdapterId,
                        lastEpisodeIndex = totalCount,
                        lastCheckedAt = now,
                        lastUpdatedAt = resolvedUpdatedAt
                    )
                )
                repository.upsertEpisodesInTransaction(novel.id, episodesToUpsert)
                onIndexSaved?.invoke(topUrl, false)
            } catch (e: Exception) {
                e.printStackTrace()
                onError?.invoke("upsertTailEpisodes error: ${e.message}")
            }
        }
    }

    /**
     * バックグラウンド後続処理（afterIndexSaved）の完了通知
     */
    @JavascriptInterface
    fun finishBackgroundTask() {
        onBackgroundTaskFinished?.invoke()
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
        return kotlinx.coroutines.runBlocking {
            val ep = repository.getEpisodeByUrl(episodeUrl)
            ep?.cachedAt != null
        }
    }

    /**
     * スクリプトからのデバッグログ
     */
    @JavascriptInterface
    fun log(message: String) {
        android.util.Log.d("AppBridgeScript", message)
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
     * スクリプトが目次ページをパースした後に呼び出します。
     */
    @JavascriptInterface
    fun saveNovelIndex(jsonString: String) {
        scope.launch(Dispatchers.IO) {
            try {
                val json = JSONObject(jsonString)
                val topUrl = json.getString("topUrl")
                val title = json.getString("title")
                val author = json.optString("author", "")
                val synopsis = json.optString("synopsis", "")
                val episodesArray = json.getJSONArray("episodes")

                // 小説の登録または更新
                var novel = repository.findNovelByNormalizedUrl(topUrl)
                val novelId: Long
                val adapter = repository.findAdapterForUrl(topUrl)
                val now = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
                val epUpdatedDates = mutableListOf<String?>()
                for (i in 0 until episodesArray.length()) {
                    val epObj = episodesArray.getJSONObject(i)
                    epUpdatedDates.add(epObj.optString("updatedAt").takeIf { it.isNotEmpty() })
                }
                val resolvedUpdatedAt = DateTimeNormalizer.resolveNovelUpdatedAt(
                    episodeUpdatedAts = epUpdatedDates,
                    previousEpisodeCount = novel?.lastEpisodeIndex ?: -1,
                    newEpisodeCount = episodesArray.length(),
                    existingLastUpdatedAt = novel?.lastUpdatedAt,
                    checkTimestamp = now
                )
                if (novel == null) {
                    novelId = repository.insertNovel(
                        Novel(
                            siteAdapterId = adapter?.id,
                            title = title,
                            author = author,
                            synopsis = synopsis,
                            topUrl = topUrl,
                            lastEpisodeIndex = episodesArray.length(),
                            lastCheckedAt = now,
                            lastUpdatedAt = resolvedUpdatedAt
                        )
                    )
                } else {
                    novelId = novel.id
                    repository.updateNovel(
                        novel.copy(
                            siteAdapterId = adapter?.id ?: novel.siteAdapterId,
                            title = title,
                            author = author.ifEmpty { novel.author },
                            synopsis = synopsis.ifEmpty { novel.synopsis },
                            lastEpisodeIndex = episodesArray.length(),
                            lastCheckedAt = now,
                            lastUpdatedAt = resolvedUpdatedAt
                        )
                    )
                }

                // 各エピソードを一括トランザクションで登録/更新
                val episodesToUpsert = mutableListOf<Episode>()
                val inlineContents = mutableListOf<Triple<String, Episode, String>>()
                for (i in 0 until episodesArray.length()) {
                    val epObj = episodesArray.getJSONObject(i)
                    val epUrl = epObj.getString("url")
                    val epTitle = epObj.getString("title")
                    val chapter = epObj.optString("chapter").takeIf { it.isNotEmpty() }
                    val updatedAt = epObj.optString("updatedAt").takeIf { it.isNotEmpty() }
                    val contentHtml = epObj.optString("contentHtml").takeIf { it.isNotEmpty() }
                    val isLocked = epObj.optBoolean("isLocked", false)
                    val lockReason = epObj.optString("lockReason").takeIf { it.isNotEmpty() }
                        ?: if (isLocked) DEFAULT_EPISODE_LOCK_REASON else null
                    val epIndex = epObj.optInt("index", i + 1)

                    val episode = Episode(
                        novelId = novelId,
                        episodeIndex = epIndex,
                        chapterTitle = chapter,
                        title = epTitle,
                        url = epUrl,
                        updatedAtSite = updatedAt,
                        isLocked = isLocked,
                        lockReason = lockReason
                    )
                    episodesToUpsert.add(episode)
                    if (!contentHtml.isNullOrEmpty()) {
                        inlineContents.add(Triple(epUrl, episode, contentHtml))
                    }
                }

                val epIdByUrl = repository.upsertEpisodesInTransaction(novelId, episodesToUpsert)

                // スクリプトから本文データが渡されている場合はキャッシュへ保存
                for ((epUrl, ep, contentHtml) in inlineContents) {
                    val epId = epIdByUrl[epUrl] ?: continue
                    val path = cacheManager.saveEpisode(
                        novelId = novelId,
                        episodeIndex = ep.episodeIndex,
                        episodeTitle = ep.title,
                        chapterTitle = ep.chapterTitle,
                        contentHtml = contentHtml,
                        sourceUrl = epUrl
                    )
                    val cachedNow = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
                    repository.markEpisodeCached(epId, path, cachedNow)
                }

                onIndexSaved?.invoke(topUrl, false)
            } catch (e: Exception) {
                e.printStackTrace()
                onError?.invoke("saveNovelIndex error: ${e.message}")
            }
        }
    }

    /**
     * ② 1話本文キャッシュ保存 API
     * スクリプトが各エピソード本文をパースした後に呼び出します。
     */
    @JavascriptInterface
    fun saveEpisodeContent(jsonString: String) {
        scope.launch(Dispatchers.IO) {
            try {
                val json = JSONObject(jsonString)
                val episodeUrl = json.getString("episodeUrl")
                val isLocked = json.optBoolean("isLocked", false)
                if (isLocked) {
                    val reason = json.optString("lockReason").takeIf { it.isNotEmpty() }
                        ?: DEFAULT_EPISODE_LOCK_REASON
                    markEpisodeLockedInternal(episodeUrl, reason)
                    return@launch
                }

                val episodeTitle = json.getString("episodeTitle")
                val contentHtml = json.getString("contentHtml")
                val prevUrl = json.optString("prevUrl").takeIf { it.isNotEmpty() }
                val nextUrl = json.optString("nextUrl").takeIf { it.isNotEmpty() }

                val episode = repository.getEpisodeByUrl(episodeUrl)
                if (episode != null) {
                    val path = cacheManager.saveEpisode(
                        novelId = episode.novelId,
                        episodeIndex = episode.episodeIndex,
                        episodeTitle = episodeTitle,
                        chapterTitle = episode.chapterTitle,
                        contentHtml = contentHtml,
                        sourceUrl = episodeUrl,
                        prevUrl = prevUrl,
                        nextUrl = nextUrl
                    )
                    val now = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
                    repository.markEpisodeCached(episode.id, path, now)
                    onEpisodeSaved?.invoke(episodeUrl)
                }
            } catch (e: Exception) {
                e.printStackTrace()
                onError?.invoke("saveEpisodeContent error: ${e.message}")
            }
        }
    }

    /**
     * ③ 有料・閲覧制限エピソード通知 API
     * スクリプト側で有料話やログイン限定ページを検知した際に呼び出します。
     */
    @JavascriptInterface
    fun reportEpisodeLocked(episodeUrl: String, reason: String? = null) {
        scope.launch(Dispatchers.IO) {
            try {
                val finalReason = reason?.takeIf { it.isNotBlank() } ?: DEFAULT_EPISODE_LOCK_REASON
                markEpisodeLockedInternal(episodeUrl, finalReason)
            } catch (e: Exception) {
                e.printStackTrace()
                onError?.invoke("reportEpisodeLocked error: ${e.message}")
            }
        }
    }

    private suspend fun markEpisodeLockedInternal(episodeUrl: String, reason: String) {
        val episode = repository.getEpisodeByUrl(episodeUrl)
        if (episode != null) {
            cacheManager.deleteEpisodeCache(episode.novelId, episode.episodeIndex)
            repository.markEpisodeLocked(episode.id, reason)
        }
        onEpisodeLocked?.invoke(episodeUrl, reason)
    }
}
