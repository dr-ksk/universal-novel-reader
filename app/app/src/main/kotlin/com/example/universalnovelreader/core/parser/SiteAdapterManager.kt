package com.example.universalnovelreader.core.parser

import android.content.Context
import com.example.universalnovelreader.core.network.HttpStatusException
import com.example.universalnovelreader.core.network.NativeHttpClient
import com.example.universalnovelreader.data.csv.UrlNormalizer
import com.example.universalnovelreader.data.db.NovelRepository
import com.example.universalnovelreader.data.model.Episode
import com.example.universalnovelreader.data.model.EpisodeCacheData
import com.example.universalnovelreader.data.model.Novel
import com.example.universalnovelreader.data.model.SiteAdapter
import com.example.universalnovelreader.data.storage.CacheManager
import com.example.universalnovelreader.data.storage.SiteSessionAlertStore
import com.example.universalnovelreader.data.util.DateTimeNormalizer
import com.example.universalnovelreader.engine.ChallengeOrAuthPageException
import com.example.universalnovelreader.engine.IndexSaveGuard
import com.example.universalnovelreader.engine.ScriptExecutionBridge
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

data class UpdatedNovelSummary(
    val novelId: Long,
    val title: String,
    val addedEpisodes: Int,
    val totalEpisodes: Int
)

data class BatchSyncResult(
    val totalNovels: Int,
    val checkedCount: Int,
    val apiSkippedUnchangedCount: Int,
    val httpNotModifiedCount: Int = 0,
    val pendingUnsupportedCount: Int,
    val updatedNovels: List<UpdatedNovelSummary>,
    val errorCount: Int
)

data class SyncIndexOutcome(
    val novel: Novel,
    val wasNotModified: Boolean = false
)

data class AdapterTestResult(
    val success: Boolean,
    val message: String,
    val novelTitle: String? = null,
    val author: String? = null,
    val episodeCount: Int = 0,
    val sampleEpisodes: List<String> = emptyList(),
    val firstEpisodeTitle: String? = null,
    val firstEpisodePreview: String? = null,
    val firstEpisodeLength: Int = 0
)

enum class UrlRegistrationStatus {
    SYNCED,
    ALREADY_EXISTS,
    PENDING_UNSUPPORTED,
    SYNC_FAILED
}

data class UrlRegistrationResult(
    val status: UrlRegistrationStatus,
    val novel: Novel? = null,
    val normalizedUrl: String,
    val errorMessage: String? = null,
    val performedNetworkRequest: Boolean = false
)

class SiteAdapterManager(
    private val context: Context,
    private val repository: NovelRepository,
    private val cacheManager: CacheManager,
    private val httpClient: NativeHttpClient
) {
    private val scriptEngine = ScriptExecutionBridge(context, repository, cacheManager, httpClient)

    /**
     * URLに対応するアダプターを取得
     */
    suspend fun getAdapterForUrl(url: String): SiteAdapter? {
        return repository.findAdapterForUrl(url)
    }

    /**
     * 通常URL登録・共有インテント・URLリストインポートの統一エントリポイント。
     * - 既存登録済み（対応済み）: ALREADY_EXISTS
     * - 既存登録済み（未対応保留）かつ現在アダプターあり: 目次同期して昇格 (SYNCED / SYNC_FAILED)
     * - 未登録かつアダプターあり: 目次同期して登録 (SYNCED / SYNC_FAILED)
     * - 未登録かつアダプターなし: 未対応（保留）として本棚へ仮登録 (PENDING_UNSUPPORTED)
     */
    suspend fun registerOrSyncUrl(rawUrl: String): UrlRegistrationResult = withContext(Dispatchers.IO) {
        val cleanedUrl = UrlNormalizer.cleanUrl(rawUrl)
            ?: return@withContext UrlRegistrationResult(
                status = UrlRegistrationStatus.SYNC_FAILED,
                normalizedUrl = rawUrl.trim(),
                errorMessage = "有効なURLではありません"
            )

        val existing = repository.findNovelByNormalizedUrl(cleanedUrl)
        if (existing != null) {
            if (existing.siteAdapterId == null) {
                val adapterNow = getAdapterForUrl(existing.topUrl)
                if (adapterNow != null) {
                    val syncRes = syncNovelIndex(existing.topUrl)
                    return@withContext if (syncRes.isSuccess) {
                        UrlRegistrationResult(
                            status = UrlRegistrationStatus.SYNCED,
                            novel = syncRes.getOrNull(),
                            normalizedUrl = existing.topUrl,
                            performedNetworkRequest = true
                        )
                    } else {
                        UrlRegistrationResult(
                            status = UrlRegistrationStatus.SYNC_FAILED,
                            novel = existing,
                            normalizedUrl = existing.topUrl,
                            errorMessage = syncRes.exceptionOrNull()?.message ?: "目次同期に失敗しました",
                            performedNetworkRequest = true
                        )
                    }
                }
            }
            return@withContext UrlRegistrationResult(
                status = UrlRegistrationStatus.ALREADY_EXISTS,
                novel = existing,
                normalizedUrl = existing.topUrl
            )
        }

        val adapter = getAdapterForUrl(cleanedUrl)
        if (adapter == null) {
            repository.insertNovel(
                Novel(
                    siteAdapterId = null,
                    title = UrlNormalizer.buildPendingTitle(cleanedUrl),
                    author = "",
                    synopsis = "",
                    topUrl = cleanedUrl
                )
            )
            val saved = repository.findNovelByNormalizedUrl(cleanedUrl)
            return@withContext UrlRegistrationResult(
                status = UrlRegistrationStatus.PENDING_UNSUPPORTED,
                novel = saved,
                normalizedUrl = cleanedUrl
            )
        }

        val syncRes = syncNovelIndex(cleanedUrl)
        if (syncRes.isSuccess) {
            UrlRegistrationResult(
                status = UrlRegistrationStatus.SYNCED,
                novel = syncRes.getOrNull(),
                normalizedUrl = cleanedUrl,
                performedNetworkRequest = true
            )
        } else {
            UrlRegistrationResult(
                status = UrlRegistrationStatus.SYNC_FAILED,
                normalizedUrl = cleanedUrl,
                errorMessage = syncRes.exceptionOrNull()?.message ?: "目次同期に失敗しました",
                performedNetworkRequest = true
            )
        }
    }

    /**
     * 目次の同期＆更新チェック（単一作品の更新用）
     * なろう等（syosetu_api対応）で既に100話超登録済みの場合、APIで新着話の追加が確認できれば
     * 末尾ページからの差分取得を行い、1リクエスト（1秒未満）で高速更新する。
     */
    suspend fun syncNovelIndex(topUrl: String): Result<Novel> {
        val metaHint = fetchSyosetuMetaIfTailEligible(topUrl)
        return syncNovelIndexDetailed(
            topUrl = topUrl,
            allowConditionalCache = false,
            syosetuMetaHint = metaHint
        ).map { it.novel }
    }

    private suspend fun fetchSyosetuMetaIfTailEligible(topUrl: String): SyosetuNovelMeta? = withContext(Dispatchers.IO) {
        try {
            val novel = repository.findNovelByNormalizedUrl(topUrl) ?: return@withContext null
            if (novel.siteAdapterId == null || novel.lastEpisodeIndex <= SyosetuApiUpdateChecker.SYOSETU_EPISODES_PER_PAGE) {
                return@withContext null
            }
            val adapter = getAdapterForUrl(topUrl) ?: return@withContext null
            if (adapter.adapterType != "yaml") return@withContext null
            val uc = YamlJsoupAdapter(adapter.content).updateCheckConfig ?: return@withContext null
            if (uc.mode != "syosetu_api") return@withContext null
            val (ncode, isR18) = SyosetuApiUpdateChecker.extractNcode(topUrl) ?: return@withContext null
            val endpoint = if (isR18) (uc.r18ApiUrl ?: uc.apiUrl) else uc.apiUrl
            val apiUrl = SyosetuApiUpdateChecker.buildBatchApiUrl(endpoint, listOf(ncode))
            val meta = SyosetuApiUpdateChecker.parseApiResponse(httpClient.getHtml(apiUrl))[ncode]
                ?: return@withContext null
            // 手動更新では「話数が増えた」ときだけ末尾差分同期を使い、増減なし時は全ページ再同期できる逃げ道を残す
            if (meta.generalAllNo > novel.lastEpisodeIndex) meta else null
        } catch (_: Exception) {
            null
        }
    }

    private fun isSessionAuthThrowable(error: Throwable?): Boolean {
        if (error == null) return false
        if (error is ChallengeOrAuthPageException) return true
        if (error is HttpStatusException && (error.statusCode == 401 || error.statusCode == 403)) return true
        if (error is EpisodeLockedException && IndexSaveGuard.isAuthErrorMessage(error.reason)) return true
        return IndexSaveGuard.isAuthErrorMessage(error.message)
    }

    private fun recordSessionAlertIfNeeded(adapter: SiteAdapter, url: String, error: Throwable?) {
        if (!isSessionAuthThrowable(error)) return
        val reason = when (error) {
            is HttpStatusException -> "HTTP ${error.statusCode}（確認・ログインが必要）"
            is ChallengeOrAuthPageException -> "サイト側の確認画面またはログインが必要"
            else -> error?.message?.take(80)?.ifBlank { "確認・ログインが必要" } ?: "確認・ログインが必要"
        }
        SiteSessionAlertStore.recordAlert(
            context = context,
            adapterId = adapter.id,
            adapterName = adapter.name,
            sampleUrl = url,
            reason = reason
        )
    }

    /**
     * 目次の同期＆更新チェック。
     * - allowConditionalCache=true の場合、ETag / Last-Modified で 304 Not Modified 高速スキップ
     * - syosetuMetaHint があり既存100話超かつ話数が減っていない場合、末尾ページ（?p=N）から差分取得
     */
    suspend fun syncNovelIndexDetailed(
        topUrl: String,
        allowConditionalCache: Boolean = false,
        syosetuMetaHint: SyosetuNovelMeta? = null
    ): Result<SyncIndexOutcome> = withContext(Dispatchers.IO) {
        var resolvedAdapter: SiteAdapter? = null
        try {
            val adapter = getAdapterForUrl(topUrl)
                ?: return@withContext Result.failure(IllegalStateException("No adapter registered for: ${urlDomain(topUrl)}"))
            resolvedAdapter = adapter

            if (adapter.adapterType == "yaml") {
                val yamlAdapter = YamlJsoupAdapter(adapter.content)
                var novel = repository.findNovelByNormalizedUrl(topUrl)
                val now = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())

                // なろう等の複数ページ目次向け：末尾ページからの高速差分取得を試行
                if (novel != null &&
                    syosetuMetaHint != null &&
                    yamlAdapter.updateCheckConfig?.mode == "syosetu_api"
                ) {
                    val tailStartPage = SyosetuApiUpdateChecker.computeTailStartPage(
                        existingEpisodeCount = novel.lastEpisodeIndex,
                        remoteTotalEpisodes = syosetuMetaHint.generalAllNo
                    )
                    if (tailStartPage != null) {
                        val tailOutcome = trySyncSyosetuTailPages(
                            novel = novel,
                            adapter = adapter,
                            yamlAdapter = yamlAdapter,
                            topUrl = topUrl,
                            startPage = tailStartPage,
                            meta = syosetuMetaHint,
                            now = now
                        )
                        if (tailOutcome != null) {
                            SiteSessionAlertStore.clearAlert(context, adapter.id)
                            return@withContext Result.success(tailOutcome)
                        }
                    }
                }

                val allEpisodes = mutableListOf<com.example.universalnovelreader.data.model.ParsedEpisodeSummary>()
                var currentUrl = topUrl
                var pageCount = 0
                val maxPages = 50 // 最大5000話まで巡回

                var firstPageIndex: com.example.universalnovelreader.data.model.ParsedNovelIndex? = null
                var responseEtag: String? = novel?.httpEtag
                var responseLastModified: String? = novel?.httpLastModified

                while (currentUrl.isNotEmpty() && pageCount < maxPages) {
                    val html: String
                    if (pageCount == 0) {
                        val useConditional = allowConditionalCache &&
                            novel != null &&
                            novel.siteAdapterId != null &&
                            novel.lastEpisodeIndex > 0 &&
                            (!novel.httpEtag.isNullOrBlank() || !novel.httpLastModified.isNullOrBlank())
                        val condRes = httpClient.getHtmlConditional(
                            url = currentUrl,
                            customHeaders = yamlAdapter.customHeaders,
                            etag = if (useConditional) novel?.httpEtag else null,
                            lastModified = if (useConditional) novel?.httpLastModified else null
                        )
                        if (condRes.notModified && novel != null) {
                            val untouched = novel.copy(
                                lastCheckedAt = now,
                                httpEtag = condRes.etag ?: novel.httpEtag,
                                httpLastModified = condRes.lastModified ?: novel.httpLastModified
                            )
                            repository.updateNovel(untouched)
                            SiteSessionAlertStore.clearAlert(context, adapter.id)
                            return@withContext Result.success(
                                SyncIndexOutcome(novel = untouched, wasNotModified = true)
                            )
                        }
                        responseEtag = condRes.etag ?: responseEtag
                        responseLastModified = condRes.lastModified ?: responseLastModified
                        html = condRes.body ?: ""
                    } else {
                        html = httpClient.getHtml(currentUrl, yamlAdapter.customHeaders)
                    }

                    val parsed = yamlAdapter.parseIndex(html, currentUrl)
                    if (firstPageIndex == null) {
                        firstPageIndex = parsed
                    }

                    // インデックスの振り直し（通し番号）
                    for (ep in parsed.episodes) {
                        allEpisodes.add(ep.copy(episodeIndex = allEpisodes.size + 1))
                    }

                    val nextUrl = parsed.nextPageUrl
                    if (!nextUrl.isNullOrEmpty() && nextUrl != currentUrl) {
                        currentUrl = nextUrl
                        pageCount++
                        delay(maxOf(1500L, yamlAdapter.crawlIntervalMs)) // サーバー負荷軽減の安全待機
                    } else {
                        break
                    }
                }

                val finalIndex = firstPageIndex ?: return@withContext Result.failure(Exception("Failed to parse novel index"))
                val parsedIndex = finalIndex.copy(episodes = allEpisodes)

                val existingStoredCount = if (novel != null) {
                    repository.getEpisodesForNovel(novel.id).size
                } else {
                    0
                }
                IndexSaveGuard.requireValidIndexResult(
                    hasExistingNovel = novel != null,
                    existingEpisodeCount = novel?.lastEpisodeIndex ?: 0,
                    existingStoredEpisodeCount = existingStoredCount,
                    incomingTitle = parsedIndex.title,
                    incomingEpisodeCount = parsedIndex.episodes.size
                )
                val safeTitle = IndexSaveGuard.resolveSafeTitle(parsedIndex.title, novel?.title)

                // 小説情報の取得または登録
                val novelId: Long
                val resolvedUpdatedAt = DateTimeNormalizer.resolveNovelUpdatedAt(
                    episodeUpdatedAts = parsedIndex.episodes.map { it.updatedAt },
                    previousEpisodeCount = novel?.lastEpisodeIndex ?: -1,
                    newEpisodeCount = parsedIndex.episodes.size,
                    existingLastUpdatedAt = novel?.lastUpdatedAt,
                    checkTimestamp = now
                )

                if (novel == null) {
                    novelId = repository.insertNovel(
                        Novel(
                            siteAdapterId = adapter.id,
                            title = safeTitle,
                            author = parsedIndex.author ?: "",
                            synopsis = parsedIndex.synopsis ?: "",
                            topUrl = topUrl,
                            lastEpisodeIndex = parsedIndex.episodes.size,
                            lastCheckedAt = now,
                            lastUpdatedAt = resolvedUpdatedAt,
                            httpEtag = responseEtag,
                            httpLastModified = responseLastModified
                        )
                    )
                    novel = repository.getNovelById(novelId)!!
                } else {
                    novelId = novel.id
                    val updatedNovel = novel.copy(
                        siteAdapterId = adapter.id,
                        title = safeTitle,
                        author = parsedIndex.author?.ifEmpty { novel.author } ?: novel.author,
                        synopsis = parsedIndex.synopsis?.ifEmpty { novel.synopsis } ?: novel.synopsis,
                        lastEpisodeIndex = parsedIndex.episodes.size,
                        lastCheckedAt = now,
                        lastUpdatedAt = resolvedUpdatedAt,
                        httpEtag = responseEtag,
                        httpLastModified = responseLastModified
                    )
                    repository.updateNovel(updatedNovel)
                    novel = updatedNovel
                }

                // エピソード一覧の更新（1トランザクションで差分一括保存）
                val episodesToUpsert = parsedIndex.episodes.map { epSummary ->
                    Episode(
                        novelId = novelId,
                        episodeIndex = epSummary.episodeIndex,
                        chapterTitle = epSummary.chapter,
                        title = epSummary.title,
                        url = epSummary.url,
                        updatedAtSite = epSummary.updatedAt,
                        isLocked = epSummary.isLocked,
                        lockReason = epSummary.lockReason
                    )
                }
                repository.upsertEpisodesInTransaction(novelId, episodesToUpsert)

                SiteSessionAlertStore.clearAlert(context, adapter.id)
                Result.success(SyncIndexOutcome(novel = novel, wasNotModified = false))
            } else {
                // JavaScript形式アダプターの実行（allowConditionalCache=true が一括更新・定期更新）
                val jsResult = scriptEngine.executeIndexScript(
                    url = topUrl,
                    scriptContent = adapter.content,
                    isBatchSync = allowConditionalCache
                )
                if (jsResult.isSuccess) {
                    val wasNotModified = jsResult.getOrDefault(false)
                    val novel = repository.findNovelByNormalizedUrl(topUrl)
                        ?: return@withContext Result.failure(IllegalStateException("Novel saved by script could not be found"))
                    SiteSessionAlertStore.clearAlert(context, adapter.id)
                    Result.success(SyncIndexOutcome(novel = novel, wasNotModified = wasNotModified))
                } else {
                    val err = jsResult.exceptionOrNull() ?: Exception("Unknown JS execution error")
                    recordSessionAlertIfNeeded(adapter, topUrl, err)
                    Result.failure(err)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            e.printStackTrace()
            resolvedAdapter?.let { recordSessionAlertIfNeeded(it, topUrl, e) }
            Result.failure(e)
        }
    }

    /**
     * なろう目次（100話/ページ）の末尾ページから差分のみを取得して反映する。
     * 話の削除等で既存エピソードとズレがある場合は null を返し、呼び出し元で1ページ目からの全同期へフォールバックする。
     */
    private suspend fun trySyncSyosetuTailPages(
        novel: Novel,
        adapter: SiteAdapter,
        yamlAdapter: YamlJsoupAdapter,
        topUrl: String,
        startPage: Int,
        meta: SyosetuNovelMeta,
        now: String
    ): SyncIndexOutcome? {
        return try {
            val baseOffset = (startPage - 1) * SyosetuApiUpdateChecker.SYOSETU_EPISODES_PER_PAGE
            val tailEpisodes = mutableListOf<com.example.universalnovelreader.data.model.ParsedEpisodeSummary>()
            var currentUrl = SyosetuApiUpdateChecker.buildPageUrl(topUrl, startPage)
            var pageCount = 0
            val maxTailPages = 20

            while (currentUrl.isNotEmpty() && pageCount < maxTailPages) {
                val html = httpClient.getHtml(currentUrl, yamlAdapter.customHeaders)
                val parsed = yamlAdapter.parseIndex(html, currentUrl)
                for (ep in parsed.episodes) {
                    tailEpisodes.add(ep.copy(episodeIndex = baseOffset + tailEpisodes.size + 1))
                }
                val nextUrl = parsed.nextPageUrl
                if (!nextUrl.isNullOrEmpty() && nextUrl != currentUrl) {
                    currentUrl = nextUrl
                    pageCount++
                    delay(maxOf(1500L, yamlAdapter.crawlIntervalMs))
                } else {
                    break
                }
            }

            val existingEpisodes = repository.getEpisodesForNovel(novel.id)
            val existingUrlByIndex = existingEpisodes.associate { it.episodeIndex to it.url }

            val consistent = SyosetuApiUpdateChecker.isTailSyncConsistent(
                baseOffset = baseOffset,
                existingEpisodeCount = novel.lastEpisodeIndex,
                expectedTotalEpisodes = meta.generalAllNo,
                fetchedTailUrls = tailEpisodes.map { it.url },
                existingUrlByIndex = existingUrlByIndex
            )
            if (!consistent) {
                android.util.Log.w(
                    "SiteAdapterManager",
                    "Tail sync consistency check failed for ${novel.title} (base=$baseOffset, fetched=${tailEpisodes.size}, api=${meta.generalAllNo}); falling back to full sync"
                )
                return null
            }

            // ページ跨ぎで章見出しが前ページにある場合、既存エピソードから直近の章タイトルを継承
            var inheritedChapter = existingEpisodes
                .lastOrNull { it.episodeIndex <= baseOffset && !it.chapterTitle.isNullOrBlank() }
                ?.chapterTitle

            val episodesToUpsert = tailEpisodes.map { epSummary ->
                val resolvedChapter = if (!epSummary.chapter.isNullOrBlank()) {
                    inheritedChapter = epSummary.chapter
                    epSummary.chapter
                } else {
                    inheritedChapter
                }
                Episode(
                    novelId = novel.id,
                    episodeIndex = epSummary.episodeIndex,
                    chapterTitle = resolvedChapter,
                    title = epSummary.title,
                    url = epSummary.url,
                    updatedAtSite = epSummary.updatedAt,
                    isLocked = epSummary.isLocked,
                    lockReason = epSummary.lockReason
                )
            }

            val newTotalCount = baseOffset + tailEpisodes.size
            val resolvedUpdatedAt = DateTimeNormalizer.resolveNovelUpdatedAt(
                episodeUpdatedAts = listOfNotNull(meta.generalLastupNormalized) + tailEpisodes.map { it.updatedAt },
                previousEpisodeCount = novel.lastEpisodeIndex,
                newEpisodeCount = newTotalCount,
                existingLastUpdatedAt = novel.lastUpdatedAt,
                checkTimestamp = now
            )

            val updatedNovel = novel.copy(
                siteAdapterId = adapter.id,
                lastEpisodeIndex = newTotalCount,
                lastCheckedAt = now,
                lastUpdatedAt = resolvedUpdatedAt
            )
            repository.updateNovel(updatedNovel)
            repository.upsertEpisodesInTransaction(novel.id, episodesToUpsert)

            android.util.Log.d(
                "SiteAdapterManager",
                "Tail sync succeeded for ${novel.title}: page=$startPage (+${pageCount} extra), episodes=${novel.lastEpisodeIndex}->$newTotalCount"
            )
            SyncIndexOutcome(novel = updatedNovel, wasNotModified = false)
        } catch (e: Exception) {
            android.util.Log.w("SiteAdapterManager", "Tail sync error for ${novel.title}, falling back to full sync: ${e.message}")
            null
        }
    }

    /**
     * 1話の本文取得（キャッシュ優先、forceRefresh=true の場合はキャッシュを無視してサーバーから強制再キャッシュ）
     */
    suspend fun getEpisodeContent(
        novelId: Long,
        episode: Episode,
        forceRefresh: Boolean = false
    ): Result<EpisodeCacheData> = withContext(Dispatchers.IO) {
        try {
            // 0. すでに有料・閲覧制限と判明している場合（強制再確認時以外はネットワーク通信しない）
            if (!forceRefresh && episode.isLocked) {
                return@withContext Result.failure(
                    EpisodeLockedException(
                        reason = episode.lockReason ?: DEFAULT_EPISODE_LOCK_REASON,
                        sourceUrl = episode.url
                    )
                )
            }

            // 1. すでにキャッシュがあるか確認（強制再キャッシュ時はスキップ）
            if (!forceRefresh) {
                val cached = cacheManager.getEpisode(novelId, episode.episodeIndex)
                if (cached != null) {
                    return@withContext Result.success(cached)
                }
            }

            // 2. アダプターでWebから取得してキャッシュを保存（上書き）
            val adapter = getAdapterForUrl(episode.url)
                ?: return@withContext Result.failure(IllegalStateException("No adapter registered for: ${urlDomain(episode.url)}"))

            if (adapter.adapterType == "yaml") {
                val yamlAdapter = YamlJsoupAdapter(adapter.content)
                val cacheData = fetchAndCacheEpisodeYaml(novelId, episode, yamlAdapter)
                SiteSessionAlertStore.clearAlert(context, adapter.id)
                Result.success(cacheData)
            } else {
                if (forceRefresh) {
                    cacheManager.deleteEpisodeCache(novelId, episode.episodeIndex)
                }
                val jsResult = scriptEngine.executeEpisodeScript(episode.url, adapter.content)
                if (jsResult.isSuccess) {
                    val newlyCached = cacheManager.getEpisode(novelId, episode.episodeIndex)
                    if (newlyCached != null) {
                        SiteSessionAlertStore.clearAlert(context, adapter.id)
                        Result.success(newlyCached)
                    } else {
                        Result.failure(IllegalStateException("Script finished but no episode cache was created"))
                    }
                } else {
                    val err = jsResult.exceptionOrNull() ?: Exception("JS episode parse error")
                    recordSessionAlertIfNeeded(adapter, episode.url, err)
                    Result.failure(err)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            e.printStackTrace()
            getAdapterForUrl(episode.url)?.let { recordSessionAlertIfNeeded(it, episode.url, e) }
            Result.failure(e)
        }
    }

    /**
     * 本棚全作品の高速一括更新チェック（手動一括更新・定期バックグラウンド更新共通）。
     * 1. YAML に update_check (syosetu_api) を持つ作品は公式 API で 50 件ずつ一括事前照会し、変化なしは HTML 取得をスキップ
     * 2. 更新が必要な作品・他サイト作品はドメイン別に最大 4 並列で同期（同一ドメイン内は直列＋安全ウェイト）
     */
    suspend fun syncAllNovelsFast(
        onProgress: (String) -> Unit = {}
    ): BatchSyncResult = withContext(Dispatchers.IO) {
        val allNovels = repository.getAllNovels()
        if (allNovels.isEmpty()) {
            return@withContext BatchSyncResult(
                totalNovels = 0,
                checkedCount = 0,
                apiSkippedUnchangedCount = 0,
                pendingUnsupportedCount = 0,
                updatedNovels = emptyList(),
                errorCount = 0
            )
        }

        val nowDb = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
        val yamlCache = HashMap<Long, YamlJsoupAdapter>()

        data class ApiCandidate(
            val novel: Novel,
            val ncode: String,
            val endpointUrl: String,
            val batchSize: Int
        )

        data class SyncQueueItem(
            val novel: Novel,
            val syosetuMetaHint: SyosetuNovelMeta? = null
        )

        var pendingUnsupportedCount = 0
        val apiCandidates = mutableListOf<ApiCandidate>()
        val jsBatchByAdapter = LinkedHashMap<Long, Pair<SiteAdapter, MutableList<Novel>>>()
        val syncQueue = mutableListOf<SyncQueueItem>()

        for (novel in allNovels) {
            val adapter = getAdapterForUrl(novel.topUrl)
            if (adapter == null) {
                pendingUnsupportedCount++
                continue
            }

            if (adapter.adapterType == "yaml") {
                val yamlAdapter = yamlCache.getOrPut(adapter.id) { YamlJsoupAdapter(adapter.content) }
                val uc = yamlAdapter.updateCheckConfig
                if (uc != null && uc.mode == "syosetu_api") {
                    val extracted = SyosetuApiUpdateChecker.extractNcode(novel.topUrl)
                    if (extracted != null) {
                        val (ncode, isR18) = extracted
                        val endpoint = if (isR18) (uc.r18ApiUrl ?: uc.apiUrl) else uc.apiUrl
                        apiCandidates.add(
                            ApiCandidate(
                                novel = novel,
                                ncode = ncode,
                                endpointUrl = endpoint,
                                batchSize = uc.batchSize
                            )
                        )
                        continue
                    }
                }
            } else if (scriptEngine.supportsBatchPrecheck(adapter.content)) {
                val entry = jsBatchByAdapter.getOrPut(adapter.id) { adapter to mutableListOf() }
                entry.second.add(novel)
                continue
            }
            syncQueue.add(SyncQueueItem(novel = novel))
        }

        // 1. 公式 API による一括差分事前チェック
        val unchangedNovelIds = mutableListOf<Long>()
        if (apiCandidates.isNotEmpty()) {
            onProgress("公式APIで ${apiCandidates.size} 作品の更新を一括確認中...")
            val groupedByEndpoint = apiCandidates.groupBy { it.endpointUrl }

            val apiResults = coroutineScope {
                groupedByEndpoint.map { (endpointUrl, candidates) ->
                    async(Dispatchers.IO) {
                        val batchSize = candidates.first().batchSize.coerceIn(1, 500)
                        val chunkList = candidates.chunked(batchSize)
                        val localUnchanged = mutableListOf<Long>()
                        val localNeedSync = mutableListOf<SyncQueueItem>()

                        for ((chunkIdx, chunk) in chunkList.withIndex()) {
                            try {
                                val apiUrl = SyosetuApiUpdateChecker.buildBatchApiUrl(
                                    baseApiUrl = endpointUrl,
                                    ncodes = chunk.map { it.ncode }
                                )
                                val responseText = httpClient.getHtml(apiUrl)
                                val metaByNcode = SyosetuApiUpdateChecker.parseApiResponse(responseText)
                                for (item in chunk) {
                                    val meta = metaByNcode[item.ncode]
                                    if (SyosetuApiUpdateChecker.needsFullIndexSync(item.novel, meta)) {
                                        localNeedSync.add(SyncQueueItem(novel = item.novel, syosetuMetaHint = meta))
                                    } else {
                                        localUnchanged.add(item.novel.id)
                                    }
                                }
                            } catch (e: Exception) {
                                e.printStackTrace()
                                // API 障害時は安全のため通常 HTML 同期へフォールバック
                                chunk.forEach { localNeedSync.add(SyncQueueItem(novel = it.novel)) }
                            }
                            if (chunkIdx < chunkList.lastIndex) {
                                delay(400L)
                            }
                        }
                        localUnchanged to localNeedSync
                    }
                }.awaitAll()
            }

            for ((uIds, needSync) in apiResults) {
                unchangedNovelIds.addAll(uIds)
                syncQueue.addAll(needSync)
            }
        }

        // 1b. JS checkBatch 対応アダプターの汎用一括事前チェック（QuickJS）
        if (jsBatchByAdapter.isNotEmpty()) {
            for ((adapter, adapterNovels) in jsBatchByAdapter.values) {
                onProgress("一括事前確認中: ${adapter.name} (${adapterNovels.size}作品)")
                val batchRes = scriptEngine.executeBatchPrecheck(
                    urls = adapterNovels.map { it.topUrl },
                    scriptContent = adapter.content
                )
                if (batchRes.isSuccess) {
                    val returnedUrls = batchRes.getOrDefault(emptyList())
                    val changedRaw = returnedUrls.toHashSet()
                    val changedClean = returnedUrls.mapNotNull { UrlNormalizer.cleanUrl(it) }.toHashSet()
                    var changedCount = 0
                    var skippedCount = 0
                    for (novel in adapterNovels) {
                        val cleanTop = UrlNormalizer.cleanUrl(novel.topUrl)
                        val needsSync = novel.topUrl in changedRaw || (cleanTop != null && cleanTop in changedClean)
                        if (needsSync) {
                            syncQueue.add(SyncQueueItem(novel = novel))
                            changedCount++
                        } else {
                            unchangedNovelIds.add(novel.id)
                            skippedCount++
                        }
                    }
                    onProgress("一括事前確認完了: ${adapter.name} — 更新候補${changedCount}件 / スキップ${skippedCount}件")
                } else {
                    val errMsg = batchRes.exceptionOrNull()?.message ?: "不明なエラー"
                    onProgress("一括事前確認フォールバック: ${adapter.name} ($errMsg)")
                    adapterNovels.forEach { syncQueue.add(SyncQueueItem(novel = it)) }
                }
            }
        }

        if (unchangedNovelIds.isNotEmpty()) {
            repository.touchNovelsLastChecked(unchangedNovelIds, nowDb)
        }

        // 2. 更新が必要な作品・他サイト作品をドメイン別並列で同期（末尾ページ差分取得＋HTTP 304 高速スキップ対応）
        val updatedNovels = Collections.synchronizedList(mutableListOf<UpdatedNovelSummary>())
        val errorCount = AtomicInteger(0)
        val completedCount = AtomicInteger(0)
        val httpNotModifiedCount = AtomicInteger(0)
        val totalToSync = syncQueue.size

        if (totalToSync > 0) {
            val byDomain = syncQueue.groupBy { urlDomain(it.novel.topUrl).lowercase(Locale.US) }
            val domainSemaphore = Semaphore(4)

            coroutineScope {
                byDomain.values.map { domainItems ->
                    async(Dispatchers.IO) {
                        domainSemaphore.withPermit {
                            for ((idx, item) in domainItems.withIndex()) {
                                val novel = item.novel
                                val step = completedCount.incrementAndGet()
                                onProgress("更新を確認中 ($step/$totalToSync): ${novel.title}")
                                val beforeCount = novel.lastEpisodeIndex
                                val res = syncNovelIndexDetailed(
                                    topUrl = novel.topUrl,
                                    allowConditionalCache = true,
                                    syosetuMetaHint = item.syosetuMetaHint
                                )
                                var wasNotModified = false
                                if (res.isSuccess) {
                                    val outcome = res.getOrNull()
                                    wasNotModified = outcome?.wasNotModified == true
                                    if (wasNotModified) {
                                        httpNotModifiedCount.incrementAndGet()
                                    } else {
                                        val updated = outcome?.novel
                                        val afterCount = updated?.lastEpisodeIndex ?: beforeCount
                                        val diff = afterCount - beforeCount
                                        if (diff > 0) {
                                            updatedNovels.add(
                                                UpdatedNovelSummary(
                                                    novelId = novel.id,
                                                    title = updated?.title?.ifBlank { novel.title } ?: novel.title,
                                                    addedEpisodes = diff,
                                                    totalEpisodes = afterCount
                                                )
                                            )
                                        }
                                    }
                                } else {
                                    errorCount.incrementAndGet()
                                    val errMsg = res.exceptionOrNull()?.message
                                    if (!errMsg.isNullOrBlank()) {
                                        onProgress("更新失敗: ${novel.title} — $errMsg")
                                    }
                                }
                                if (idx < domainItems.lastIndex) {
                                    // 304 Not Modified の軽量応答後は 150ms、200 OK 取得後は 1000ms の安全待機
                                    delay(if (wasNotModified) 150L else 1000L)
                                }
                            }
                        }
                    }
                }.awaitAll()
            }
        }

        BatchSyncResult(
            totalNovels = allNovels.size,
            checkedCount = allNovels.size - pendingUnsupportedCount,
            apiSkippedUnchangedCount = unchangedNovelIds.size,
            httpNotModifiedCount = httpNotModifiedCount.get(),
            pendingUnsupportedCount = pendingUnsupportedCount,
            updatedNovels = updatedNovels.toList(),
            errorCount = errorCount.get()
        )
    }

    private suspend fun fetchAndCacheEpisodeYaml(
        novelId: Long,
        episode: Episode,
        yamlAdapter: YamlJsoupAdapter
    ): EpisodeCacheData {
        val html = httpClient.getHtml(episode.url, yamlAdapter.customHeaders)
        val parsedEp = yamlAdapter.parseEpisode(html, episode.url)

        if (parsedEp.isLocked) {
            val reason = parsedEp.lockReason ?: DEFAULT_EPISODE_LOCK_REASON
            cacheManager.deleteEpisodeCache(novelId, episode.episodeIndex)
            repository.markEpisodeLocked(episode.id, reason)
            throw EpisodeLockedException(reason, episode.url)
        }

        // 挿絵画像のキャッシュ処理
        var processedContentHtml = parsedEp.contentHtml
        val savedImagePaths = mutableListOf<String>()

        if (yamlAdapter.cacheImages && parsedEp.imageUrls.isNotEmpty()) {
            for (imgUrl in parsedEp.imageUrls) {
                try {
                    val imgBytes = httpClient.getBytes(imgUrl, yamlAdapter.customHeaders)
                    if (imgBytes.isNotEmpty()) {
                        val localPath = cacheManager.saveImage(novelId, imgUrl, imgBytes)
                        savedImagePaths.add(localPath)
                        // HTML内の画像URLをローカルファイルパスに差し替え
                        processedContentHtml = processedContentHtml.replace(imgUrl, "file://$localPath")
                    }
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
        }

        val cachePath = cacheManager.saveEpisode(
            novelId = novelId,
            episodeIndex = episode.episodeIndex,
            episodeTitle = parsedEp.title.ifEmpty { episode.title },
            chapterTitle = episode.chapterTitle,
            contentHtml = processedContentHtml,
            sourceUrl = episode.url,
            prevUrl = parsedEp.prevUrl,
            nextUrl = parsedEp.nextUrl,
            images = savedImagePaths
        )
        val now = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
        repository.markEpisodeCached(episode.id, cachePath, now)

        return EpisodeCacheData(
            novelId = novelId,
            episodeIndex = episode.episodeIndex,
            episodeTitle = parsedEp.title.ifEmpty { episode.title },
            chapterTitle = episode.chapterTitle,
            contentHtml = processedContentHtml,
            cachedAt = now,
            sourceUrl = episode.url,
            prevUrl = parsedEp.prevUrl,
            nextUrl = parsedEp.nextUrl,
            images = savedImagePaths
        )
    }

    /**
     * 編集中のアダプター定義を使って、DBを汚さずに一覧＋第1話本文のパースを即時テスト
     */
    suspend fun testAdapter(adapter: SiteAdapter, testUrl: String): AdapterTestResult = withContext(Dispatchers.IO) {
        try {
            if (adapter.adapterType == "yaml") {
                val yamlAdapter = YamlJsoupAdapter(adapter.content)
                val indexHtml = httpClient.getHtml(testUrl, yamlAdapter.customHeaders)
                val parsedIndex = yamlAdapter.parseIndex(indexHtml, testUrl)

                var firstEpTitle: String? = null
                var firstEpPreview: String? = null
                var firstEpLen = 0
                val firstEp = parsedIndex.episodes.firstOrNull { !it.isLocked } ?: parsedIndex.episodes.firstOrNull()
                if (firstEp != null) {
                    if (firstEp.isLocked) {
                        firstEpTitle = firstEp.title
                        firstEpPreview = "🔒 ${firstEp.lockReason ?: DEFAULT_EPISODE_LOCK_REASON}"
                    } else {
                        try {
                            val epHtml = httpClient.getHtml(firstEp.url, yamlAdapter.customHeaders)
                            val parsedEp = yamlAdapter.parseEpisode(epHtml, firstEp.url)
                            firstEpTitle = parsedEp.title.ifBlank { firstEp.title }
                            if (parsedEp.isLocked) {
                                firstEpPreview = "🔒 ${parsedEp.lockReason ?: DEFAULT_EPISODE_LOCK_REASON}"
                            } else {
                                val plain = org.jsoup.Jsoup.parse(parsedEp.contentHtml).text().trim()
                                firstEpLen = plain.length
                                firstEpPreview = if (plain.length > 140) plain.take(140) + "…" else plain
                            }
                        } catch (e: Exception) {
                            firstEpTitle = firstEp.title
                            firstEpPreview = "本文取得エラー: ${e.message}"
                        }
                    }
                }

                val lockedCount = parsedIndex.episodes.count { it.isLocked }
                val summaryMsg = if (lockedCount > 0) {
                    "パース成功（うち有料・制限 ${lockedCount}話）"
                } else {
                    "パース成功"
                }

                AdapterTestResult(
                    success = true,
                    message = summaryMsg,
                    novelTitle = parsedIndex.title,
                    author = parsedIndex.author,
                    episodeCount = parsedIndex.episodes.size,
                    sampleEpisodes = parsedIndex.episodes.take(3).map {
                        val lockTag = if (it.isLocked) " 🔒" else ""
                        "${it.episodeIndex}. ${it.title}$lockTag"
                    },
                    firstEpisodeTitle = firstEpTitle,
                    firstEpisodePreview = firstEpPreview,
                    firstEpisodeLength = firstEpLen
                )
            } else {
                val jsResult = scriptEngine.executeIndexScript(testUrl, adapter.content)
                if (jsResult.isSuccess) {
                    val novel = repository.getNovelByUrl(testUrl)
                    AdapterTestResult(
                        success = true,
                        message = "JSパース成功",
                        novelTitle = novel?.title,
                        author = novel?.author,
                        episodeCount = novel?.lastEpisodeIndex ?: 0
                    )
                } else {
                    AdapterTestResult(
                        success = false,
                        message = "JS実行エラー: ${jsResult.exceptionOrNull()?.message ?: "不明なエラー"}"
                    )
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
            AdapterTestResult(
                success = false,
                message = "エラー: ${e.message ?: e.javaClass.simpleName}"
            )
        }
    }

    private fun urlDomain(url: String): String {
        return try {
            java.net.URI(url).host ?: url
        } catch (e: Exception) {
            url
        }
    }
}
