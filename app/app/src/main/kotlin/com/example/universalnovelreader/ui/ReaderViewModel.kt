package com.example.universalnovelreader.ui

import android.app.Application
import android.net.Uri
import android.webkit.CookieManager
import androidx.compose.runtime.mutableStateMapOf
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.universalnovelreader.core.network.NativeHttpClient
import com.example.universalnovelreader.core.parser.AdapterTestResult
import com.example.universalnovelreader.core.parser.BatchSyncResult
import com.example.universalnovelreader.core.parser.EpisodeLockedException
import com.example.universalnovelreader.core.parser.SiteAdapterManager
import com.example.universalnovelreader.core.parser.UrlRegistrationResult
import com.example.universalnovelreader.data.backup.BackupManifest
import com.example.universalnovelreader.data.backup.FullBackupManager
import com.example.universalnovelreader.data.catalog.AdapterCatalogClient
import com.example.universalnovelreader.data.catalog.AdapterPackage
import com.example.universalnovelreader.data.catalog.CustomCatalogSource
import com.example.universalnovelreader.data.csv.CsvSyncManager
import com.example.universalnovelreader.data.db.NovelRepository
import com.example.universalnovelreader.data.model.Episode
import com.example.universalnovelreader.data.model.EpisodeCacheData
import com.example.universalnovelreader.data.model.Novel
import com.example.universalnovelreader.data.model.ReaderSettings
import com.example.universalnovelreader.data.model.SiteAdapter
import com.example.universalnovelreader.data.storage.ActivityLogEntry
import com.example.universalnovelreader.data.storage.ActivityLogLevel
import com.example.universalnovelreader.data.storage.ActivityLogStore
import com.example.universalnovelreader.data.storage.CacheManager
import com.example.universalnovelreader.data.storage.SiteSessionAlert
import com.example.universalnovelreader.data.storage.SiteSessionAlertStore
import com.example.universalnovelreader.data.storage.SiteSessionUrlResolver
import com.example.universalnovelreader.ui.bookshelf.BookshelfDisplayConfig
import com.example.universalnovelreader.ui.bookshelf.BookshelfDisplayPrefs
import com.example.universalnovelreader.ui.bookshelf.BookshelfSortField
import com.example.universalnovelreader.ui.bookshelf.BookshelfTab
import com.example.universalnovelreader.ui.bookshelf.SortDirection
import com.example.universalnovelreader.ui.bookshelf.TabSortOption
import com.example.universalnovelreader.worker.AutoSyncManager
import com.example.universalnovelreader.worker.AutoSyncSettings
import com.example.universalnovelreader.worker.SyncTaskCoordinator
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File

sealed class EpisodeLoadResult {
    data class Content(val data: EpisodeCacheData) : EpisodeLoadResult()
    data class Locked(val reason: String, val url: String) : EpisodeLoadResult()
    data class Error(val message: String, val url: String) : EpisodeLoadResult()
}

sealed class Screen {
    object Bookshelf : Screen()
    data class NovelDetail(val novelId: Long) : Screen()
    data class Reader(val novelId: Long, val episodeIndex: Int) : Screen()
    object Settings : Screen()
    object DefaultReaderSettings : Screen()
    object AdapterStudio : Screen()
    object AdapterMarket : Screen()
    data class AdapterEdit(val adapterId: Long? = null) : Screen()
    data class SiteBrowser(
        val adapterId: Long,
        val initialUrl: String,
        val returnTo: Screen = Screen.AdapterStudio
    ) : Screen()
    data class ActivityLog(val returnTo: Screen = Screen.Settings) : Screen()
}

class ReaderViewModel(application: Application) : AndroidViewModel(application) {
    val repository = NovelRepository(application)
    val cacheManager = CacheManager(application)
    val httpClient = NativeHttpClient(
        cookieProvider = { url ->
            runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull()
        }
    )
    val csvSyncManager = CsvSyncManager(application, repository)
    val fullBackupManager = FullBackupManager(application, repository)
    val adapterManager = SiteAdapterManager(application, repository, cacheManager, httpClient)
    val catalogClient = AdapterCatalogClient(application, httpClient)

    // ナビゲーション状態
    private val _currentScreen = MutableStateFlow<Screen>(Screen.Bookshelf)
    val currentScreen: StateFlow<Screen> = _currentScreen.asStateFlow()

    // 本棚の小説一覧
    private val _novels = MutableStateFlow<List<Novel>>(emptyList())
    val novels: StateFlow<List<Novel>> = _novels.asStateFlow()

    // 選択中小説のエピソード一覧
    private val _currentEpisodes = MutableStateFlow<List<Episode>>(emptyList())
    val currentEpisodes: StateFlow<List<Episode>> = _currentEpisodes.asStateFlow()

    // 選択中の小説
    private val _selectedNovel = MutableStateFlow<Novel?>(null)
    val selectedNovel: StateFlow<Novel?> = _selectedNovel.asStateFlow()

    // 選択中小説のアダプター（未対応時はnull）
    private val _currentAdapter = MutableStateFlow<SiteAdapter?>(null)
    val currentAdapter: StateFlow<SiteAdapter?> = _currentAdapter.asStateFlow()

    // 詳細画面（小説情報・目次・アダプター）の読み込みが完了している小説ID
    private val _loadedDetailNovelId = MutableStateFlow<Long?>(null)
    val loadedDetailNovelId: StateFlow<Long?> = _loadedDetailNovelId.asStateFlow()
    private var detailLoadJob: Job? = null

    // 登録アダプター一覧
    private val _adapters = MutableStateFlow<List<SiteAdapter>>(emptyList())
    val adapters: StateFlow<List<SiteAdapter>> = _adapters.asStateFlow()

    // リーダー設定（全体デフォルトまたはドメイン別）
    private val _readerSettings = MutableStateFlow(ReaderSettings())
    val readerSettings: StateFlow<ReaderSettings> = _readerSettings.asStateFlow()

    // アプリ全体共通テーマキー（SharedPreferences キャッシュから同期初期化し起動直後の白ちらつきを防止）
    private val _appThemeKey = MutableStateFlow<String?>(AppUiPrefs.loadAppThemeKey(application))
    val appThemeKey: StateFlow<String?> = _appThemeKey.asStateFlow()

    // 起動時の初回データ読み込み完了フラグ（本棚空表示のちらつき防止）
    private val _isInitialDataLoaded = MutableStateFlow(false)
    val isInitialDataLoaded: StateFlow<Boolean> = _isInitialDataLoaded.asStateFlow()

    // アプリ全体UI設定（共通テーマ適用・読書画面上下バー常時表示）
    private val _appUiSettings = MutableStateFlow(AppUiPrefs.load(application))
    val appUiSettings: StateFlow<AppUiSettings> = _appUiSettings.asStateFlow()

    // 定期更新設定
    private val _autoSyncSettings = MutableStateFlow(AutoSyncManager.loadSettings(application))
    val autoSyncSettings: StateFlow<AutoSyncSettings> = _autoSyncSettings.asStateFlow()

    // 本棚表示設定（タブ・タブ別の並び順）
    private val _bookshelfDisplayConfig = MutableStateFlow(BookshelfDisplayPrefs.load(application))
    val bookshelfDisplayConfig: StateFlow<BookshelfDisplayConfig> = _bookshelfDisplayConfig.asStateFlow()

    // 本棚のタブ別スクロール位置（firstVisibleItemIndex to firstVisibleItemScrollOffset）
    private val bookshelfScrollPositions = mutableMapOf<BookshelfTab, Pair<Int, Int>>()

    // 本棚のグループ折りたたみ状態（画面遷移しても維持）
    val bookshelfCollapsedGroupKeys = mutableStateMapOf<String, Boolean>()

    // 本棚の検索バー開閉・クエリ（作品から戻っても絞り込み状態を維持）
    private val _isBookshelfSearchOpen = MutableStateFlow(false)
    val isBookshelfSearchOpen: StateFlow<Boolean> = _isBookshelfSearchOpen.asStateFlow()

    private val _bookshelfSearchQuery = MutableStateFlow("")
    val bookshelfSearchQuery: StateFlow<String> = _bookshelfSearchQuery.asStateFlow()

    fun openBookshelfSearch() {
        _isBookshelfSearchOpen.value = true
    }

    fun updateBookshelfSearchQuery(query: String) {
        _bookshelfSearchQuery.value = query
    }

    fun closeBookshelfSearch() {
        _bookshelfSearchQuery.value = ""
        _isBookshelfSearchOpen.value = false
    }

    fun getBookshelfScrollPosition(tab: BookshelfTab): Pair<Int, Int> =
        bookshelfScrollPositions[tab] ?: (0 to 0)

    fun saveBookshelfScrollPosition(tab: BookshelfTab, index: Int, offset: Int) {
        bookshelfScrollPositions[tab] = index.coerceAtLeast(0) to offset.coerceAtLeast(0)
    }

    // カスタムカタログURL一覧
    private val _customCatalogSources = MutableStateFlow(catalogClient.loadCustomSources())
    val customCatalogSources: StateFlow<List<CustomCatalogSource>> = _customCatalogSources.asStateFlow()

    // キャッシュサイズ表示
    val cacheSizeText = MutableStateFlow("計算中...")

    // ローディング状態・動作ログ
    private val _localLoading = MutableStateFlow(false)
    val isLoading = MutableStateFlow(SyncTaskCoordinator.isRunning.value)
    val statusMessage = MutableStateFlow<String?>(null)
    val activityLogs: StateFlow<List<ActivityLogEntry>> = ActivityLogStore.logs
    val siteSessionAlerts: StateFlow<List<SiteSessionAlert>> = SiteSessionAlertStore.alerts

    init {
        ActivityLogStore.init(application)
        SiteSessionAlertStore.init(application)
        viewModelScope.launch {
            SyncTaskCoordinator.isRunning.collect { running ->
                isLoading.value = _localLoading.value || running
                if (!running) {
                    statusMessage.value = null
                }
            }
        }
        viewModelScope.launch {
            _localLoading.collect { local ->
                isLoading.value = local || SyncTaskCoordinator.isRunning.value
            }
        }
        viewModelScope.launch {
            val defaults = repository.getDefaultReaderSettings()
            _readerSettings.value = defaults
            _appThemeKey.value = defaults.theme
            AppUiPrefs.saveAppThemeKey(getApplication(), defaults.theme)
            _novels.value = repository.getAllNovels()
            _adapters.value = repository.getAllAdapters()
            _isInitialDataLoaded.value = true
            updateCacheSize()
        }
    }

    fun navigateTo(screen: Screen) {
        _currentScreen.value = screen
        when (screen) {
            is Screen.NovelDetail -> loadNovelDetail(screen.novelId)
            is Screen.Bookshelf -> loadBookshelf()
            is Screen.AdapterStudio -> loadAdapters()
            is Screen.AdapterMarket -> loadAdapters()
            is Screen.AdapterEdit -> loadAdapters()
            is Screen.Settings -> {
                updateCacheSize()
                loadDefaultReaderSettings()
                reloadAutoSyncSettings()
            }
            is Screen.DefaultReaderSettings -> loadDefaultReaderSettings()
            else -> {}
        }
    }

    fun loadBookshelf() {
        viewModelScope.launch {
            _novels.value = repository.getAllNovels()
        }
    }

    fun loadAdapters() {
        viewModelScope.launch {
            _adapters.value = repository.getAllAdapters()
        }
    }

    fun loadDefaultReaderSettings() {
        viewModelScope.launch {
            val defaults = repository.getDefaultReaderSettings()
            _readerSettings.value = defaults
            _appThemeKey.value = defaults.theme
            AppUiPrefs.saveAppThemeKey(getApplication(), defaults.theme)
        }
    }

    fun updateAppUiSettings(settings: AppUiSettings) {
        _appUiSettings.value = AppUiPrefs.save(getApplication(), settings)
    }

    fun clearActivityLogs() {
        ActivityLogStore.clear(getApplication())
    }

    fun reloadSiteSessionAlerts() {
        SiteSessionAlertStore.reload(getApplication())
    }

    fun clearSiteSessionAlert(adapterId: Long) {
        SiteSessionAlertStore.clearAlert(getApplication(), adapterId)
    }

    fun openSiteBrowser(
        adapter: SiteAdapter,
        returnTo: Screen,
        overrideUrl: String? = null
    ) {
        val alertSampleUrl = overrideUrl
            ?: _novels.value.let {
                siteSessionAlerts.value.firstOrNull { a -> a.adapterId == adapter.id }?.sampleUrl
            }
        val matchingNovels = _novels.value.filter { it.siteAdapterId == adapter.id }
        val initialUrl = SiteSessionUrlResolver.resolveInitialUrl(
            adapter = adapter,
            alertSampleUrl = alertSampleUrl,
            matchingNovels = matchingNovels
        )
        navigateTo(
            Screen.SiteBrowser(
                adapterId = adapter.id,
                initialUrl = initialUrl,
                returnTo = returnTo
            )
        )
    }

    fun cancelCurrentOperation(): Boolean {
        return SyncTaskCoordinator.cancelActiveTask(getApplication())
    }

    private fun recordLog(message: String, level: ActivityLogLevel = ActivityLogLevel.INFO) {
        ActivityLogStore.log(getApplication(), message, level)
    }

    fun updateCacheSize() {
        viewModelScope.launch {
            cacheSizeText.value = cacheManager.getCacheSizeFormatted()
        }
    }

    fun loadNovelDetail(novelId: Long) {
        detailLoadJob?.cancel()
        detailLoadJob = viewModelScope.launch {
            val novel = repository.getNovelById(novelId)
            val episodes = repository.getEpisodesForNovel(novelId)
            val adapter = if (novel != null) {
                repository.findAdapterForUrl(novel.topUrl)
            } else {
                null
            }
            val effectiveSettings = if (novel != null) {
                repository.getEffectiveReaderSettings(novel.siteAdapterId)
            } else {
                null
            }

            // 小説本体より先にアダプター・目次・設定を確定させ、未対応カードの一瞬表示や前作品ちらつきを防ぐ
            _currentAdapter.value = adapter
            _currentEpisodes.value = episodes
            if (effectiveSettings != null) {
                _readerSettings.value = effectiveSettings
            }
            _selectedNovel.value = novel
            _loadedDetailNovelId.value = novel?.id
        }
    }

    /**
     * URLから小説を直接登録（対応サイトは目次同期、未対応サイトは保留として仮登録）
     */
    fun registerNovelFromUrl(url: String, onComplete: ((UrlRegistrationResult) -> Unit)? = null) {
        viewModelScope.launch {
            _localLoading.value = true
            statusMessage.value = "URLを確認・目次情報を取得中..."
            recordLog("URL登録開始: $url")
            val result = adapterManager.registerOrSyncUrl(url)
            val titleLabel = result.novel?.title?.ifBlank { url } ?: url
            when (result.status) {
                com.example.universalnovelreader.core.parser.UrlRegistrationStatus.SYNCED ->
                    recordLog("URL登録完了: $titleLabel", ActivityLogLevel.SUCCESS)
                com.example.universalnovelreader.core.parser.UrlRegistrationStatus.ALREADY_EXISTS ->
                    recordLog("登録済みURL: $titleLabel")
                com.example.universalnovelreader.core.parser.UrlRegistrationStatus.PENDING_UNSUPPORTED ->
                    recordLog("未対応サイトのため保留登録: $url", ActivityLogLevel.WARN)
                com.example.universalnovelreader.core.parser.UrlRegistrationStatus.SYNC_FAILED ->
                    recordLog("URL登録失敗: $url (${result.errorMessage ?: "不明"})", ActivityLogLevel.ERROR)
            }
            loadBookshelf()
            _localLoading.value = false
            statusMessage.value = null
            onComplete?.invoke(result)
        }
    }

    /**
     * 本棚のURL一覧のみ (.txt) を SAF 保存先 URI へエクスポート
     */
    fun exportUrlList(targetUri: Uri, onComplete: (Result<Int>) -> Unit) {
        viewModelScope.launch {
            val manageGlobalLoading = !isLoading.value
            if (manageGlobalLoading) {
                _localLoading.value = true
                statusMessage.value = "URLリストを書き出し中..."
            }
            val result = csvSyncManager.exportUrlListToUri(targetUri)
            if (manageGlobalLoading) {
                _localLoading.value = false
                statusMessage.value = null
            }
            onComplete(result)
        }
    }

    /**
     * URLリスト / CSV テキストから差分取り込みと自動目次同期を実行
     */
    fun importUrlsFromText(
        rawText: String,
        onComplete: (CsvSyncManager.UrlImportSummary) -> Unit
    ) {
        if (isLoading.value) return
        SyncTaskCoordinator.launchTask(
            context = getApplication(),
            title = "URLリストを取り込み中...",
            onFinally = {
                loadBookshelf()
                statusMessage.value = null
            }
        ) { updateNotif ->
            statusMessage.value = "URLリストを解析中..."
            recordLog("URLリスト取り込みを開始")
            val summary = csvSyncManager.importUrlsAndSync(
                rawText = rawText,
                adapterManager = adapterManager
            ) { current, total, url ->
                val msg = "取り込み・同期中 ($current/$total): $url"
                statusMessage.value = msg
                recordLog(msg)
                updateNotif(msg)
            }
            recordLog(
                "URLリスト取り込み完了: 同期${summary.syncedCount}件 / 既存${summary.skippedExistingCount}件 / 保留${summary.pendingUnsupportedUrls.size}件 / 失敗${summary.failedItems.size}件",
                if (summary.failedItems.isNotEmpty()) ActivityLogLevel.WARN else ActivityLogLevel.SUCCESS
            )
            onComplete(summary)
        }
    }

    /**
     * フルバックアップ ZIP を SAF 保存先 URI へ作成
     */
    fun createFullBackup(
        targetUri: Uri,
        includeCache: Boolean,
        onComplete: (Result<BackupManifest>) -> Unit
    ) {
        viewModelScope.launch {
            _localLoading.value = true
            statusMessage.value = "フルバックアップを準備中..."
            recordLog("フルバックアップを作成開始")
            val result = fullBackupManager.createBackup(
                targetUri = targetUri,
                includeCache = includeCache
            ) { msg ->
                statusMessage.value = msg
            }
            result.onSuccess { recordLog("フルバックアップ作成完了 (${it.novelCount}作品)", ActivityLogLevel.SUCCESS) }
                .onFailure { recordLog("フルバックアップ作成失敗: ${it.message}", ActivityLogLevel.ERROR) }
            _localLoading.value = false
            statusMessage.value = null
            onComplete(result)
        }
    }

    /**
     * 復元前確認用にバックアップ ZIP のメタ情報を検査
     */
    fun inspectFullBackup(
        sourceUri: Uri,
        onComplete: (Result<BackupManifest>) -> Unit
    ) {
        viewModelScope.launch {
            _localLoading.value = true
            statusMessage.value = "バックアップファイルを確認中..."
            val result = fullBackupManager.inspectBackup(sourceUri)
            _localLoading.value = false
            statusMessage.value = null
            onComplete(result)
        }
    }

    /**
     * バックアップ ZIP から完全復元し、アプリ状態を全再読み込み
     */
    fun restoreFullBackup(
        sourceUri: Uri,
        onComplete: (Result<BackupManifest>) -> Unit
    ) {
        viewModelScope.launch {
            _localLoading.value = true
            statusMessage.value = "バックアップを復元中..."
            recordLog("バックアップ復元を開始")
            val result = fullBackupManager.restoreBackup(sourceUri) { msg ->
                statusMessage.value = msg
            }
            if (result.isSuccess) {
                _loadedDetailNovelId.value = null
                _selectedNovel.value = null
                _currentEpisodes.value = emptyList()
                _currentAdapter.value = null
                loadBookshelf()
                loadAdapters()
                loadDefaultReaderSettings()
                reloadAutoSyncSettings()
                updateCacheSize()
                recordLog("バックアップ復元完了", ActivityLogLevel.SUCCESS)
            } else {
                recordLog("バックアップ復元失敗: ${result.exceptionOrNull()?.message}", ActivityLogLevel.ERROR)
            }
            _localLoading.value = false
            statusMessage.value = null
            onComplete(result)
        }
    }

    /**
     * 特定の小説の目次を再チェック
     */
    fun refreshNovelIndex(novel: Novel) {
        if (isLoading.value) return
        SyncTaskCoordinator.launchTask(
            context = getApplication(),
            title = "目次を更新中: ${novel.title}",
            onFinally = {
                loadNovelDetail(novel.id)
                loadBookshelf()
                updateCacheSize()
                statusMessage.value = null
            }
        ) { updateNotif ->
            statusMessage.value = "目次を更新中..."
            recordLog("目次更新開始: ${novel.title}")
            updateNotif(novel.title)
            val beforeCount = novel.lastEpisodeIndex
            val res = adapterManager.syncNovelIndex(novel.topUrl)
            res.onSuccess { updated ->
                val diff = updated.lastEpisodeIndex - beforeCount
                val detail = if (diff > 0) "+${diff}話（全${updated.lastEpisodeIndex}話）" else "変化なし（全${updated.lastEpisodeIndex}話）"
                recordLog("目次更新完了: ${updated.title} — $detail", ActivityLogLevel.SUCCESS)
            }.onFailure { err ->
                recordLog("目次更新失敗: ${novel.title} (${err.message ?: "不明"})", ActivityLogLevel.ERROR)
            }
        }
    }

    /**
     * 本棚全作品の高速一括更新チェック（公式API・JS checkBatch一括差分チェック＋ドメイン別並列同期）
     */
    fun refreshAllNovels(onComplete: ((BatchSyncResult) -> Unit)? = null) {
        if (isLoading.value) return
        SyncTaskCoordinator.launchTask(
            context = getApplication(),
            title = "本棚を一括更新中...",
            onFinally = {
                loadBookshelf()
                updateCacheSize()
                statusMessage.value = null
            }
        ) { updateNotif ->
            statusMessage.value = "更新チェックを準備中..."
            recordLog("本棚の一括更新チェックを開始")
            val result = adapterManager.syncAllNovelsFast { msg ->
                statusMessage.value = msg
                recordLog(msg)
                updateNotif(msg)
            }
            val totalAdded = result.updatedNovels.sumOf { it.addedEpisodes }
            val summaryMsg = buildString {
                append("一括更新完了: ${result.checkedCount}作品確認")
                if (totalAdded > 0) append(" / 新着${totalAdded}話(${result.updatedNovels.size}作品)")
                else append(" / 新着なし")
                val fast = result.apiSkippedUnchangedCount + result.httpNotModifiedCount
                if (fast > 0) append(" / 高速スキップ${fast}件")
                if (result.errorCount > 0) append(" / 失敗${result.errorCount}件")
            }
            recordLog(summaryMsg, if (result.errorCount > 0) ActivityLogLevel.WARN else ActivityLogLevel.SUCCESS)
            onComplete?.invoke(result)
        }
    }

    /**
     * エピソード本文の取得（キャッシュ優先、forceRefresh=true で強制再キャッシュ）
     * 有料・閲覧制限（Locked）およびエラーを型安全に返す。
     */
    suspend fun loadEpisodeContent(
        novelId: Long,
        episode: Episode,
        forceRefresh: Boolean = false
    ): EpisodeLoadResult {
        val result = adapterManager.getEpisodeContent(novelId, episode, forceRefresh)
        return result.fold(
            onSuccess = { data ->
                repository.updateNovelLastRead(novelId, episode.id)
                val current = _selectedNovel.value
                if (current != null && current.id == novelId && current.lastReadEpisodeId != episode.id) {
                    _selectedNovel.value = current.copy(lastReadEpisodeId = episode.id)
                }
                if (forceRefresh || episode.isLocked || episode.cachedAt == null) {
                    _currentEpisodes.value = repository.getEpisodesForNovel(novelId)
                    updateCacheSize()
                }
                EpisodeLoadResult.Content(data)
            },
            onFailure = { ex ->
                if (ex is EpisodeLockedException) {
                    _currentEpisodes.value = repository.getEpisodesForNovel(novelId)
                    updateCacheSize()
                    EpisodeLoadResult.Locked(reason = ex.reason, url = ex.sourceUrl)
                } else {
                    EpisodeLoadResult.Error(
                        message = ex.message ?: "本文の取得に失敗しました",
                        url = episode.url
                    )
                }
            }
        )
    }

    /**
     * エピソード本文の取得（互換ラッパー）
     */
    suspend fun getEpisodeContent(
        novelId: Long,
        episode: Episode,
        forceRefresh: Boolean = false
    ): EpisodeCacheData? {
        return (loadEpisodeContent(novelId, episode, forceRefresh) as? EpisodeLoadResult.Content)?.data
    }

    /**
     * 指定作品のキャッシュのみローカルから削除する（サーバー通信なし）
     */
    fun clearNovelCache(novelId: Long, onComplete: (() -> Unit)? = null) {
        viewModelScope.launch {
            cacheManager.clearNovelCache(novelId)
            repository.clearNovelEpisodeCacheMetadata(novelId)
            updateCacheSize()
            if (_selectedNovel.value?.id == novelId) {
                loadNovelDetail(novelId)
            }
            onComplete?.invoke()
        }
    }

    /**
     * 指定 1 話のキャッシュのみローカルから削除する（サーバー通信なし）
     */
    fun clearEpisodeCache(novelId: Long, episode: Episode, onComplete: (() -> Unit)? = null) {
        viewModelScope.launch {
            cacheManager.deleteEpisodeCache(novelId, episode.episodeIndex)
            repository.clearEpisodeCacheMetadata(episode.id)
            updateCacheSize()
            if (_selectedNovel.value?.id == novelId) {
                loadNovelDetail(novelId)
            }
            onComplete?.invoke()
        }
    }

    /**
     * 指定作品の読書履歴（最終読書日時・前回話・既読状態・スクロール位置）をリセットする。
     * 保存済みキャッシュと本棚登録はそのまま残す。
     */
    fun clearNovelReadingHistory(novelId: Long, onComplete: (() -> Unit)? = null) {
        viewModelScope.launch {
            val novelTitle = _novels.value.firstOrNull { it.id == novelId }?.title
                ?: _selectedNovel.value?.takeIf { it.id == novelId }?.title
            repository.clearNovelReadingHistory(novelId)
            loadBookshelf()
            if (_selectedNovel.value?.id == novelId) {
                loadNovelDetail(novelId)
            }
            recordLog("読書履歴を削除: ${novelTitle ?: "ID=$novelId"}")
            onComplete?.invoke()
        }
    }

    /**
     * 読書位置の自動保存（スクロール停止時や画面離脱時）
     * 進行率が 0.9 (90%) 以上なら自動的に既読フラグをONにする
     */
    fun updateReadingProgress(novelId: Long, episodeId: Long, scrollProgress: Float) {
        viewModelScope.launch {
            val isRead = scrollProgress >= 0.90f
            repository.updateEpisodeScrollAndRead(episodeId, scrollProgress, isRead)
            repository.updateNovelLastRead(novelId, episodeId)
            val current = _selectedNovel.value
            if (current != null && current.id == novelId && current.lastReadEpisodeId != episodeId) {
                _selectedNovel.value = current.copy(lastReadEpisodeId = episodeId)
            }
        }
    }

    fun reloadAutoSyncSettings() {
        _autoSyncSettings.value = AutoSyncManager.loadSettings(getApplication())
    }

    fun updateAutoSyncSettings(settings: AutoSyncSettings) {
        _autoSyncSettings.value = AutoSyncManager.saveAndApply(getApplication(), settings)
    }

    fun runAutoSyncNow() {
        AutoSyncManager.enqueueImmediateSync(getApplication())
    }

    fun selectBookshelfTab(tab: BookshelfTab) {
        val updated = _bookshelfDisplayConfig.value.copy(activeTab = tab)
        _bookshelfDisplayConfig.value = BookshelfDisplayPrefs.save(getApplication(), updated)
    }

    fun selectBookshelfSortField(field: BookshelfSortField) {
        val current = _bookshelfDisplayConfig.value
        val activeTab = current.activeTab
        val existing = current.sortFor(activeTab)
        val nextOpt = if (existing.field == field) {
            existing.copy(direction = existing.direction.toggle())
        } else {
            TabSortOption(field = field, direction = field.defaultDirection)
        }
        val nextMap = current.sortByTab.toMutableMap().apply { put(activeTab, nextOpt) }
        bookshelfScrollPositions[activeTab] = 0 to 0
        _bookshelfDisplayConfig.value = BookshelfDisplayPrefs.save(
            getApplication(),
            current.copy(sortByTab = nextMap)
        )
    }

    fun setBookshelfSortDirection(direction: SortDirection) {
        val current = _bookshelfDisplayConfig.value
        val activeTab = current.activeTab
        val existing = current.sortFor(activeTab)
        if (existing.direction == direction) return
        val nextMap = current.sortByTab.toMutableMap().apply {
            put(activeTab, existing.copy(direction = direction))
        }
        bookshelfScrollPositions[activeTab] = 0 to 0
        _bookshelfDisplayConfig.value = BookshelfDisplayPrefs.save(
            getApplication(),
            current.copy(sortByTab = nextMap)
        )
    }

    fun toggleBookshelfSortDirection() {
        val current = _bookshelfDisplayConfig.value
        setBookshelfSortDirection(current.currentSort().direction.toggle())
    }

    /**
     * リーダー設定の更新
     */
    fun saveReaderSettings(settings: ReaderSettings) {
        viewModelScope.launch {
            repository.saveReaderSettings(settings)
            _readerSettings.value = settings
            // 全体デフォルト設定の変更、またはアプリ共通テーマ反映 ON のときはアプリ全体のテーマも即時連動
            if (settings.siteAdapterId == null || _appUiSettings.value.applyThemeToApp) {
                _appThemeKey.value = settings.theme
                AppUiPrefs.saveAppThemeKey(getApplication(), settings.theme)
                if (settings.siteAdapterId != null && _appUiSettings.value.applyThemeToApp) {
                    val defaults = repository.getDefaultReaderSettings()
                    if (defaults.theme != settings.theme) {
                        repository.saveReaderSettings(defaults.copy(theme = settings.theme))
                    }
                }
            }
        }
    }

    /**
     * 編集中のサイト定義を使って即時パーステストを実行（本棚DBを汚さない）
     */
    suspend fun testAdapterParse(adapter: SiteAdapter, testUrl: String): AdapterTestResult {
        return adapterManager.testAdapter(adapter, testUrl)
    }

    fun addCustomCatalogSource(name: String, url: String) {
        _customCatalogSources.value = catalogClient.addCustomSource(name, url)
    }

    fun removeCustomCatalogSource(url: String) {
        _customCatalogSources.value = catalogClient.removeCustomSource(url)
    }

    /**
     * マーケット・共有コード・ファイルから取り込んだサイト定義パッケージを保存
     */
    fun importAdapterPackage(pkg: AdapterPackage, onComplete: () -> Unit) {
        viewModelScope.launch {
            val existing = repository.getAllAdapters().firstOrNull { it.adapterId == pkg.adapterId }
            val siteAdapter = pkg.toSiteAdapter(existing)
            repository.insertOrUpdateAdapter(siteAdapter)
            repository.rebindAllNovelsToActiveAdapters()
            loadAdapters()
            loadBookshelf()
            _selectedNovel.value?.let { loadNovelDetail(it.id) }
            onComplete()
        }
    }

    /**
     * アダプターの保存（新規登録または更新）
     */
    fun saveAdapter(adapter: SiteAdapter, onComplete: () -> Unit) {
        viewModelScope.launch {
            repository.insertOrUpdateAdapter(adapter)
            repository.rebindAllNovelsToActiveAdapters()
            loadAdapters()
            loadBookshelf()
            // 選択中の小説があればアダプター情報を再取得
            _selectedNovel.value?.let { loadNovelDetail(it.id) }
            onComplete()
        }
    }

    /**
     * アダプターの有効/無効を切り替え（公式プリセット含む）し、作品の紐付けを自動更新
     */
    fun setAdapterEnabled(id: Long, enabled: Boolean, onComplete: ((Int) -> Unit)? = null) {
        viewModelScope.launch {
            val reboundCount = repository.setAdapterEnabled(id, enabled)
            if (!enabled) {
                SiteSessionAlertStore.clearAlert(getApplication(), id)
            }
            loadAdapters()
            loadBookshelf()
            _selectedNovel.value?.let { loadNovelDetail(it.id) }
            onComplete?.invoke(reboundCount)
        }
    }

    /**
     * アダプターの削除（紐付いていた作品は他に引き継げる有効定義へ自動付け替え）
     */
    fun deleteAdapter(id: Long, onComplete: ((Int) -> Unit)? = null) {
        viewModelScope.launch {
            val (deleted, reboundCount) = repository.deleteAdapter(id)
            if (deleted) {
                SiteSessionAlertStore.clearAlert(getApplication(), id)
                loadAdapters()
                loadBookshelf()
                _selectedNovel.value?.let { loadNovelDetail(it.id) }
                onComplete?.invoke(reboundCount)
            }
        }
    }

    /**
     * 小説の削除
     */
    fun deleteNovel(novelId: Long) {
        viewModelScope.launch {
            repository.deleteNovel(novelId)
            cacheManager.clearNovelCache(novelId)
            loadBookshelf()
        }
    }

    /**
     * 全キャッシュのクリア
     */
    fun clearAllCache() {
        viewModelScope.launch {
            cacheManager.clearAllCache()
            repository.clearAllEpisodeCacheMetadata()
            updateCacheSize()
            _selectedNovel.value?.let { loadNovelDetail(it.id) }
        }
    }
}
