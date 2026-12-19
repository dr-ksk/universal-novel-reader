package com.example.universalnovelreader.ui

import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.universalnovelreader.core.parser.UrlRegistrationStatus
import com.example.universalnovelreader.data.model.Novel
import com.example.universalnovelreader.data.storage.SiteSessionAlert
import com.example.universalnovelreader.data.util.DateTimeNormalizer
import com.example.universalnovelreader.ui.bookshelf.BookshelfOrganizer
import com.example.universalnovelreader.ui.bookshelf.BookshelfSortField
import com.example.universalnovelreader.ui.bookshelf.BookshelfTab
import com.example.universalnovelreader.ui.bookshelf.NovelGroup
import com.example.universalnovelreader.ui.bookshelf.SortDirection
import com.example.universalnovelreader.ui.bookshelf.TabSortOption
import com.example.universalnovelreader.ui.components.LazyColumnFastScrollbar

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookshelfScreen(
    viewModel: ReaderViewModel,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val novels by viewModel.novels.collectAsState()
    val adapters by viewModel.adapters.collectAsState()
    val sessionAlerts by viewModel.siteSessionAlerts.collectAsState()
    val displayConfig by viewModel.bookshelfDisplayConfig.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()
    val isSearchOpen by viewModel.isBookshelfSearchOpen.collectAsState()
    val searchQuery by viewModel.bookshelfSearchQuery.collectAsState()
    val isFiltering = searchQuery.isNotBlank()

    var showAddDialog by remember { mutableStateOf(false) }
    var showSortSheet by remember { mutableStateOf(false) }
    var showSessionAlertsDialog by remember { mutableStateOf(false) }
    var novelPendingHistoryClear by remember { mutableStateOf<Novel?>(null) }

    val searchFocusRequester = remember { FocusRequester() }
    LaunchedEffect(isSearchOpen) {
        if (isSearchOpen && searchQuery.isEmpty()) {
            runCatching { searchFocusRequester.requestFocus() }
        }
    }

    // 検索バー展開中は Android 戻るボタンで検索を閉じる
    BackHandler(enabled = isSearchOpen) {
        focusManager.clearFocus()
        viewModel.closeBookshelfSearch()
    }

    // グループごとの折りたたみ状態（true = 折りたたみ中・画面遷移しても保持）
    val collapsedGroupKeys = viewModel.bookshelfCollapsedGroupKeys

    val adaptersById = remember(adapters) { adapters.associateBy { it.id } }
    val activeSessionAlerts = remember(sessionAlerts, adaptersById) {
        sessionAlerts.filter { adaptersById[it.adapterId]?.isEnabled == true }
    }
    val activeTab = displayConfig.activeTab
    val currentSort = displayConfig.currentSort()

    // タブごとのスクロール位置を ViewModel から即座に復元し、スクロール操作や離脱時に保存
    val listState = remember(activeTab) {
        val (savedIndex, savedOffset) = viewModel.getBookshelfScrollPosition(activeTab)
        LazyListState(
            firstVisibleItemIndex = savedIndex,
            firstVisibleItemScrollOffset = savedOffset
        )
    }
    // 検索絞り込み中は専用 ListState を使い、通常本棚のスクロール位置を壊さない
    val searchListState = remember(activeTab, searchQuery) { LazyListState() }
    val activeListState = if (isFiltering) searchListState else listState

    LaunchedEffect(activeTab, listState) {
        snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
            .collect { (idx, off) ->
                if (viewModel.bookshelfSearchQuery.value.isBlank() && viewModel.novels.value.isNotEmpty()) {
                    viewModel.saveBookshelfScrollPosition(activeTab, idx, off)
                }
            }
    }

    DisposableEffect(activeTab, listState) {
        onDispose {
            if (viewModel.bookshelfSearchQuery.value.isBlank() && viewModel.novels.value.isNotEmpty()) {
                viewModel.saveBookshelfScrollPosition(
                    activeTab,
                    listState.firstVisibleItemIndex,
                    listState.firstVisibleItemScrollOffset
                )
            }
        }
    }

    // 同じタブ内で並び順を明示的に変更したときだけ先頭へ戻す
    var lastAppliedSort by remember(activeTab) { mutableStateOf(currentSort) }
    LaunchedEffect(activeTab, currentSort) {
        if (lastAppliedSort != currentSort) {
            lastAppliedSort = currentSort
            activeListState.scrollToItem(0, 0)
        }
    }

    val filteredNovels = remember(novels, searchQuery, adaptersById) {
        BookshelfOrganizer.filterNovels(novels, searchQuery, adaptersById)
    }

    val sortedAllNovels = remember(filteredNovels, currentSort, activeTab) {
        if (activeTab == BookshelfTab.ALL) {
            BookshelfOrganizer.sortNovels(filteredNovels, currentSort)
        } else {
            emptyList()
        }
    }

    val groupedNovels = remember(filteredNovels, adaptersById, currentSort, activeTab) {
        if (activeTab != BookshelfTab.ALL) {
            BookshelfOrganizer.groupNovels(filteredNovels, activeTab, currentSort, adaptersById)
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
            // 1列目: タイトル（左） ＋ 新規追加ボタン（右）
            Surface(
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "万能小説 本棚",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = { showAddDialog = true },
                        modifier = Modifier.size(40.dp)
                    ) {
                        Icon(Icons.Default.Add, contentDescription = "小説追加")
                    }
                }
            }

            // 2列目: 左に更新・検索・設定、右に並び順・昇順/降順
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = {
                        if (isLoading) {
                            viewModel.navigateTo(Screen.ActivityLog(Screen.Bookshelf))
                        } else {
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
                        }
                    },
                    modifier = Modifier.size(38.dp)
                ) {
                    if (isLoading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp
                        )
                    } else {
                        Icon(Icons.Default.Sync, contentDescription = "一括更新チェック")
                    }
                }

                IconButton(
                    onClick = {
                        if (isSearchOpen) {
                            focusManager.clearFocus()
                            viewModel.closeBookshelfSearch()
                        } else {
                            viewModel.openBookshelfSearch()
                        }
                    },
                    modifier = Modifier.size(38.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Search,
                        contentDescription = if (isSearchOpen) "検索を閉じる" else "本棚を検索",
                        tint = if (isSearchOpen || isFiltering) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            LocalContentColor.current
                        }
                    )
                }

                IconButton(
                    onClick = { viewModel.navigateTo(Screen.Settings) },
                    modifier = Modifier.size(38.dp)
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
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            maxLines = 1
                        )
                    }
                }

                IconButton(
                    onClick = { viewModel.toggleBookshelfSortDirection() },
                    modifier = Modifier.size(38.dp)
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

            // 検索バー（虫眼鏡ボタンで開閉）
            if (isSearchOpen) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 6.dp, top = 2.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { viewModel.updateBookshelfSearchQuery(it) },
                        placeholder = {
                            Text(
                                text = "タイトル・作者などで検索",
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        leadingIcon = {
                            Icon(
                                Icons.Default.Search,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                        },
                        trailingIcon = {
                            if (searchQuery.isNotEmpty()) {
                                IconButton(
                                    onClick = { viewModel.updateBookshelfSearchQuery("") },
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(
                                        Icons.Default.Clear,
                                        contentDescription = "入力をクリア",
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .weight(1f)
                            .focusRequester(searchFocusRequester)
                    )
                    TextButton(
                        onClick = {
                            focusManager.clearFocus()
                            viewModel.closeBookshelfSearch()
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Text("閉じる")
                    }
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

            // Cookie切れ・サイト側確認が必要なサイトがあるときのみコンパクトな警告バナーを表示
            if (activeSessionAlerts.isNotEmpty()) {
                BookshelfSessionAlertBanner(
                    alerts = activeSessionAlerts,
                    onOpen = {
                        if (activeSessionAlerts.size == 1) {
                            val alert = activeSessionAlerts.first()
                            adaptersById[alert.adapterId]?.let { adapter ->
                                viewModel.openSiteBrowser(
                                    adapter = adapter,
                                    returnTo = Screen.Bookshelf,
                                    overrideUrl = alert.sampleUrl
                                )
                            }
                        } else {
                            showSessionAlertsDialog = true
                        }
                    },
                    onDismissSingle = {
                        if (activeSessionAlerts.size == 1) {
                            viewModel.clearSiteSessionAlert(activeSessionAlerts.first().adapterId)
                        } else {
                            showSessionAlertsDialog = true
                        }
                    }
                )
            }

            // 検索絞り込み中のヒット件数バー
            if (isFiltering && novels.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                        .padding(horizontal = 14.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "検索結果: ${filteredNovels.size}件 / 全${novels.size}作品",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (!isSearchOpen) {
                        Text(
                            text = "クリア",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.clickable { viewModel.closeBookshelfSearch() }
                        )
                    }
                }
                HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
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
            } else if (filteredNovels.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(24.dp)
                    ) {
                        Text(
                            text = "「${searchQuery.trim()}」に一致する作品はありません",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        TextButton(onClick = { viewModel.updateBookshelfSearchQuery("") }) {
                            Text("検索条件をクリア")
                        }
                    }
                }
            } else if (activeTab == BookshelfTab.ALL) {
                key(activeTab, isFiltering) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        LazyColumn(
                            state = activeListState,
                            modifier = Modifier.fillMaxSize()
                        ) {
                            items(sortedAllNovels, key = { it.id }) { novel ->
                                NovelRowItem(
                                    novel = novel,
                                    sortOption = currentSort,
                                    showAuthor = true,
                                    onClick = { viewModel.navigateTo(Screen.NovelDetail(novel.id)) },
                                    onLongClick = {
                                        if (novel.hasReadingHistory()) {
                                            novelPendingHistoryClear = novel
                                        } else {
                                            Toast.makeText(context, "この作品の読書履歴はありません", Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                )
                                HorizontalDivider(
                                    thickness = 0.5.dp,
                                    color = MaterialTheme.colorScheme.outlineVariant
                                )
                            }
                        }
                        LazyColumnFastScrollbar(
                            listState = activeListState,
                            bubbleLabelProvider = { idx ->
                                if (sortedAllNovels.isEmpty()) null
                                else "${(idx + 1).coerceIn(1, sortedAllNovels.size)} / ${sortedAllNovels.size}"
                            }
                        )
                    }
                }
            } else {
                key(activeTab, isFiltering) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        LazyColumn(
                            state = activeListState,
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
                                    text = "${groupedNovels.size}グループ・計${filteredNovels.size}作品",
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
                                    sortOption = currentSort,
                                    showAuthor = activeTab != BookshelfTab.BY_AUTHOR,
                                    indented = true,
                                    onClick = { viewModel.navigateTo(Screen.NovelDetail(novel.id)) },
                                    onLongClick = {
                                        if (novel.hasReadingHistory()) {
                                            novelPendingHistoryClear = novel
                                        } else {
                                            Toast.makeText(context, "この作品の読書履歴はありません", Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                )
                                HorizontalDivider(
                                    thickness = 0.5.dp,
                                    color = MaterialTheme.colorScheme.outlineVariant
                                )
                            }
                        }
                    }
                        }
                        LazyColumnFastScrollbar(
                            listState = activeListState,
                            bubbleLabelProvider = { idx ->
                                val total = activeListState.layoutInfo.totalItemsCount
                                if (total <= 0) null
                                else "${((idx.toFloat() / (total - 1).coerceAtLeast(1)) * 100f).toInt().coerceIn(0, 100)}%"
                            }
                        )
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

    if (showSessionAlertsDialog && activeSessionAlerts.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { showSessionAlertsDialog = false },
            title = { Text("確認・ログインが必要なサイト") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "更新時にCookie切れ・確認画面・ログイン要求が検知されたサイトです。ブラウザで開いて確認を完了してください。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    activeSessionAlerts.forEach { alert ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = alert.adapterName,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${alert.detectedAt} ・ ${alert.reason}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            TextButton(
                                onClick = {
                                    showSessionAlertsDialog = false
                                    adaptersById[alert.adapterId]?.let { adapter ->
                                        viewModel.openSiteBrowser(
                                            adapter = adapter,
                                            returnTo = Screen.Bookshelf,
                                            overrideUrl = alert.sampleUrl
                                        )
                                    }
                                }
                            ) {
                                Text("開く")
                            }
                            IconButton(
                                onClick = { viewModel.clearSiteSessionAlert(alert.adapterId) },
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(Icons.Default.Close, contentDescription = "閉じる", modifier = Modifier.size(16.dp))
                            }
                        }
                        HorizontalDivider()
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showSessionAlertsDialog = false }) { Text("閉じる") }
            }
        )
    }

    novelPendingHistoryClear?.let { target ->
        AlertDialog(
            onDismissRequest = { novelPendingHistoryClear = null },
            title = { Text("読書履歴を削除") },
            text = {
                Text(
                    text = "「${target.title}」の読書履歴（最終読書日時・各話の既読状態と読書位置）を削除して未読状態に戻します。\n本棚の登録や保存済みキャッシュはそのまま残ります。",
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    onClick = {
                        novelPendingHistoryClear = null
                        viewModel.clearNovelReadingHistory(target.id) {
                            Toast.makeText(context, "読書履歴を削除しました", Toast.LENGTH_SHORT).show()
                        }
                    }
                ) {
                    Text("削除する")
                }
            },
            dismissButton = {
                TextButton(onClick = { novelPendingHistoryClear = null }) {
                    Text("キャンセル")
                }
            }
        )
    }
}

@Composable
private fun BookshelfSessionAlertBanner(
    alerts: List<SiteSessionAlert>,
    onOpen: () -> Unit,
    onDismissSingle: () -> Unit
) {
    val first = alerts.firstOrNull() ?: return
    val label = if (alerts.size == 1) {
        "「${first.adapterName}」の確認・ログインが必要です"
    } else {
        "「${first.adapterName}」ほか${alerts.size - 1}サイトの確認・ログインが必要です"
    }
    Surface(
        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.85f),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.WarningAmber,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "Cookie切れや確認画面を検知 (${first.detectedAt})・タップで開く",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.85f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            TextButton(
                onClick = onOpen,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
            ) {
                Text(
                    text = if (alerts.size == 1) "開く" else "確認",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onErrorContainer
                )
            }
            IconButton(
                onClick = onDismissSingle,
                modifier = Modifier.size(32.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "警告を閉じる",
                    tint = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
    HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun NovelRowItem(
    novel: Novel,
    sortOption: TabSortOption = TabSortOption(BookshelfSortField.UPDATED_AT, SortDirection.DESC),
    showAuthor: Boolean = true,
    indented: Boolean = false,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null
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

    val authorOrUrlText = when {
        isPendingUnsupported -> "未対応・保留 ・ ${novel.topUrl}"
        showAuthor && novel.author.isNotBlank() -> novel.author
        else -> ""
    }

    val remainingUnread = novel.remainingUnreadCount()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick
            )
            .padding(start = startPad, end = 14.dp, top = 8.dp, bottom = 8.dp)
    ) {
        // 1段目: タイトルのみ（横幅を最大限確保）
        Text(
            text = novel.title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(modifier = Modifier.height(3.dp))

        // 2段目: 残り/全話数（左端固定） ＋ 作者（中央） ＋ 更新/読書日時（右端）
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (!isPendingUnsupported && novel.lastEpisodeIndex > 0) {
                Text(
                    text = "残${remainingUnread}/${novel.lastEpisodeIndex}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
                Spacer(modifier = Modifier.width(8.dp))
            }
            Text(
                text = authorOrUrlText,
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
