package com.example.universalnovelreader.ui

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.universalnovelreader.data.model.Episode
import com.example.universalnovelreader.data.model.Novel
import com.example.universalnovelreader.ui.components.LazyColumnFastScrollbar

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NovelDetailScreen(
    novelId: Long,
    viewModel: ReaderViewModel,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val rawNovel by viewModel.selectedNovel.collectAsState()
    val rawEpisodes by viewModel.currentEpisodes.collectAsState()
    val adapter by viewModel.currentAdapter.collectAsState()
    val loadedDetailNovelId by viewModel.loadedDetailNovelId.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()

    val isDetailReady = loadedDetailNovelId == novelId && rawNovel?.id == novelId
    val novel = if (isDetailReady) rawNovel else null
    val episodes = if (isDetailReady) rawEpisodes else emptyList()

    var synopsisExpanded by remember { mutableStateOf(false) }
    var isAscending by remember { mutableStateOf(true) }
    var showClearNovelCacheDialog by remember { mutableStateOf(false) }
    var showClearReadingHistoryDialog by remember { mutableStateOf(false) }
    var showDeleteNovelDialog by remember { mutableStateOf(false) }
    var episodePendingCacheClear by remember { mutableStateOf<Episode?>(null) }

    val displayEpisodes = if (isAscending) episodes else episodes.reversed()
    val lockedEpisodeCount = remember(episodes) { episodes.count { it.isLocked } }
    val cachedEpisodeCount = remember(episodes) { episodes.count { it.cachedAt != null } }
    val hasReadingHistory = remember(novel, episodes) {
        novel?.hasReadingHistory() == true || episodes.any { it.isRead || it.scrollPosition > 0f }
    }
    val lastReadEpisodeId = novel?.takeIf { it.id == novelId }?.lastReadEpisodeId
    val hasNoticeCard = novel != null && (adapter == null || novel.siteAdapterId == null)
    // LazyColumn 先頭に入るヘッダー item 数（案内カード[0/1] + 作品ヘッダー[1] + 目次ヘッダー[1]）
    val episodeStartOffset = (if (hasNoticeCard) 1 else 0) + 2

    val listState = rememberLazyListState()
    var autoScrolledLastReadId by remember(novelId) { mutableStateOf<Long?>(null) }

    // 目次を開いた瞬間に、最後に読んだ話が一番上に来る位置へ即座に移動
    LaunchedEffect(novelId, isDetailReady, lastReadEpisodeId, episodes.size, episodeStartOffset) {
        if (!isDetailReady) return@LaunchedEffect
        val targetId = lastReadEpisodeId
        if (targetId == null) {
            autoScrolledLastReadId = null
            return@LaunchedEffect
        }
        if (targetId == autoScrolledLastReadId) return@LaunchedEffect
        if (displayEpisodes.isEmpty() || displayEpisodes.first().novelId != novelId) return@LaunchedEffect
        val targetIndex = displayEpisodes.indexOfFirst { it.id == targetId }
        if (targetIndex >= 0) {
            listState.scrollToItem(episodeStartOffset + targetIndex)
            autoScrolledLastReadId = targetId
        }
    }

    // 続きを読む対象の話を特定（前回読んだ話、または最初の未読・閲覧可能話、なければ第1話）
    val resumeEpisode: Episode? = remember(novel, episodes) {
        val lastReadId = novel?.lastReadEpisodeId
        if (lastReadId != null) {
            episodes.firstOrNull { it.id == lastReadId }
        } else {
            episodes.firstOrNull { !it.isRead && !it.isLocked }
                ?: episodes.firstOrNull { !it.isLocked }
                ?: episodes.firstOrNull()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(novel?.title ?: "", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = { viewModel.navigateTo(Screen.Bookshelf) }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "戻る")
                    }
                },
                actions = {
                    IconButton(
                        onClick = {
                            if (isLoading) {
                                viewModel.navigateTo(Screen.ActivityLog(Screen.NovelDetail(novelId)))
                            } else {
                                novel?.let { viewModel.refreshNovelIndex(it) }
                            }
                        }
                    ) {
                        if (isLoading) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp
                            )
                        } else {
                            Icon(Icons.Default.Refresh, contentDescription = "目次更新")
                        }
                    }
                    IconButton(
                        enabled = !isLoading && cachedEpisodeCount > 0,
                        onClick = { showClearNovelCacheDialog = true }
                    ) {
                        Icon(Icons.Default.CleaningServices, contentDescription = "この作品のキャッシュを削除")
                    }
                    IconButton(
                        enabled = !isLoading,
                        onClick = { showDeleteNovelDialog = true }
                    ) {
                        Icon(
                            Icons.Default.Delete,
                            contentDescription = "小説削除",
                            tint = MaterialTheme.colorScheme.error
                        )
                    }
                }
            )
        },
        modifier = modifier
    ) { padding ->
        novel?.let { n ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
            ) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 16.dp)
                ) {
                // アダプター未登録時／保留昇格時の案内カード（スクロール連動）
                if (adapter == null) {
                    item(key = "__notice_card__") {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 8.dp)
                        ) {
                            Column(modifier = Modifier.padding(16.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Default.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("未対応サイト（保留中）", fontWeight = FontWeight.Bold)
                                }
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    "このURL（${n.topUrl}）に対応するサイト定義（YAML/JS）がありません。定義を追加してから目次を更新すると取得できます。",
                                    style = MaterialTheme.typography.bodySmall
                                )
                                Spacer(modifier = Modifier.height(12.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(
                                        onClick = { viewModel.navigateTo(Screen.AdapterMarket) },
                                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                                    ) {
                                        Icon(Icons.Default.Storefront, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("マーケットで探す")
                                    }
                                    OutlinedButton(
                                        onClick = { viewModel.navigateTo(Screen.AdapterStudio) }
                                    ) {
                                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("定義を作成")
                                    }
                                }
                            }
                        }
                    }
                } else if (n.siteAdapterId == null) {
                    item(key = "__notice_card__") {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 8.dp)
                        ) {
                            Column(modifier = Modifier.padding(16.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Default.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("対応するサイト定義が見つかりました", fontWeight = FontWeight.Bold)
                                }
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    "「${adapter!!.name}」を使ってタイトル・作者・目次を取得できます。",
                                    style = MaterialTheme.typography.bodySmall
                                )
                                Spacer(modifier = Modifier.height(12.dp))
                                Button(
                                    enabled = !isLoading,
                                    onClick = { viewModel.refreshNovelIndex(n) }
                                ) {
                                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("今すぐ目次を取得")
                                }
                            }
                        }
                    }
                }

                // 小説ヘッダー情報（タイトル・作者・あらすじ・「続きを読む」も一覧と一緒にスクロール）
                item(key = "__novel_header__") {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Text(
                                text = n.title,
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold
                            )
                            if (n.author.isNotEmpty()) {
                                Text(
                                    text = "作者: ${n.author}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }

                            if (n.synopsis.isNotEmpty()) {
                                Spacer(modifier = Modifier.height(8.dp))
                                Text(
                                    text = n.synopsis,
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = if (synopsisExpanded) Int.MAX_VALUE else 3,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = if (synopsisExpanded) "▲ 閉じる" else "▼ あらすじをもっと見る",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier
                                        .padding(top = 4.dp)
                                        .clickable { synopsisExpanded = !synopsisExpanded }
                                )
                            }

                            Spacer(modifier = Modifier.height(16.dp))

                            // 「続きを読む」アクションボタン
                            resumeEpisode?.let { rep ->
                                Button(
                                    onClick = {
                                        viewModel.navigateTo(Screen.Reader(novelId, rep.episodeIndex))
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Icon(Icons.Default.PlayArrow, contentDescription = null)
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "続きを読む (第${rep.episodeIndex}話: ${rep.title})",
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }

                            if (hasReadingHistory) {
                                Spacer(modifier = Modifier.height(4.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End
                                ) {
                                    TextButton(
                                        enabled = !isLoading,
                                        onClick = { showClearReadingHistoryDialog = true },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                                    ) {
                                        Icon(
                                            Icons.Default.HistoryToggleOff,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text(
                                            text = "この作品の読書履歴を削除",
                                            style = MaterialTheme.typography.labelMedium
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // 目次リストヘッダー
                item(key = "__toc_header__") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text(
                                text = "全 ${episodes.size} 話",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                            if (lockedEpisodeCount > 0) {
                                Text(
                                    text = "うち有料・閲覧制限 ${lockedEpisodeCount} 話（ダウンロード対象外）",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.tertiary
                                )
                            }
                        }
                        IconButton(onClick = { isAscending = !isAscending }) {
                            Icon(
                                Icons.AutoMirrored.Filled.Sort,
                                contentDescription = if (isAscending) "降順にする" else "昇順にする"
                            )
                        }
                    }
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                }

                // エピソードリスト
                items(displayEpisodes, key = { it.id }) { ep ->
                    Box(modifier = Modifier.padding(horizontal = 16.dp)) {
                        EpisodeItem(
                            episode = ep,
                            isLastRead = ep.id == lastReadEpisodeId,
                            onClick = {
                                viewModel.navigateTo(Screen.Reader(novelId, ep.episodeIndex))
                            },
                            onCachedBadgeClick = {
                                episodePendingCacheClear = ep
                            }
                        )
                    }
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                }
                }
                LazyColumnFastScrollbar(
                    listState = listState,
                    bubbleLabelProvider = { idx ->
                        if (idx < episodeStartOffset) {
                            "作品情報"
                        } else {
                            displayEpisodes.getOrNull(idx - episodeStartOffset)?.let { "第${it.episodeIndex}話" }
                        }
                    }
                )
            }
        }
    }

    // 作品単位のキャッシュ一括削除ダイアログ（ローカル削除のみ）
    if (showClearNovelCacheDialog) {
        AlertDialog(
            onDismissRequest = { showClearNovelCacheDialog = false },
            title = { Text("この作品のキャッシュを削除") },
            text = {
                Text(
                    text = "保存済みの本文・挿絵キャッシュ（${cachedEpisodeCount}話分）を端末から削除します。\n本棚情報や既読状態はそのまま残り、次回開いたときに最新本文を再取得します。",
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    onClick = {
                        showClearNovelCacheDialog = false
                        viewModel.clearNovelCache(novelId) {
                            Toast.makeText(context, "この作品のキャッシュを削除しました", Toast.LENGTH_SHORT).show()
                        }
                    }
                ) {
                    Text("削除する")
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearNovelCacheDialog = false }) { Text("キャンセル") }
            }
        )
    }

    // 作品単位の読書履歴削除ダイアログ
    if (showClearReadingHistoryDialog) {
        AlertDialog(
            onDismissRequest = { showClearReadingHistoryDialog = false },
            title = { Text("この作品の読書履歴を削除") },
            text = {
                Text(
                    text = "「${novel?.title ?: "この小説"}」の読書履歴（最終読書日時・各話の既読状態と読書位置）を削除して未読状態に戻します。\n本棚の登録や保存済みキャッシュはそのまま残ります。",
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    onClick = {
                        showClearReadingHistoryDialog = false
                        viewModel.clearNovelReadingHistory(novelId) {
                            Toast.makeText(context, "この作品の読書履歴を削除しました", Toast.LENGTH_SHORT).show()
                        }
                    }
                ) {
                    Text("削除する")
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearReadingHistoryDialog = false }) { Text("キャンセル") }
            }
        )
    }

    // 小説削除の確認ダイアログ（誤削除防止）
    if (showDeleteNovelDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteNovelDialog = false },
            title = { Text("本棚から小説を削除") },
            text = {
                Text(
                    text = "「${novel?.title ?: "この小説"}」を本棚から削除しますか？\n既読履歴と保存済みキャッシュもすべて削除されます。",
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    onClick = {
                        showDeleteNovelDialog = false
                        viewModel.deleteNovel(novelId)
                        viewModel.navigateTo(Screen.Bookshelf)
                    }
                ) {
                    Text("削除する")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteNovelDialog = false }) { Text("キャンセル") }
            }
        )
    }

    // 1話単位のキャッシュ削除ダイアログ（チェックマークタップ時）
    episodePendingCacheClear?.let { ep ->
        AlertDialog(
            onDismissRequest = { episodePendingCacheClear = null },
            title = { Text("この話のキャッシュを削除") },
            text = {
                Text(
                    text = "第${ep.episodeIndex}話「${ep.title}」の保存済み本文キャッシュを端末から削除します。\n次回この話を開いたときに最新本文を再取得します。",
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        episodePendingCacheClear = null
                        viewModel.clearEpisodeCache(novelId, ep) {
                            Toast.makeText(context, "第${ep.episodeIndex}話のキャッシュを削除しました", Toast.LENGTH_SHORT).show()
                        }
                    }
                ) {
                    Text("削除する")
                }
            },
            dismissButton = {
                TextButton(onClick = { episodePendingCacheClear = null }) { Text("キャンセル") }
            }
        )
    }
}

@Composable
fun EpisodeItem(
    episode: Episode,
    isLastRead: Boolean = false,
    onClick: () -> Unit,
    onCachedBadgeClick: () -> Unit = {}
) {
    val rowModifier = if (isLastRead) {
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f))
            .clickable(onClick = onClick)
            .padding(vertical = 12.dp, horizontal = 8.dp)
    } else {
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 12.dp, horizontal = 8.dp)
    }
    Row(
        modifier = rowModifier,
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            val validChapter = episode.chapterTitle?.takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) }
            if (validChapter != null) {
                Text(
                    text = validChapter,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Text(
                text = "${episode.episodeIndex}. ${episode.title}",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (isLastRead || (!episode.isRead && !episode.isLocked)) FontWeight.Bold else FontWeight.Normal,
                color = when {
                    episode.isLocked -> MaterialTheme.colorScheme.onSurfaceVariant
                    isLastRead -> MaterialTheme.colorScheme.primary
                    else -> MaterialTheme.colorScheme.onSurface
                }
            )
            if (episode.isLocked) {
                Text(
                    text = episode.lockReason ?: "有料または閲覧制限のためダウンロードできません",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.tertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            } else if (episode.updatedAtSite != null) {
                Text(
                    text = "更新: ${episode.updatedAtSite}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            if (episode.isLocked) {
                Surface(
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    shape = RoundedCornerShape(6.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Default.Lock,
                            contentDescription = "有料・閲覧制限",
                            tint = MaterialTheme.colorScheme.onTertiaryContainer,
                            modifier = Modifier.size(13.dp)
                        )
                        Spacer(modifier = Modifier.width(3.dp))
                        Text(
                            text = "有料/制限",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onTertiaryContainer
                        )
                    }
                }
            } else {
                // キャッシュ済みバッジ（タップでこの1話のキャッシュを削除）
                if (episode.cachedAt != null) {
                    IconButton(
                        onClick = onCachedBadgeClick,
                        modifier = Modifier.size(34.dp)
                    ) {
                        Icon(
                            Icons.Default.DownloadDone,
                            contentDescription = "キャッシュ済み（タップで削除）",
                            tint = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
                // 最後に読んだ話のラベル
                if (isLastRead) {
                    Surface(
                        color = MaterialTheme.colorScheme.primary,
                        shape = RoundedCornerShape(4.dp),
                        modifier = Modifier.padding(end = 6.dp)
                    ) {
                        Text(
                            text = "前回",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                        )
                    }
                }
                // 既読状態
                if (episode.isRead) {
                    Text(
                        text = "既読",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.outline
                    )
                }
            }
        }
    }
}
