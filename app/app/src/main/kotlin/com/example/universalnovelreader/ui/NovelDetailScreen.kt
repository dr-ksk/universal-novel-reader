package com.example.universalnovelreader.ui

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NovelDetailScreen(
    novelId: Long,
    viewModel: ReaderViewModel,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val novel by viewModel.selectedNovel.collectAsState()
    val episodes by viewModel.currentEpisodes.collectAsState()
    val adapter by viewModel.currentAdapter.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()
    val statusMessage by viewModel.statusMessage.collectAsState()
    val isRecachingAll by viewModel.isRecachingAll.collectAsState()

    var synopsisExpanded by remember { mutableStateOf(false) }
    var isAscending by remember { mutableStateOf(true) }
    var showRecacheAllDialog by remember { mutableStateOf(false) }

    val displayEpisodes = if (isAscending) episodes else episodes.reversed()
    val lockedEpisodeCount = remember(episodes) { episodes.count { it.isLocked } }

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
                title = { Text(novel?.title ?: "小説詳細", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = { viewModel.navigateTo(Screen.Bookshelf) }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "戻る")
                    }
                },
                actions = {
                    IconButton(
                        enabled = !isLoading && episodes.isNotEmpty(),
                        onClick = { showRecacheAllDialog = true }
                    ) {
                        Icon(Icons.Default.CloudSync, contentDescription = "全話強制再キャッシュ")
                    }
                    IconButton(
                        enabled = !isLoading,
                        onClick = { novel?.let { viewModel.refreshNovelIndex(it) } }
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = "目次更新")
                    }
                    IconButton(
                        enabled = !isRecachingAll,
                        onClick = {
                            viewModel.deleteNovel(novelId)
                            viewModel.navigateTo(Screen.Bookshelf)
                        }
                    ) {
                        Icon(Icons.Default.Delete, contentDescription = "小説削除")
                    }
                }
            )
        },
        modifier = modifier
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            if (isLoading && statusMessage != null) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = statusMessage ?: "",
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (isRecachingAll) {
                        TextButton(
                            onClick = { viewModel.cancelForceRecache() },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                        ) {
                            Text("中止", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }

            novel?.let { n ->
                // アダプター未登録時の案内カード（保留中）
                if (adapter == null) {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp)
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
                } else if (n.siteAdapterId == null) {
                    // 保留登録後にサイト定義が追加された場合の昇格案内カード
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp)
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

                // 小説ヘッダー情報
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
                                Text("続きを読む (第${rep.episodeIndex}話: ${rep.title})")
                            }
                        }
                    }
                }

                // 目次リストヘッダー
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

                // エピソードリスト
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)
                ) {
                    items(displayEpisodes, key = { it.id }) { ep ->
                        EpisodeItem(
                            episode = ep,
                            onClick = {
                                viewModel.navigateTo(Screen.Reader(novelId, ep.episodeIndex))
                            }
                        )
                        HorizontalDivider()
                    }
                }
            }
        }
    }

    if (showRecacheAllDialog) {
        val targetNovel = novel
        val count = episodes.size
        val approxMinutes = ((count * 2.5) / 60.0)
        val etaText = if (approxMinutes < 1.0) "約${(count * 2.5).toInt()}秒" else String.format(java.util.Locale.US, "約%.1f分", approxMinutes)
        AlertDialog(
            onDismissRequest = { showRecacheAllDialog = false },
            title = { Text("全話を強制再キャッシュ") },
            text = {
                Text(
                    text = "全 ${count} 話の本文・挿絵キャッシュをサーバーから再取得して上書きします（サーバー負荷軽減のため1話ごとに安全待機を挟みます／目安: $etaText）。\n\n実行中はいつでも「中止」できます。開始しますか？",
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showRecacheAllDialog = false
                        targetNovel?.let { n ->
                            viewModel.forceRecacheAllEpisodes(n) { res ->
                                val skippedNote = if (res.skippedLockedCount > 0) {
                                    " / 有料・制限${res.skippedLockedCount}話をスキップ"
                                } else {
                                    ""
                                }
                                val msg = if (res.stoppedReason != null) {
                                    "${res.succeededCount}/${res.totalCount}話を再キャッシュ$skippedNote（${res.stoppedReason}）"
                                } else {
                                    "全 ${res.succeededCount}/${res.totalCount} 話を強制再キャッシュしました$skippedNote"
                                }
                                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                ) {
                    Text("開始する")
                }
            },
            dismissButton = {
                TextButton(onClick = { showRecacheAllDialog = false }) { Text("キャンセル") }
            }
        )
    }
}

@Composable
fun EpisodeItem(
    episode: Episode,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 12.dp, horizontal = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            if (!episode.chapterTitle.isNullOrEmpty()) {
                Text(
                    text = episode.chapterTitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Text(
                text = "${episode.episodeIndex}. ${episode.title}",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (!episode.isRead && !episode.isLocked) FontWeight.Bold else FontWeight.Normal,
                color = if (episode.isLocked) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface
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
                // キャッシュ済みバッジ
                if (episode.cachedAt != null) {
                    Icon(
                        Icons.Default.DownloadDone,
                        contentDescription = "キャッシュ済み",
                        tint = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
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
