package com.example.universalnovelreader.data.db

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import com.example.universalnovelreader.data.model.Episode
import com.example.universalnovelreader.data.model.Novel
import com.example.universalnovelreader.data.model.ReaderSettings
import com.example.universalnovelreader.data.model.SiteAdapter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.regex.Pattern

class NovelRepository(context: Context) {
    private val appContext = context.applicationContext
    @Volatile
    private var dbHelper = DatabaseHelper(appContext)

    /**
     * バックアップ作成前に WAL ジャーナルをメイン DB ファイルへフラッシュする。
     */
    suspend fun checkpointDatabase() = withContext(Dispatchers.IO) {
        try {
            val db = dbHelper.writableDatabase
            db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { cursor ->
                cursor.moveToFirst()
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    /**
     * バックアップ復元前に DB 接続を安全にクローズする。
     */
    suspend fun closeDatabase() = withContext(Dispatchers.IO) {
        dbHelper.close()
    }

    /**
     * バックアップ復元後に DB ヘルパーを再生成し、スキーマ互換性を確認する。
     */
    suspend fun reopenDatabase() = withContext(Dispatchers.IO) {
        dbHelper.close()
        dbHelper = DatabaseHelper(appContext)
        // 読み書きオープンして必要に応じて onUpgrade を走らせる
        dbHelper.writableDatabase
    }

    /**
     * バックアップ用メタ情報カウントを取得する。
     */
    suspend fun getDatabaseCounts(): Triple<Int, Int, Int> = withContext(Dispatchers.IO) {
        val db = dbHelper.readableDatabase
        fun count(table: String): Int {
            db.rawQuery("SELECT COUNT(*) FROM $table", null).use { c ->
                return if (c.moveToFirst()) c.getInt(0) else 0
            }
        }
        Triple(
            count(DatabaseHelper.TABLE_NOVELS),
            count(DatabaseHelper.TABLE_EPISODES),
            count(DatabaseHelper.TABLE_SITE_ADAPTERS)
        )
    }

    /**
     * 全エピソードのキャッシュ済みフラグをクリアする（キャッシュ無しバックアップ復元時／全キャッシュ削除時用）。
     */
    suspend fun clearAllEpisodeCacheMetadata() = withContext(Dispatchers.IO) {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            putNull("cached_at")
            putNull("cache_file_path")
        }
        db.update(DatabaseHelper.TABLE_EPISODES, values, null, null)
    }

    /**
     * 指定作品の全エピソードのキャッシュ済みフラグをクリアする。
     */
    suspend fun clearNovelEpisodeCacheMetadata(novelId: Long) = withContext(Dispatchers.IO) {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            putNull("cached_at")
            putNull("cache_file_path")
        }
        db.update(DatabaseHelper.TABLE_EPISODES, values, "novel_id = ?", arrayOf(novelId.toString()))
    }

    /**
     * 指定 1 話のキャッシュ済みフラグをクリアする。
     */
    suspend fun clearEpisodeCacheMetadata(episodeId: Long) = withContext(Dispatchers.IO) {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            putNull("cached_at")
            putNull("cache_file_path")
        }
        db.update(DatabaseHelper.TABLE_EPISODES, values, "id = ?", arrayOf(episodeId.toString()))
    }

    // --- Site Adapters ---

    suspend fun getAllAdapters(): List<SiteAdapter> = withContext(Dispatchers.IO) {
        val db = dbHelper.readableDatabase
        val list = mutableListOf<SiteAdapter>()
        db.rawQuery("SELECT * FROM ${DatabaseHelper.TABLE_SITE_ADAPTERS} ORDER BY id ASC", null).use { cursor ->
            while (cursor.moveToNext()) {
                list.add(cursorToAdapter(cursor))
            }
        }
        list
    }

    suspend fun getAdapterById(id: Long): SiteAdapter? = withContext(Dispatchers.IO) {
        val db = dbHelper.readableDatabase
        db.rawQuery("SELECT * FROM ${DatabaseHelper.TABLE_SITE_ADAPTERS} WHERE id = ?", arrayOf(id.toString())).use { cursor ->
            if (cursor.moveToFirst()) cursorToAdapter(cursor) else null
        }
    }

    suspend fun findAdapterForUrl(url: String): SiteAdapter? = withContext(Dispatchers.IO) {
        // 有効なサイト定義のみを対象に、カスタム/野良定義をプリセットより優先（新しい導入順）
        val adapters = getAllAdapters()
            .filter { it.isEnabled }
            .sortedWith(compareBy<SiteAdapter> { it.isBuiltin }.thenByDescending { it.id })
        adapters.firstOrNull { adapter ->
            try {
                Pattern.compile(adapter.domainPattern).matcher(url).find()
            } catch (e: Exception) {
                false
            }
        }
    }

    suspend fun insertOrUpdateAdapter(adapter: SiteAdapter): Long = withContext(Dispatchers.IO) {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("adapter_id", adapter.adapterId)
            put("name", adapter.name)
            put("domain_pattern", adapter.domainPattern)
            put("adapter_type", adapter.adapterType)
            put("content", adapter.content)
            put("custom_css", adapter.customCss)
            put("version", adapter.version)
            put("is_builtin", if (adapter.isBuiltin) 1 else 0)
            put("is_enabled", if (adapter.isEnabled) 1 else 0)
        }
        // 既存レコードは UPDATE して外部キー (novels.site_adapter_id ON DELETE RESTRICT) の衝突を回避
        if (adapter.id > 0) {
            val updated = db.update(
                DatabaseHelper.TABLE_SITE_ADAPTERS,
                values,
                "id = ?",
                arrayOf(adapter.id.toString())
            )
            if (updated > 0) return@withContext adapter.id
        }
        val updatedByKey = db.update(
            DatabaseHelper.TABLE_SITE_ADAPTERS,
            values,
            "adapter_id = ?",
            arrayOf(adapter.adapterId)
        )
        if (updatedByKey > 0) {
            return@withContext adapter.id
        }
        db.insert(DatabaseHelper.TABLE_SITE_ADAPTERS, null, values)
    }

    /**
     * サイト定義の有効/無効を切り替え（公式プリセットも対象）、
     * 本棚の全作品について他に引き継げる有効な定義を再検索して紐付けを更新する。
     * @return 紐付けが変更された作品数
     */
    suspend fun setAdapterEnabled(id: Long, enabled: Boolean): Int = withContext(Dispatchers.IO) {
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            val values = ContentValues().apply {
                put("is_enabled", if (enabled) 1 else 0)
            }
            db.update(
                DatabaseHelper.TABLE_SITE_ADAPTERS,
                values,
                "id = ?",
                arrayOf(id.toString())
            )
            val rebound = rebindAllNovelsToActiveAdaptersInternal(db, excludeAdapterId = null)
            db.setTransactionSuccessful()
            rebound
        } finally {
            db.endTransaction()
        }
    }

    /**
     * サイト定義を削除する前に、紐付いていた作品の site_adapter_id を
     * 他の有効な引き継ぎ先定義（なければ NULL = 保留）へ自動更新してから安全に削除する。
     * @return Pair(削除成功したか, 紐付け変更された作品数)
     */
    suspend fun deleteAdapter(id: Long): Pair<Boolean, Int> = withContext(Dispatchers.IO) {
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            val rebound = rebindAllNovelsToActiveAdaptersInternal(db, excludeAdapterId = id)
            val deleted = db.delete(
                DatabaseHelper.TABLE_SITE_ADAPTERS,
                "id = ? AND is_builtin = 0",
                arrayOf(id.toString())
            ) > 0
            if (deleted) {
                db.setTransactionSuccessful()
            }
            deleted to if (deleted) rebound else 0
        } finally {
            db.endTransaction()
        }
    }

    /**
     * 現在の有効なサイト定義一覧に基づき、全作品の site_adapter_id を最新の優先定義へ再紐付けする。
     */
    suspend fun rebindAllNovelsToActiveAdapters(): Int = withContext(Dispatchers.IO) {
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            val rebound = rebindAllNovelsToActiveAdaptersInternal(db, excludeAdapterId = null)
            db.setTransactionSuccessful()
            rebound
        } finally {
            db.endTransaction()
        }
    }

    private fun rebindAllNovelsToActiveAdaptersInternal(
        db: android.database.sqlite.SQLiteDatabase,
        excludeAdapterId: Long?
    ): Int {
        val activeAdapters = mutableListOf<SiteAdapter>()
        db.rawQuery("SELECT * FROM ${DatabaseHelper.TABLE_SITE_ADAPTERS} ORDER BY id ASC", null).use { c ->
            while (c.moveToNext()) {
                val a = cursorToAdapter(c)
                if (a.isEnabled && a.id != excludeAdapterId) {
                    activeAdapters.add(a)
                }
            }
        }
        val prioritized = activeAdapters.sortedWith(
            compareBy<SiteAdapter> { it.isBuiltin }.thenByDescending { it.id }
        )
        val compiled = prioritized.mapNotNull { adapter ->
            runCatching { adapter to Pattern.compile(adapter.domainPattern) }.getOrNull()
        }

        val updates = mutableListOf<Pair<Long, Long?>>()
        db.rawQuery("SELECT id, top_url, site_adapter_id FROM ${DatabaseHelper.TABLE_NOVELS}", null).use { c ->
            while (c.moveToNext()) {
                val novelId = c.getLong(0)
                val topUrl = c.getString(1) ?: continue
                val currentAdapterId = if (!c.isNull(2)) c.getLong(2) else null
                val matchedId = compiled.firstOrNull { (_, pattern) ->
                    pattern.matcher(topUrl).find()
                }?.first?.id
                if (matchedId != currentAdapterId) {
                    updates.add(novelId to matchedId)
                }
            }
        }

        for ((novelId, newAdapterId) in updates) {
            val cv = ContentValues().apply {
                if (newAdapterId != null) put("site_adapter_id", newAdapterId) else putNull("site_adapter_id")
            }
            db.update(DatabaseHelper.TABLE_NOVELS, cv, "id = ?", arrayOf(novelId.toString()))
        }
        return updates.size
    }

    // --- Reader Settings (全体デフォルト ＆ ドメイン別上書き) ---

    suspend fun getEffectiveReaderSettings(siteAdapterId: Long?): ReaderSettings = withContext(Dispatchers.IO) {
        val db = dbHelper.readableDatabase
        val defaultSettings = getDefaultReaderSettingsInternal(db)

        if (siteAdapterId == null) {
            return@withContext defaultSettings
        }

        // ドメイン別個別設定を検索
        db.rawQuery(
            "SELECT * FROM ${DatabaseHelper.TABLE_READER_SETTINGS} WHERE site_adapter_id = ?",
            arrayOf(siteAdapterId.toString())
        ).use { cursor ->
            if (cursor.moveToFirst()) {
                val siteSettings = cursorToReaderSettings(cursor)
                // ドメイン固有の設定があれば上書き、未指定ならデフォルト値を継承
                return@withContext ReaderSettings(
                    id = siteSettings.id,
                    siteAdapterId = siteAdapterId,
                    theme = siteSettings.theme.ifEmpty { defaultSettings.theme },
                    writingMode = siteSettings.writingMode.ifEmpty { defaultSettings.writingMode },
                    fontFamily = if (siteSettings.fontFamily != "default") siteSettings.fontFamily else defaultSettings.fontFamily,
                    fontSize = if (siteSettings.fontSize > 0) siteSettings.fontSize else defaultSettings.fontSize,
                    lineHeight = if (siteSettings.lineHeight > 0) siteSettings.lineHeight else defaultSettings.lineHeight,
                    letterSpacing = siteSettings.letterSpacing,
                    marginHorizontal = siteSettings.marginHorizontal,
                    marginVertical = siteSettings.marginVertical,
                    customCss = siteSettings.customCss ?: defaultSettings.customCss
                )
            }
        }
        defaultSettings
    }

    suspend fun getDefaultReaderSettings(): ReaderSettings = withContext(Dispatchers.IO) {
        val db = dbHelper.readableDatabase
        getDefaultReaderSettingsInternal(db)
    }

    private fun getDefaultReaderSettingsInternal(db: android.database.sqlite.SQLiteDatabase): ReaderSettings {
        db.rawQuery(
            "SELECT * FROM ${DatabaseHelper.TABLE_READER_SETTINGS} WHERE site_adapter_id IS NULL",
            null
        ).use { cursor ->
            if (cursor.moveToFirst()) {
                return cursorToReaderSettings(cursor)
            }
        }
        return ReaderSettings()
    }

    suspend fun saveReaderSettings(settings: ReaderSettings): Long = withContext(Dispatchers.IO) {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            if (settings.siteAdapterId != null) {
                put("site_adapter_id", settings.siteAdapterId)
            } else {
                putNull("site_adapter_id")
            }
            put("theme", settings.theme)
            put("writing_mode", settings.writingMode)
            put("font_family", settings.fontFamily)
            put("font_size", settings.fontSize)
            put("line_height", settings.lineHeight)
            put("letter_spacing", settings.letterSpacing)
            put("margin_horizontal", settings.marginHorizontal)
            put("margin_vertical", settings.marginVertical)
            put("custom_css", settings.customCss)
        }

        if (settings.siteAdapterId != null) {
            db.insertWithOnConflict(
                DatabaseHelper.TABLE_READER_SETTINGS,
                null,
                values,
                android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE
            )
        } else {
            // デフォルト設定の更新
            val updated = db.update(DatabaseHelper.TABLE_READER_SETTINGS, values, "site_adapter_id IS NULL", null)
            if (updated <= 0) {
                db.insert(DatabaseHelper.TABLE_READER_SETTINGS, null, values)
            } else {
                1L
            }
        }
    }

    // --- Novels ---

    suspend fun getAllNovels(): List<Novel> = withContext(Dispatchers.IO) {
        val db = dbHelper.readableDatabase
        val list = mutableListOf<Novel>()
        val sql = """
            SELECT n.*,
                   COALESCE(r.max_read_index, 0) AS max_read_index,
                   COALESCE(l.episode_index, 0) AS last_read_ep_index
            FROM ${DatabaseHelper.TABLE_NOVELS} n
            LEFT JOIN (
                SELECT novel_id, MAX(episode_index) AS max_read_index
                FROM ${DatabaseHelper.TABLE_EPISODES}
                WHERE is_read = 1
                GROUP BY novel_id
            ) r ON r.novel_id = n.id
            LEFT JOIN ${DatabaseHelper.TABLE_EPISODES} l ON l.id = n.last_read_episode_id
            ORDER BY n.id DESC
        """.trimIndent()
        db.rawQuery(sql, null).use { cursor ->
            while (cursor.moveToNext()) {
                list.add(cursorToNovel(cursor))
            }
        }
        list
    }

    suspend fun getNovelById(id: Long): Novel? = withContext(Dispatchers.IO) {
        val db = dbHelper.readableDatabase
        db.rawQuery("SELECT * FROM ${DatabaseHelper.TABLE_NOVELS} WHERE id = ?", arrayOf(id.toString())).use { cursor ->
            if (cursor.moveToFirst()) cursorToNovel(cursor) else null
        }
    }

    suspend fun getNovelByUrl(url: String): Novel? = withContext(Dispatchers.IO) {
        val db = dbHelper.readableDatabase
        db.rawQuery("SELECT * FROM ${DatabaseHelper.TABLE_NOVELS} WHERE top_url = ?", arrayOf(url)).use { cursor ->
            if (cursor.moveToFirst()) cursorToNovel(cursor) else null
        }
    }

    /**
     * 末尾スラッシュや大文字小文字の違いを吸収して既存小説を検索する。
     */
    suspend fun findNovelByNormalizedUrl(url: String): Novel? = withContext(Dispatchers.IO) {
        getNovelByUrl(url)?.let { return@withContext it }
        val targetKey = com.example.universalnovelreader.data.csv.UrlNormalizer.canonicalKey(url)
        getAllNovels().firstOrNull { existing ->
            com.example.universalnovelreader.data.csv.UrlNormalizer.canonicalKey(existing.topUrl) == targetKey
        }
    }

    suspend fun insertNovel(novel: Novel): Long = withContext(Dispatchers.IO) {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            if (novel.siteAdapterId != null) put("site_adapter_id", novel.siteAdapterId)
            put("title", novel.title)
            put("author", novel.author)
            put("synopsis", novel.synopsis)
            put("top_url", novel.topUrl)
            put("last_episode_index", novel.lastEpisodeIndex)
            if (novel.lastCheckedAt != null) put("last_checked_at", novel.lastCheckedAt)
            if (novel.lastUpdatedAt != null) put("last_updated_at", novel.lastUpdatedAt)
            if (novel.httpEtag != null) put("http_etag", novel.httpEtag)
            if (novel.httpLastModified != null) put("http_last_modified", novel.httpLastModified)
        }
        db.insertWithOnConflict(
            DatabaseHelper.TABLE_NOVELS,
            null,
            values,
            android.database.sqlite.SQLiteDatabase.CONFLICT_IGNORE
        )
    }

    suspend fun updateNovel(novel: Novel): Int = withContext(Dispatchers.IO) {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            if (novel.siteAdapterId != null) put("site_adapter_id", novel.siteAdapterId)
            put("title", novel.title)
            put("author", novel.author)
            put("synopsis", novel.synopsis)
            put("last_episode_index", novel.lastEpisodeIndex)
            put("last_checked_at", novel.lastCheckedAt)
            if (novel.lastUpdatedAt != null) put("last_updated_at", novel.lastUpdatedAt)
            if (novel.httpEtag != null) put("http_etag", novel.httpEtag)
            if (novel.httpLastModified != null) put("http_last_modified", novel.httpLastModified)
        }
        db.update(DatabaseHelper.TABLE_NOVELS, values, "id = ?", arrayOf(novel.id.toString()))
    }

    suspend fun updateNovelLastRead(novelId: Long, episodeId: Long): Int = withContext(Dispatchers.IO) {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("last_read_episode_id", episodeId)
            put("last_read_at", java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date()))
        }
        db.update(DatabaseHelper.TABLE_NOVELS, values, "id = ?", arrayOf(novelId.toString()))
    }

    /**
     * 指定作品の読書履歴（最終読書日時・前回読んだ話・各話の既読フラグとスクロール位置）をクリアする。
     * 本棚の登録情報および保存済み本文キャッシュは保持する。
     */
    suspend fun clearNovelReadingHistory(novelId: Long) = withContext(Dispatchers.IO) {
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            val novelValues = ContentValues().apply {
                putNull("last_read_episode_id")
                putNull("last_read_at")
            }
            db.update(
                DatabaseHelper.TABLE_NOVELS,
                novelValues,
                "id = ?",
                arrayOf(novelId.toString())
            )
            val epValues = ContentValues().apply {
                put("is_read", 0)
                put("scroll_position", 0.0f)
            }
            db.update(
                DatabaseHelper.TABLE_EPISODES,
                epValues,
                "novel_id = ?",
                arrayOf(novelId.toString())
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    suspend fun touchNovelsLastChecked(novelIds: List<Long>, checkedAt: String) = withContext(Dispatchers.IO) {
        if (novelIds.isEmpty()) return@withContext
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            val values = ContentValues().apply {
                put("last_checked_at", checkedAt)
            }
            for (id in novelIds) {
                db.update(DatabaseHelper.TABLE_NOVELS, values, "id = ?", arrayOf(id.toString()))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    suspend fun deleteNovel(id: Long): Int = withContext(Dispatchers.IO) {
        val db = dbHelper.writableDatabase
        db.delete(DatabaseHelper.TABLE_NOVELS, "id = ?", arrayOf(id.toString()))
    }

    // --- Episodes ---

    suspend fun getEpisodesForNovel(novelId: Long): List<Episode> = withContext(Dispatchers.IO) {
        val db = dbHelper.readableDatabase
        val list = mutableListOf<Episode>()
        db.rawQuery(
            "SELECT * FROM ${DatabaseHelper.TABLE_EPISODES} WHERE novel_id = ? ORDER BY episode_index ASC",
            arrayOf(novelId.toString())
        ).use { cursor ->
            while (cursor.moveToNext()) {
                list.add(cursorToEpisode(cursor))
            }
        }
        list
    }

    suspend fun getEpisodeById(id: Long): Episode? = withContext(Dispatchers.IO) {
        val db = dbHelper.readableDatabase
        db.rawQuery("SELECT * FROM ${DatabaseHelper.TABLE_EPISODES} WHERE id = ?", arrayOf(id.toString())).use { cursor ->
            if (cursor.moveToFirst()) cursorToEpisode(cursor) else null
        }
    }

    suspend fun getEpisodeByUrl(url: String): Episode? = withContext(Dispatchers.IO) {
        val db = dbHelper.readableDatabase
        db.rawQuery("SELECT * FROM ${DatabaseHelper.TABLE_EPISODES} WHERE url = ?", arrayOf(url)).use { cursor ->
            if (cursor.moveToFirst()) cursorToEpisode(cursor) else null
        }
    }

    suspend fun insertOrUpdateEpisode(episode: Episode): Long = withContext(Dispatchers.IO) {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("novel_id", episode.novelId)
            put("episode_index", episode.episodeIndex)
            put("chapter_title", episode.chapterTitle)
            put("title", episode.title)
            put("url", episode.url)
            put("is_read", if (episode.isRead) 1 else 0)
            put("scroll_position", episode.scrollPosition)
            if (episode.cachedAt != null) put("cached_at", episode.cachedAt)
            if (episode.cacheFilePath != null) put("cache_file_path", episode.cacheFilePath)
            if (episode.updatedAtSite != null) put("updated_at_site", episode.updatedAtSite)
            put("is_locked", if (episode.isLocked) 1 else 0)
            if (episode.lockReason != null) put("lock_reason", episode.lockReason) else putNull("lock_reason")
        }
        db.insertWithOnConflict(
            DatabaseHelper.TABLE_EPISODES,
            null,
            values,
            android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE
        )
    }

    /**
     * 1トランザクション内でエピソード一覧を差分更新する。
     * - 既存の既読フラグ・スクロール位置・キャッシュパス・行IDを壊さずに安全に更新
     * - 変更がない行は UPDATE をスキップして高速化
     * - 戻り値: url -> episodeId のマップ
     */
    suspend fun upsertEpisodesInTransaction(
        novelId: Long,
        episodes: List<Episode>
    ): Map<String, Long> = withContext(Dispatchers.IO) {
        if (episodes.isEmpty()) return@withContext emptyMap()
        val db = dbHelper.writableDatabase
        val resultIds = LinkedHashMap<String, Long>(episodes.size)

        db.beginTransaction()
        try {
            val existingByUrl = HashMap<String, Episode>()
            db.rawQuery(
                "SELECT * FROM ${DatabaseHelper.TABLE_EPISODES} WHERE novel_id = ?",
                arrayOf(novelId.toString())
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    val ep = cursorToEpisode(cursor)
                    existingByUrl[ep.url] = ep
                }
            }

            for (incoming in episodes) {
                val existing = existingByUrl[incoming.url]
                if (existing != null) {
                    val cleanIncomingChapter = incoming.chapterTitle?.takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) }
                    val cleanExistingChapter = existing.chapterTitle?.takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) }
                    val mergedChapter = cleanIncomingChapter ?: cleanExistingChapter
                    val mergedUpdatedAt = incoming.updatedAtSite ?: existing.updatedAtSite
                    val changed = existing.episodeIndex != incoming.episodeIndex ||
                        existing.chapterTitle != mergedChapter ||
                        existing.title != incoming.title ||
                        existing.updatedAtSite != mergedUpdatedAt ||
                        existing.isLocked != incoming.isLocked ||
                        existing.lockReason != incoming.lockReason

                    if (changed) {
                        val values = ContentValues().apply {
                            put("episode_index", incoming.episodeIndex)
                            if (mergedChapter != null) put("chapter_title", mergedChapter) else putNull("chapter_title")
                            put("title", incoming.title)
                            put("updated_at_site", mergedUpdatedAt)
                            put("is_locked", if (incoming.isLocked) 1 else 0)
                            if (incoming.lockReason != null) put("lock_reason", incoming.lockReason) else putNull("lock_reason")
                        }
                        db.update(
                            DatabaseHelper.TABLE_EPISODES,
                            values,
                            "id = ?",
                            arrayOf(existing.id.toString())
                        )
                    }
                    resultIds[incoming.url] = existing.id
                } else {
                    val values = ContentValues().apply {
                        put("novel_id", novelId)
                        put("episode_index", incoming.episodeIndex)
                        put("chapter_title", incoming.chapterTitle)
                        put("title", incoming.title)
                        put("url", incoming.url)
                        put("is_read", if (incoming.isRead) 1 else 0)
                        put("scroll_position", incoming.scrollPosition)
                        if (incoming.cachedAt != null) put("cached_at", incoming.cachedAt)
                        if (incoming.cacheFilePath != null) put("cache_file_path", incoming.cacheFilePath)
                        if (incoming.updatedAtSite != null) put("updated_at_site", incoming.updatedAtSite)
                        put("is_locked", if (incoming.isLocked) 1 else 0)
                        if (incoming.lockReason != null) put("lock_reason", incoming.lockReason) else putNull("lock_reason")
                    }
                    val insertedId = db.insertWithOnConflict(
                        DatabaseHelper.TABLE_EPISODES,
                        null,
                        values,
                        android.database.sqlite.SQLiteDatabase.CONFLICT_IGNORE
                    )
                    if (insertedId > 0L) {
                        resultIds[incoming.url] = insertedId
                    } else {
                        // 他作品等で同一URLが稀に存在する場合のフォールバック
                        db.rawQuery(
                            "SELECT id FROM ${DatabaseHelper.TABLE_EPISODES} WHERE url = ?",
                            arrayOf(incoming.url)
                        ).use { c ->
                            if (c.moveToFirst()) {
                                resultIds[incoming.url] = c.getLong(0)
                            }
                        }
                    }
                }
            }

            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        resultIds
    }

    suspend fun updateEpisodeScrollAndRead(episodeId: Long, scrollPosition: Float, isRead: Boolean): Int = withContext(Dispatchers.IO) {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("scroll_position", scrollPosition)
            put("is_read", if (isRead) 1 else 0)
        }
        db.update(DatabaseHelper.TABLE_EPISODES, values, "id = ?", arrayOf(episodeId.toString()))
    }

    suspend fun markEpisodeCached(episodeId: Long, cachePath: String, cachedAt: String): Int = withContext(Dispatchers.IO) {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("cached_at", cachedAt)
            put("cache_file_path", cachePath)
            put("is_locked", 0)
            putNull("lock_reason")
        }
        db.update(DatabaseHelper.TABLE_EPISODES, values, "id = ?", arrayOf(episodeId.toString()))
    }

    suspend fun markEpisodeLocked(episodeId: Long, reason: String): Int = withContext(Dispatchers.IO) {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("is_locked", 1)
            put("lock_reason", reason)
            putNull("cached_at")
            putNull("cache_file_path")
        }
        db.update(DatabaseHelper.TABLE_EPISODES, values, "id = ?", arrayOf(episodeId.toString()))
    }

    // --- Cursor Mappers ---

    private fun cursorToAdapter(c: Cursor): SiteAdapter = SiteAdapter(
        id = c.getLong(c.getColumnIndexOrThrow("id")),
        adapterId = c.getString(c.getColumnIndexOrThrow("adapter_id")),
        name = c.getString(c.getColumnIndexOrThrow("name")),
        domainPattern = c.getString(c.getColumnIndexOrThrow("domain_pattern")),
        adapterType = c.getString(c.getColumnIndexOrThrow("adapter_type")),
        content = c.getString(c.getColumnIndexOrThrow("content")),
        customCss = if (!c.isNull(c.getColumnIndexOrThrow("custom_css"))) c.getString(c.getColumnIndexOrThrow("custom_css")) else null,
        version = c.getString(c.getColumnIndexOrThrow("version")),
        isBuiltin = c.getInt(c.getColumnIndexOrThrow("is_builtin")) == 1,
        isEnabled = c.getColumnIndex("is_enabled").let { idx -> if (idx >= 0 && !c.isNull(idx)) c.getInt(idx) == 1 else true },
        createdAt = c.getString(c.getColumnIndexOrThrow("created_at")),
        updatedAt = c.getString(c.getColumnIndexOrThrow("updated_at"))
    )

    private fun cursorToReaderSettings(c: Cursor): ReaderSettings = ReaderSettings(
        id = c.getLong(c.getColumnIndexOrThrow("id")),
        siteAdapterId = if (!c.isNull(c.getColumnIndexOrThrow("site_adapter_id"))) c.getLong(c.getColumnIndexOrThrow("site_adapter_id")) else null,
        theme = c.getString(c.getColumnIndexOrThrow("theme")),
        writingMode = c.getString(c.getColumnIndexOrThrow("writing_mode")),
        fontFamily = c.getString(c.getColumnIndexOrThrow("font_family")),
        fontSize = c.getFloat(c.getColumnIndexOrThrow("font_size")),
        lineHeight = c.getFloat(c.getColumnIndexOrThrow("line_height")),
        letterSpacing = c.getFloat(c.getColumnIndexOrThrow("letter_spacing")),
        marginHorizontal = c.getFloat(c.getColumnIndexOrThrow("margin_horizontal")),
        marginVertical = c.getFloat(c.getColumnIndexOrThrow("margin_vertical")),
        customCss = if (!c.isNull(c.getColumnIndexOrThrow("custom_css"))) c.getString(c.getColumnIndexOrThrow("custom_css")) else null
    )

    private fun cursorToNovel(c: Cursor): Novel = Novel(
        id = c.getLong(c.getColumnIndexOrThrow("id")),
        siteAdapterId = if (!c.isNull(c.getColumnIndexOrThrow("site_adapter_id"))) c.getLong(c.getColumnIndexOrThrow("site_adapter_id")) else null,
        title = c.getString(c.getColumnIndexOrThrow("title")),
        author = c.getString(c.getColumnIndexOrThrow("author")) ?: "",
        synopsis = c.getString(c.getColumnIndexOrThrow("synopsis")) ?: "",
        topUrl = c.getString(c.getColumnIndexOrThrow("top_url")),
        coverImagePath = c.getString(c.getColumnIndexOrThrow("cover_image_path")),
        lastEpisodeIndex = c.getInt(c.getColumnIndexOrThrow("last_episode_index")),
        lastReadEpisodeId = if (!c.isNull(c.getColumnIndexOrThrow("last_read_episode_id"))) c.getLong(c.getColumnIndexOrThrow("last_read_episode_id")) else null,
        lastReadAt = c.getString(c.getColumnIndexOrThrow("last_read_at")),
        lastCheckedAt = c.getString(c.getColumnIndexOrThrow("last_checked_at")),
        lastUpdatedAt = c.getColumnIndex("last_updated_at").let { idx -> if (idx >= 0 && !c.isNull(idx)) c.getString(idx) else null },
        httpEtag = c.getColumnIndex("http_etag").let { idx -> if (idx >= 0 && !c.isNull(idx)) c.getString(idx) else null },
        httpLastModified = c.getColumnIndex("http_last_modified").let { idx -> if (idx >= 0 && !c.isNull(idx)) c.getString(idx) else null },
        createdAt = c.getString(c.getColumnIndexOrThrow("created_at")),
        maxReadEpisodeIndex = c.getColumnIndex("max_read_index").let { idx -> if (idx >= 0 && !c.isNull(idx)) c.getInt(idx) else 0 },
        lastReadEpisodeIndex = c.getColumnIndex("last_read_ep_index").let { idx -> if (idx >= 0 && !c.isNull(idx)) c.getInt(idx) else 0 }
    )

    private fun cursorToEpisode(c: Cursor): Episode = Episode(
        id = c.getLong(c.getColumnIndexOrThrow("id")),
        novelId = c.getLong(c.getColumnIndexOrThrow("novel_id")),
        episodeIndex = c.getInt(c.getColumnIndexOrThrow("episode_index")),
        chapterTitle = c.getString(c.getColumnIndexOrThrow("chapter_title"))
            ?.takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) },
        title = c.getString(c.getColumnIndexOrThrow("title")),
        url = c.getString(c.getColumnIndexOrThrow("url")),
        isRead = c.getInt(c.getColumnIndexOrThrow("is_read")) == 1,
        scrollPosition = c.getFloat(c.getColumnIndexOrThrow("scroll_position")),
        cachedAt = c.getString(c.getColumnIndexOrThrow("cached_at")),
        cacheFilePath = c.getString(c.getColumnIndexOrThrow("cache_file_path")),
        updatedAtSite = c.getString(c.getColumnIndexOrThrow("updated_at_site")),
        isLocked = c.getColumnIndex("is_locked").let { idx -> idx >= 0 && c.getInt(idx) == 1 },
        lockReason = c.getColumnIndex("lock_reason").let { idx -> if (idx >= 0 && !c.isNull(idx)) c.getString(idx) else null },
        createdAt = c.getString(c.getColumnIndexOrThrow("created_at"))
    )
}
