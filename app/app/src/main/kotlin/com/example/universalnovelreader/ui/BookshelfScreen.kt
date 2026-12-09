package com.example.universalnovelreader.ui

import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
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
import com.example.universalnovelreader.core.parser.UrlRegistrationStatus
import com.example.universalnovelreader.data.model.Novel
import com.example.universalnovelreader.data.util.DateTimeNormalizer
import com.example.universalnovelreader.ui.bookshelf.BookshelfOrganizer
import com.example.universalnovelreader.ui.bookshelf.BookshelfSortField
import com.example.universalnovelreader.ui.bookshelf.BookshelfTab
import com.example.universalnovelreader.ui.bookshelf.NovelGroup
import com.example.universalnovelreader.ui.bookshelf.SortDirection
import com.example.universalnovelreader.ui.bookshelf.TabSortOption

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookshelfScreen(
    viewModel: ReaderViewModel,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val novels by viewModel.novels.collectAsState()
    val adapters by viewModel.adapters.collectAsState()
    val displayConfig by viewModel.bookshelfDisplayConfig.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()
    val statusMessage by viewModel.statusMessage.collectAsState()

    var showAddDialog by remember { mutableStateOf(false) }
    var showSortSheet by remember { mutableStateOf(false) }

    // グループごとの折りたたみ状態（true = 折りたたみ中）
    val collapsedGroupKeys = remember { mutableStateMapOf<String, Boolean>() }

    val adaptersById = remember(adapters) { adapters.associateBy { it.id } }
    val activeTab = displayConfig.activeTab
    val currentSort = displayConfig.currentSort()

    val sortedAllNovels = remember(novels, currentSort, activeTab) {
        if (activeTab == BookshelfTab.ALL) {
            BookshelfOrganizer.sortNovels(novels, currentSort)
        } else {
            emptyList()
        }
    }

    val groupedNovels = remember(novels, adaptersById, currentSort, activeTab) {
        if (activeTab != BookshelfTab.ALL) {
            BookshelfOrganizer.groupNovels(novels, activeTab, currentSort, adaptersById)
        } else {
            emptyList()
        }
    }

    val allCollapsed = remember(groupedNovels, collapsedGroupKeys.toMap()) {
        groupedNovels.isNotEmpty() && groupedNovels.all { collapsedGroupKeys[it.key] == true }
    }

    val shortSortLabel = when (currentSort.field) {
        BookshelfSortField.UPDATED_AT -> "更新日順"
        BookshelfSortField.LAST_READ -> "読書履歴順"
        BookshelfSortField.NAME -> "名前順"
        BookshelfSortField.ADDED_AT -> "追加順"
    }

    Scaffold(
        modifier = modifier
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            // 1列目: タイトルのみ
            Surface(
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "万能小説 本棚",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 4.dp)
                )
            }

            // 2列目: 追加・更新・設定・並び順・昇順/降順矢印を1列に統合
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = { showAddDialog = true },
                    modifier = Modifier.size(40.dp)
                ) {
                    Icon(Icons.Default.Add, contentDescription = "小説追加")
                }
                IconButton(
                    enabled = !isLoading,
                    onClick = {
                        viewModel.refreshAllNovels { res ->
                            val totalAdded = res.updatedNovels.sumOf { it.addedEpisodes }
                            val msg = buildString {
                                append("${res.checkedCount}作品を確認")
                                if (totalAdded > 0) {
                                    append("・新着${totalAdded}話 (${res.updatedNovels.size}作品)")
                                } else {
                                    append("・新着なし")
                                }
                                if (res.errorCount > 0) {
                                    append("・失敗${res.errorCount}件")
                                }
                            }
                            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                        }
                    },
                    modifier = Modifier.size(40.dp)
                ) {
                    Icon(Icons.Default.Sync, contentDescription = "一括更新チェック")
                }
                IconButton(
                    onClick = { viewModel.navigateTo(Screen.Settings) },
                    modifier = Modifier.size(40.dp)
                ) {
                    Icon(Icons.Default.Settings, contentDescription = "設定・データ管理")
                }

                Spacer(modifier = Modifier.weight(1f))

                // 並び順チップ（タップで詳細選択ボトムシート）
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.clickable { showSortSheet = true }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.Sort,
                            contentDescription = "並び順設定",
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                        Text(
                            text = shortSortLabel,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                    }
                }

                IconButton(
                    onClick = { viewModel.toggleBookshelfSortDirection() },
                    modifier = Modifier.size(40.dp)
                ) {
                    Icon(
                        imageVector = if (currentSort.direction == SortDirection.DESC) {
                            Icons.Default.ArrowDownward
                        } else {
                            Icons.Default.ArrowUpward
                        },
                        contentDescription = "昇順・降順を切り替え",
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            // 3列目: 本棚表示モードタブ（3種類）
            PrimaryTabRow(
                selectedTabIndex = BookshelfTab.entries.indexOf(activeTab)
            ) {
                BookshelfTab.entries.forEach { tab ->
                    Tab(
                        selected = activeTab == tab,
                        onClick = { viewModel.selectBookshelfTab(tab) },
                        text = {
                            Text(
                                text = tab.label,
                                fontWeight = if (activeTab == tab) FontWeight.Bold else FontWeight.Normal
                            )
                        }
                    )
                }
            }

            if (isLoading && statusMessage != null) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Text(
                    text = statusMessage ?: "",
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp)
                )
            }

            if (novels.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "本棚に小説がありません。\n上の「＋」ボタンからURLを登録するか、\n設定からURLリストをインポートしてください。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else if (activeTab == BookshelfTab.ALL) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(sortedAllNovels, key = { it.id }) { novel ->
                        NovelRowItem(
                            novel = novel,
                            siteName = novel.siteAdapterId?.let { adaptersById[it]?.name },
                            sortOption = currentSort,
                            showAuthor = true,
                            showSiteBadge = true,
                            onClick = { viewModel.navigateTo(Screen.NovelDetail(novel.id)) }
                        )
                        HorizontalDivider(
                            thickness = 0.5.dp,
                            color = MaterialTheme.colorScheme.outlineVariant
                        )
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize()
                ) {
                    // グループ一括開閉の控えめな行（スクロールと一緒に流れるため表示領域を圧迫しない）
                    if (groupedNovels.isNotEmpty()) {
                        item(key = "__group_toggle_all__") {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 2.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "${groupedNovels.size}グループ・計${novels.size}作品",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                TextButton(
                                    onClick = {
                                        val nextCollapsed = !allCollapsed
                                        groupedNovels.forEach { group ->
                                            collapsedGroupKeys[group.key] = nextCollapsed
                                        }
                                    },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                    modifier = Modifier.height(30.dp)
                                ) {
                                    Text(
                                        text = if (allCollapsed) "すべて開く" else "すべて閉じる",
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                }
                            }
                            HorizontalDivider(
                                thickness = 0.5.dp,
                                color = MaterialTheme.colorScheme.outlineVariant
                            )
                        }
                    }

                    groupedNovels.forEach { group ->
                        val isCollapsed = collapsedGroupKeys[group.key] == true
                        item(key = "header_${group.key}") {
                            NovelGroupHeader(
                                group = group,
                                isCollapsed = isCollapsed,
                                onToggle = { collapsedGroupKeys[group.key] = !isCollapsed }
                            )
                            HorizontalDivider(
                                thickness = 0.5.dp,
                                color = MaterialTheme.colorScheme.outlineVariant
                            )
                        }
                        if (!isCollapsed) {
                            items(group.novels, key = { "${group.key}_${it.id}" }) { novel ->
                                NovelRowItem(
                                    novel = novel,
                                    siteName = novel.siteAdapterId?.let { adaptersById[it]?.name },
                                    sortOption = currentSort,
                                    showAuthor = activeTab != BookshelfTab.BY_AUTHOR,
                                    showSiteBadge = activeTab != BookshelfTab.BY_SITE,
                                    indented = true,
                                    onClick = { viewModel.navigateTo(Screen.NovelDetail(novel.id)) }
                                )
                                HorizontalDivider(
                                    thickness = 0.5.dp,
                                    color = MaterialTheme.colorScheme.outlineVariant
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showAddDialog) {
        AddNovelDialog(
            onDismiss = { showAddDialog = false },
            onConfirm = { url ->
                showAddDialog = false
                viewModel.registerNovelFromUrl(url) { result ->
                    val message = when (result.status) {
                        UrlRegistrationStatus.SYNCED -> "「${result.novel?.title ?: "小説"}」を登録しました"
                        UrlRegistrationStatus.ALREADY_EXISTS -> "すでに本棚に登録されています"
                        UrlRegistrationStatus.PENDING_UNSUPPORTED -> "未対応サイトのため「保留」として本棚に登録しました"
                        UrlRegistrationStatus.SYNC_FAILED -> "取得に失敗しました: ${result.errorMessage ?: "不明なエラー"}"
                    }
                    Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                }
            }
        )
    }

    if (showSortSheet) {
        BookshelfSortBottomSheet(
            activeTab = activeTab,
            currentSort = currentSort,
            onDismiss = { showSortSheet = false },
            onSelectField = { field -> viewModel.selectBookshelfSortField(field) },
            onSelectDirection = { dir -> viewModel.setBookshelfSortDirection(dir) }
        )
    }
}

@Composable
private fun NovelGroupHeader(
    group: NovelGroup,
    isCollapsed: Boolean,
    onToggle: () -> Unit
) {
    val bgColor = if (group.isSpecialGroup) {
        MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.5f)
    } else {
        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)
    }
    val textColor = if (group.isSpecialGroup) {
        MaterialTheme.colorScheme.onErrorContainer
    } else {
        MaterialTheme.colorScheme.onSurface
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(bgColor)
            .clickable(onClick = onToggle)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = if (isCollapsed) Icons.Default.ChevronRight else Icons.Default.ExpandMore,
            contentDescription = if (isCollapsed) "展開" else "折りたたむ",
            tint = textColor,
            modifier = Modifier.size(18.dp)
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = "${group.title} (${group.novels.size})",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            color = textColor,
            modifier = Modifier.weight(1f)
        )
        if (!group.representativeDateLabel.isNullOrBlank()) {
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = group.representativeDateLabel,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BookshelfSortBottomSheet(
    activeTab: BookshelfTab,
    currentSort: TabSortOption,
    onDismiss: () -> Unit,
    onSelectField: (BookshelfSortField) -> Unit,
    onSelectDirection: (SortDirection) -> Unit
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "並び順の設定（${activeTab.label}タブ）",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "タブごとに別の並び順を記憶できます。" +
                    if (activeTab != BookshelfTab.ALL) "グループ順とグループ内の作品順の両方に反映されます。" else "",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(4.dp))

            BookshelfSortField.entries.forEach { field ->
                val selected = currentSort.field == field
                val subtitle = when (field) {
                    BookshelfSortField.UPDATED_AT -> "サイト更新日時（更新日がないサイトはチェック日時）"
                    BookshelfSortField.LAST_READ -> "最近読んだ作品が先頭に表示されます"
                    BookshelfSortField.NAME -> "辞書順（A→Z / あ→ん）"
                    BookshelfSortField.ADDED_AT -> "本棚に追加した日時順"
                }
                ListItem(
                    headlineContent = {
                        Text(
                            text = field.label,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
                        )
                    },
                    supportingContent = { Text(subtitle, style = MaterialTheme.typography.bodySmall) },
                    leadingContent = {
                        RadioButton(
                            selected = selected,
                            onClick = { onSelectField(field) }
                        )
                    },
                    modifier = Modifier.clickable { onSelectField(field) }
                )
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

            Text(
                text = "順序",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                val directions = if (currentSort.field == BookshelfSortField.NAME) {
                    listOf(SortDirection.ASC, SortDirection.DESC)
                } else {
                    listOf(SortDirection.DESC, SortDirection.ASC)
                }
                directions.forEach { dir ->
                    FilterChip(
                        selected = currentSort.direction == dir,
                        onClick = { onSelectDirection(dir) },
                        label = { Text(dir.labelFor(currentSort.field)) },
                        leadingIcon = if (currentSort.direction == dir) {
                            { Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                        } else {
                            null
                        },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@Composable
fun NovelRowItem(
    novel: Novel,
    siteName: String? = null,
    sortOption: TabSortOption = TabSortOption(BookshelfSortField.UPDATED_AT, SortDirection.DESC),
    showAuthor: Boolean = true,
    showSiteBadge: Boolean = true,
    indented: Boolean = false,
    onClick: () -> Unit
) {
    val isPendingUnsupported = novel.siteAdapterId == null
    val startPad = if (indented) 22.dp else 14.dp

    val dateLabel = when (sortOption.field) {
        BookshelfSortField.LAST_READ -> {
            DateTimeNormalizer.formatForDisplay(novel.lastReadAt)?.let { "読書: $it" } ?: "未読"
        }
        BookshelfSortField.ADDED_AT -> {
            DateTimeNormalizer.formatForDisplay(novel.createdAt)?.let { "追加: $it" }
        }
        else -> {
            val effective = BookshelfOrganizer.effectiveUpdatedAt(novel)
            DateTimeNormalizer.formatForDisplay(effective)?.let { "更新: $it" }
        }
    }

    val subInfoText = when {
        isPendingUnsupported -> novel.topUrl
        showAuthor && novel.author.isNotBlank() -> "${novel.author} ・ 全${novel.lastEpisodeIndex}話"
        else -> "全${novel.lastEpisodeIndex}話"
    }

    val remainingUnread = novel.remainingUnreadCount()
    val hasProgress = novel.hasReadingProgress()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(start = startPad, end = 14.dp, top = 8.dp, bottom = 8.dp)
    ) {
        // 1段目: タイトル ＋ 残り話数バッジ ＋ サイト/未対応バッジ
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = novel.title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (isPendingUnsupported) {
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "未対応・保留",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error
                )
            } else {
                if (novel.lastEpisodeIndex > 0) {
                    Spacer(modifier = Modifier.width(6.dp))
                    when {
                        hasProgress && remainingUnread > 0 -> {
                            Surface(
                                color = MaterialTheme.colorScheme.primary,
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Text(
                                    text = "残り${remainingUnread}話",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                                )
                            }
                        }
                        hasProgress && remainingUnread == 0 -> {
                            Text(
                                text = "最新済",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.outline
                            )
                        }
                        else -> {
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Text(
                                    text = "残り${remainingUnread}話",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                                )
                            }
                        }
                    }
                }
                if (showSiteBadge && !siteName.isNullOrBlank()) {
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = siteName,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(2.dp))

        // 2段目: 作者・話数（左） ＋ 更新/読書日時（右）
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = subInfoText,
                style = MaterialTheme.typography.bodySmall,
                color = if (isPendingUnsupported) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (!dateLabel.isNullOrBlank()) {
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = dateLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.outline,
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
fun AddNovelDialog(
    onDismiss: () -> Unit,
    onConfirm: (url: String) -> Unit
) {
    val context = LocalContext.current
    var inputUrl by remember { mutableStateOf("") }

    // クリップボードからURL自動取得
    LaunchedEffect(Unit) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val clipText = clipboard?.primaryClip?.getItemAt(0)?.text?.toString() ?: ""
        if (clipText.startsWith("http://") || clipText.startsWith("https://")) {
            inputUrl = clipText
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("小説URLの登録") },
        text = {
            Column {
                Text(
                    text = "小説の目次トップページURLを入力してください。\n（未対応サイトのURLも「保留」として本棚へ仮登録できます）",
                    style = MaterialTheme.typography.bodySmall
                )
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedTextField(
                    value = inputUrl,
                    onValueChange = { inputUrl = it },
                    label = { Text("URL") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(inputUrl.trim()) },
                enabled = inputUrl.isNotBlank()
            ) {
                Text("登録")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("キャンセル")
            }
        }
    )
}
