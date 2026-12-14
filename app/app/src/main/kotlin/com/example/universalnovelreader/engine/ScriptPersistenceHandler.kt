package com.example.universalnovelreader.engine

import com.example.universalnovelreader.core.parser.DEFAULT_EPISODE_LOCK_REASON
import com.example.universalnovelreader.data.db.NovelRepository
import com.example.universalnovelreader.data.model.Episode
import com.example.universalnovelreader.data.model.Novel
import com.example.universalnovelreader.data.storage.CacheManager
import com.example.universalnovelreader.data.util.DateTimeNormalizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * QuickJS エンジンと WebView (AppBridge) の双方から共用する永続化ハンドラー。
 * 目次保存・末尾差分更新・変化なし記録・本文キャッシュ保存・ロック通知を一元管理する。
 */
class ScriptPersistenceHandler(
    private val repository: NovelRepository,
    private val cacheManager: CacheManager
) {
    suspend fun getNovelSummaryJson(topUrl: String): String = withContext(Dispatchers.IO) {
        try {
            val novel = repository.findNovelByNormalizedUrl(topUrl)
                ?: return@withContext """{"exists":false}"""
            val episodes = repository.getEpisodesForNovel(novel.id)
            val lastChapter = episodes.lastOrNull { !it.chapterTitle.isNullOrBlank() }?.chapterTitle ?: ""
            JSONObject().apply {
                put("exists", true)
                put("novelId", novel.id)
                put("title", novel.title)
                put("episodeCount", novel.lastEpisodeIndex)
                put("storedEpisodeCount", episodes.size)
                put("lastUpdatedAt", novel.lastUpdatedAt ?: "")
                put("lastChapter", lastChapter)
            }.toString()
        } catch (e: Exception) {
            e.printStackTrace()
            """{"exists":false}"""
        }
    }

    suspend fun isCached(episodeUrl: String): Boolean = withContext(Dispatchers.IO) {
        val ep = repository.getEpisodeByUrl(episodeUrl)
        ep?.cachedAt != null
    }

    suspend fun markIndexUnchanged(topUrl: String) = withContext(Dispatchers.IO) {
        val novel = repository.findNovelByNormalizedUrl(topUrl)
        if (novel != null) {
            val now = nowTimestamp()
            val adapter = repository.findAdapterForUrl(topUrl)
            repository.updateNovel(
                novel.copy(
                    siteAdapterId = adapter?.id ?: novel.siteAdapterId,
                    lastCheckedAt = now
                )
            )
        }
    }

    suspend fun upsertTailEpisodes(jsonString: String): String = withContext(Dispatchers.IO) {
        val json = JSONObject(jsonString)
        val topUrl = json.getString("topUrl")
        val totalCount = json.getInt("totalCount")
        val remoteLastUp = json.optString("lastUpdatedAt").takeIf { it.isNotBlank() }
        val episodesArray = json.getJSONArray("episodes")

        val novel = repository.findNovelByNormalizedUrl(topUrl)
            ?: throw IllegalStateException("Target novel not found for tail upsert")
        val adapter = repository.findAdapterForUrl(topUrl)
        val now = nowTimestamp()

        val episodesToUpsert = mutableListOf<Episode>()
        val inlineContents = mutableListOf<Triple<String, Episode, String>>()
        val epUpdatedDates = mutableListOf<String?>()
        if (remoteLastUp != null) epUpdatedDates.add(remoteLastUp)

        for (i in 0 until episodesArray.length()) {
            val epObj = episodesArray.getJSONObject(i)
            val epUrl = epObj.getString("url")
            val epTitle = epObj.getString("title")
            val epIndex = epObj.getInt("index")
            val chapter = epObj.optString("chapter").takeIf { it.isNotEmpty() }
            val updatedAt = epObj.optString("updatedAt").takeIf { it.isNotEmpty() }
            val contentHtml = epObj.optString("contentHtml").takeIf { it.isNotEmpty() }
            val isLocked = epObj.optBoolean("isLocked", false)
            val lockReason = epObj.optString("lockReason").takeIf { it.isNotEmpty() }
                ?: if (isLocked) DEFAULT_EPISODE_LOCK_REASON else null
            epUpdatedDates.add(updatedAt)
            val episode = Episode(
                novelId = novel.id,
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
        val epIdByUrl = repository.upsertEpisodesInTransaction(novel.id, episodesToUpsert)
        for ((epUrl, ep, contentHtml) in inlineContents) {
            val epId = epIdByUrl[epUrl] ?: continue
            val path = cacheManager.saveEpisode(
                novelId = novel.id,
                episodeIndex = ep.episodeIndex,
                episodeTitle = ep.title,
                chapterTitle = ep.chapterTitle,
                contentHtml = contentHtml,
                sourceUrl = epUrl
            )
            repository.markEpisodeCached(epId, path, nowTimestamp())
        }
        topUrl
    }

    suspend fun saveNovelIndex(jsonString: String): String = withContext(Dispatchers.IO) {
        val json = JSONObject(jsonString)
        val topUrl = json.getString("topUrl")
        val title = json.getString("title")
        val author = json.optString("author", "")
        val synopsis = json.optString("synopsis", "")
        val episodesArray = json.getJSONArray("episodes")

        val novel = repository.findNovelByNormalizedUrl(topUrl)
        val existingStoredCount = if (novel != null) {
            repository.getEpisodesForNovel(novel.id).size
        } else {
            0
        }
        IndexSaveGuard.requireValidIndexResult(
            hasExistingNovel = novel != null,
            existingEpisodeCount = novel?.lastEpisodeIndex ?: 0,
            existingStoredEpisodeCount = existingStoredCount,
            incomingTitle = title,
            incomingEpisodeCount = episodesArray.length()
        )
        val safeTitle = IndexSaveGuard.resolveSafeTitle(title, novel?.title)

        val adapter = repository.findAdapterForUrl(topUrl)
        val now = nowTimestamp()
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
        val novelId: Long = if (novel == null) {
            repository.insertNovel(
                Novel(
                    siteAdapterId = adapter?.id,
                    title = safeTitle,
                    author = author,
                    synopsis = synopsis,
                    topUrl = topUrl,
                    lastEpisodeIndex = episodesArray.length(),
                    lastCheckedAt = now,
                    lastUpdatedAt = resolvedUpdatedAt
                )
            )
        } else {
            repository.updateNovel(
                novel.copy(
                    siteAdapterId = adapter?.id ?: novel.siteAdapterId,
                    title = safeTitle,
                    author = author.ifEmpty { novel.author },
                    synopsis = synopsis.ifEmpty { novel.synopsis },
                    lastEpisodeIndex = episodesArray.length(),
                    lastCheckedAt = now,
                    lastUpdatedAt = resolvedUpdatedAt
                )
            )
            novel.id
        }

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
            repository.markEpisodeCached(epId, path, nowTimestamp())
        }
        topUrl
    }

    sealed class SaveEpisodeOutcome {
        data class Saved(val episodeUrl: String) : SaveEpisodeOutcome()
        data class Locked(val episodeUrl: String, val reason: String) : SaveEpisodeOutcome()
        data object Ignored : SaveEpisodeOutcome()
    }

    suspend fun saveEpisodeContent(jsonString: String): SaveEpisodeOutcome = withContext(Dispatchers.IO) {
        val json = JSONObject(jsonString)
        val episodeUrl = json.getString("episodeUrl")
        val isLocked = json.optBoolean("isLocked", false)
        if (isLocked) {
            val reason = json.optString("lockReason").takeIf { it.isNotEmpty() }
                ?: DEFAULT_EPISODE_LOCK_REASON
            markEpisodeLocked(episodeUrl, reason)
            return@withContext SaveEpisodeOutcome.Locked(episodeUrl, reason)
        }

        val episodeTitle = json.getString("episodeTitle")
        val contentHtml = json.getString("contentHtml")
        val prevUrl = json.optString("prevUrl").takeIf { it.isNotEmpty() }
        val nextUrl = json.optString("nextUrl").takeIf { it.isNotEmpty() }

        val episode = repository.getEpisodeByUrl(episodeUrl)
            ?: return@withContext SaveEpisodeOutcome.Ignored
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
        repository.markEpisodeCached(episode.id, path, nowTimestamp())
        SaveEpisodeOutcome.Saved(episodeUrl)
    }

    suspend fun markEpisodeLocked(episodeUrl: String, reason: String?): String = withContext(Dispatchers.IO) {
        val finalReason = reason?.takeIf { it.isNotBlank() } ?: DEFAULT_EPISODE_LOCK_REASON
        val episode = repository.getEpisodeByUrl(episodeUrl)
        if (episode != null) {
            cacheManager.deleteEpisodeCache(episode.novelId, episode.episodeIndex)
            repository.markEpisodeLocked(episode.id, finalReason)
        }
        finalReason
    }

    private fun nowTimestamp(): String {
        return SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
    }
}
