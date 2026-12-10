package com.example.universalnovelreader.ui

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.example.universalnovelreader.data.backup.BackupManifest
import com.example.universalnovelreader.data.csv.CsvSyncManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    viewModel: ReaderViewModel,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val cacheSize by viewModel.cacheSizeText.collectAsState()
    val defaultSettings by viewModel.readerSettings.collectAsState()
    val autoSync by viewModel.autoSyncSettings.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()
    val activityLogs by viewModel.activityLogs.collectAsState()

    var showImportTextDialog by remember { mutableStateOf(false) }
    var inputUrlText by remember { mutableStateOf("") }
    var importSummaryDialog by remember { mutableStateOf<CsvSyncManager.UrlImportSummary?>(null) }

    var showFullBackupDialog by remember { mutableStateOf(false) }
    var backupIncludeCache by remember { mutableStateOf(true) }

    var pendingRestoreTarget by remember { mutableStateOf<Pair<Uri, BackupManifest>?>(null) }

    // Android 13+ 通知権限リクエストランチャー
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (!granted) {
            Toast.makeText(context, "通知権限が拒否されました（定期更新自体は動作します）", Toast.LENGTH_SHORT).show()
        }
    }

    fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    // URLリスト (.txt) 保存先選択ランチャー (SAF)
    val urlExportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/plain")
    ) { uri ->
        uri?.let { targetUri ->
            viewModel.exportUrlList(targetUri) { res ->
                res.onSuccess { count ->
                    Toast.makeText(context, "${count}件のURLを書き出しました", Toast.LENGTH_LONG).show()
                }.onFailure { err ->
                    Toast.makeText(context, "URLリストの書き出しに失敗しました: ${err.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    // URLリスト / CSV ファイル選択ランチャー (SAF OpenDocument)
    val urlImportPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let { sourceUri ->
            scope.launch {
                try {
                    val text = withContext(Dispatchers.IO) {
                        context.contentResolver.openInputStream(sourceUri)?.use { stream ->
                            stream.bufferedReader(Charsets.UTF_8).readText()
                        }
                    }
                    if (text.isNullOrBlank()) {
                        Toast.makeText(context, "ファイルが空です", Toast.LENGTH_SHORT).show()
                        return@launch
                    }
                    viewModel.importUrlsFromText(text) { summary ->
                        importSummaryDialog = summary
                    }
                } catch (e: Exception) {
                    Toast.makeText(context, "ファイルの読み込みに失敗しました: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    // フルバックアップ (.zip) 保存先選択ランチャー (SAF)
    val fullBackupCreateLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        uri?.let { targetUri ->
            viewModel.createFullBackup(targetUri, includeCache = backupIncludeCache) { res ->
                res.onSuccess { manifest ->
                    val cacheLabel = if (manifest.includeCache) "キャッシュ含む" else "キャッシュなし"
                    Toast.makeText(
                        context,
                        "フルバックアップを保存しました（${manifest.novelCount}作品 / $cacheLabel）",
                        Toast.LENGTH_LONG
                    ).show()
                }.onFailure { err ->
                    Toast.makeText(
                        context,
                        "バックアップ作成に失敗しました: ${err.message}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    // フルバックアップ (.zip) 復元元選択ランチャー (SAF)
    val fullBackupRestorePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let { sourceUri ->
            viewModel.inspectFullBackup(sourceUri) { res ->
                res.onSuccess { manifest ->
                    pendingRestoreTarget = sourceUri to manifest
                }.onFailure { err ->
                    Toast.makeText(
                        context,
                        "バックアップの確認に失敗しました: ${err.message}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("設定・データ管理", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(
                        onClick = { viewModel.navigateTo(Screen.Bookshelf) }
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "戻る")
                    }
                },
                actions = {
                    if (isLoading) {
                        IconButton(
                            onClick = { viewModel.navigateTo(Screen.ActivityLog(Screen.Settings)) }
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp
                            )
                        }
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
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
            ) {
                // セクション: 定期更新チェック
                Text(
                    text = "定期更新チェック（バックグラウンド）",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(16.dp, 16.dp, 16.dp, 8.dp)
                )

                ListItem(
                    headlineContent = { Text("自動で定期的に新着をチェック") },
                    supportingContent = {
                        Text(
                            if (autoSync.enabled) {
                                "${autoSync.intervalHours}時間ごとに自動チェック（${if (autoSync.wifiOnly) "Wi-Fiのみ" else "モバイル通信も可"}）"
                            } else {
                                "オフ（手動更新のみ）"
                            }
                        )
                    },
                    leadingContent = { Icon(Icons.Default.Schedule, contentDescription = null) },
                    trailingContent = {
                        Switch(
                            checked = autoSync.enabled,
                            onCheckedChange = { checked ->
                                if (checked && autoSync.notifyOnNewEpisodes) {
                                    requestNotificationPermissionIfNeeded()
                                }
                                viewModel.updateAutoSyncSettings(autoSync.copy(enabled = checked))
                                Toast.makeText(
                                    context,
                                    if (checked) "定期更新をオンにしました（${autoSync.intervalHours}時間ごと）" else "定期更新をオフにしました",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        )
                    }
                )

                AnimatedVisibility(visible = autoSync.enabled) {
                    Column {
                        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                            Text(
                                text = "チェック間隔",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                val intervals = listOf(1, 3, 6, 12, 24)
                                for (hours in intervals) {
                                    FilterChip(
                                        selected = autoSync.intervalHours == hours,
                                        onClick = {
                                            viewModel.updateAutoSyncSettings(autoSync.copy(intervalHours = hours))
                                        },
                                        label = { Text("${hours}時間") }
                                    )
                                }
                            }
                        }

                        ListItem(
                            headlineContent = { Text("Wi-Fi接続時のみ実行") },
                            supportingContent = { Text("モバイルデータ通信量を節約します") },
                            leadingContent = { Icon(Icons.Default.Wifi, contentDescription = null) },
                            trailingContent = {
                                Switch(
                                    checked = autoSync.wifiOnly,
                                    onCheckedChange = { checked ->
                                        viewModel.updateAutoSyncSettings(autoSync.copy(wifiOnly = checked))
                                    }
                                )
                            }
                        )

                        ListItem(
                            headlineContent = { Text("新着話が見つかったら通知") },
                            supportingContent = { Text("更新された作品名と新着話数を通知します") },
                            leadingContent = { Icon(Icons.Default.Notifications, contentDescription = null) },
                            trailingContent = {
                                Switch(
                                    checked = autoSync.notifyOnNewEpisodes,
                                    onCheckedChange = { checked ->
                                        if (checked) {
                                            requestNotificationPermissionIfNeeded()
                                        }
                                        viewModel.updateAutoSyncSettings(autoSync.copy(notifyOnNewEpisodes = checked))
                                    }
                                )
                            }
                        )
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (autoSync.lastSyncAt != null) "最終自動チェック: ${autoSync.lastSyncAt}" else "最終自動チェック: 未実行",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (!autoSync.lastSyncSummary.isNullOrBlank()) {
                            Text(
                                text = autoSync.lastSyncSummary!!,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.outline
                            )
                        }
                    }
                    OutlinedButton(
                        enabled = !isLoading,
                        onClick = {
                            if (autoSync.notifyOnNewEpisodes) {
                                requestNotificationPermissionIfNeeded()
                            }
                            viewModel.runAutoSyncNow()
                            Toast.makeText(context, "バックグラウンド更新チェックを開始しました", Toast.LENGTH_SHORT).show()
                        }
                    ) {
                        Icon(Icons.Default.Sync, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("今すぐ実行")
                    }
                }

                HorizontalDivider(modifier = Modifier.padding(top = 8.dp))

                // 動作ログ（リングバッファ最大200件）
                ListItem(
                    headlineContent = { Text("動作ログ") },
                    supportingContent = {
                        val latest = activityLogs.firstOrNull()
                        Text(
                            text = if (latest != null) {
                                "${activityLogs.size}件・最新: ${latest.message}"
                            } else {
                                "更新チェックやインポートの履歴を確認できます"
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    leadingContent = { Icon(Icons.Default.ReceiptLong, contentDescription = null) },
                    trailingContent = { Icon(Icons.Default.ChevronRight, contentDescription = null) },
                    modifier = Modifier.clickable {
                        viewModel.navigateTo(Screen.ActivityLog(Screen.Settings))
                    }
                )

                HorizontalDivider()

                // セクション: URLリスト連携（軽量エクスポート／差分インポート）
                Text(
                    text = "URLリスト連携（PC・Google Drive）",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(16.dp, 16.dp, 16.dp, 8.dp)
                )

                ListItem(
                    headlineContent = { Text("URLリストをエクスポート (.txt)") },
                    supportingContent = { Text("本棚のURLのみを1行1URLで保存先（Google Drive等）へ書き出します") },
                    leadingContent = { Icon(Icons.Default.FileDownload, contentDescription = null) },
                    modifier = Modifier.clickable {
                        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
                        urlExportLauncher.launch("novel_urls_$stamp.txt")
                    }
                )

                ListItem(
                    headlineContent = { Text("URLファイルからインポート (.txt / .csv)") },
                    supportingContent = { Text("Google Driveや端末のURL一覧から差分取り込み＆自動同期します") },
                    leadingContent = { Icon(Icons.Default.FileUpload, contentDescription = null) },
                    modifier = Modifier.clickable {
                        if (isLoading) {
                            Toast.makeText(context, "更新処理の実行中です。完了後にもう一度お試しください", Toast.LENGTH_SHORT).show()
                        } else {
                            urlImportPickerLauncher.launch(arrayOf("text/*", "application/octet-stream", "*/*"))
                        }
                    }
                )

                ListItem(
                    headlineContent = { Text("URLテキストを直接貼り付け") },
                    supportingContent = { Text("URL一覧テキストを貼り付けて差分取り込み＆自動同期します") },
                    leadingContent = { Icon(Icons.Default.ContentPaste, contentDescription = null) },
                    modifier = Modifier.clickable {
                        if (isLoading) {
                            Toast.makeText(context, "更新処理の実行中です。完了後にもう一度お試しください", Toast.LENGTH_SHORT).show()
                        } else {
                            showImportTextDialog = true
                        }
                    }
                )

                HorizontalDivider()

                // セクション: フルバックアップ＆復元（ZIP）
                Text(
                    text = "フルバックアップ＆復元（ZIP）",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(16.dp, 16.dp, 16.dp, 8.dp)
                )

                ListItem(
                    headlineContent = { Text("フルバックアップを作成 (.zip)") },
                    supportingContent = { Text("本棚・既読状態・サイト定義・設定（＋任意で本文キャッシュ）を丸ごと保存します") },
                    leadingContent = { Icon(Icons.Default.Backup, contentDescription = null) },
                    modifier = Modifier.clickable {
                        if (isLoading) {
                            Toast.makeText(context, "更新処理の実行中です。完了後にもう一度お試しください", Toast.LENGTH_SHORT).show()
                        } else {
                            showFullBackupDialog = true
                        }
                    }
                )

                ListItem(
                    headlineContent = { Text("フルバックアップから復元 (.zip)") },
                    supportingContent = { Text("Google Driveや端末のZIPファイルからアプリデータを完全復元します") },
                    leadingContent = { Icon(Icons.Default.Restore, contentDescription = null) },
                    modifier = Modifier.clickable {
                        if (isLoading) {
                            Toast.makeText(context, "更新処理の実行中です。完了後にもう一度お試しください", Toast.LENGTH_SHORT).show()
                        } else {
                            fullBackupRestorePickerLauncher.launch(
                                arrayOf("application/zip", "application/octet-stream", "*/*")
                            )
                        }
                    }
                )

                HorizontalDivider()

                // セクション: 全体デフォルトリーダー設定
                Text(
                    text = "デフォルトリーダー設定",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(16.dp, 16.dp, 16.dp, 8.dp)
                )

                val themeLabel = when (defaultSettings.theme) {
                    "white" -> "白"
                    "sepia" -> "セピア"
                    "dark" -> "ダーク"
                    "black" -> "漆黒"
                    else -> defaultSettings.theme
                }
                val fontLabel = if (defaultSettings.fontFamily == "serif") "明朝体" else "ゴシック体"

                ListItem(
                    headlineContent = { Text("表示設定・デフォルトCSS") },
                    supportingContent = {
                        Text(
                            "テーマ: $themeLabel / $fontLabel / ${defaultSettings.fontSize.toInt()}px / 行間 ${
                                String.format(Locale.US, "%.1f", defaultSettings.lineHeight)
                            }"
                        )
                    },
                    leadingContent = { Icon(Icons.Default.Tune, contentDescription = null) },
                    trailingContent = { Icon(Icons.Default.ChevronRight, contentDescription = null) },
                    modifier = Modifier.clickable {
                        viewModel.navigateTo(Screen.DefaultReaderSettings)
                    }
                )

                HorizontalDivider()

                // セクション: ストレージ・キャッシュ管理
                Text(
                    text = "ストレージ・キャッシュ管理",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(16.dp, 16.dp, 16.dp, 8.dp)
                )

                ListItem(
                    headlineContent = { Text("キャッシュ容量") },
                    supportingContent = { Text("保存済み本文・挿絵画像: $cacheSize") },
                    leadingContent = { Icon(Icons.Default.Storage, contentDescription = null) }
                )

                ListItem(
                    headlineContent = { Text("全キャッシュをクリア") },
                    supportingContent = { Text("保存済みの全本文・画像を削除します（本棚情報は残ります）") },
                    leadingContent = { Icon(Icons.Default.DeleteSweep, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
                    modifier = Modifier.clickable {
                        if (isLoading) {
                            Toast.makeText(context, "更新処理の実行中です。完了後にもう一度お試しください", Toast.LENGTH_SHORT).show()
                        } else {
                            viewModel.clearAllCache()
                            Toast.makeText(context, "キャッシュを削除しました", Toast.LENGTH_SHORT).show()
                        }
                    }
                )

                HorizontalDivider()

                // セクション: サイト定義
                Text(
                    text = "サイト定義（パーサー）",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(16.dp, 16.dp, 16.dp, 8.dp)
                )

                ListItem(
                    headlineContent = { Text("サイト定義管理 (Adapter Studio)") },
                    supportingContent = { Text("YAML / JS によるサイト別解析ルールの追加・編集") },
                    leadingContent = { Icon(Icons.Default.Extension, contentDescription = null) },
                    modifier = Modifier.clickable {
                        viewModel.navigateTo(Screen.AdapterStudio)
                    }
                )
            }
        }
    }

    // URLテキスト貼り付けダイアログ
    if (showImportTextDialog) {
        AlertDialog(
            onDismissRequest = { showImportTextDialog = false },
            title = { Text("URLテキストの貼り付け") },
            text = {
                Column {
                    Text(
                        "1行1URL（またはURLを含むCSV）を貼り付けてください。未登録URLを差分取り込みし、対応サイトは自動で目次を同期します。",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedTextField(
                        value = inputUrlText,
                        onValueChange = { inputUrlText = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(180.dp),
                        placeholder = { Text("https://ncode.syosetu.com/n1234a/\nhttps://kakuyomu.jp/works/123456") }
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = inputUrlText.isNotBlank(),
                    onClick = {
                        val raw = inputUrlText
                        showImportTextDialog = false
                        inputUrlText = ""
                        viewModel.importUrlsFromText(raw) { summary ->
                            importSummaryDialog = summary
                        }
                    }
                ) {
                    Text("取り込み＆同期")
                }
            },
            dismissButton = {
                TextButton(onClick = { showImportTextDialog = false }) { Text("キャンセル") }
            }
        )
    }

    // URLインポート結果サマリーダイアログ
    importSummaryDialog?.let { summary ->
        AlertDialog(
            onDismissRequest = { importSummaryDialog = null },
            title = { Text("URLインポート結果") },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (summary.totalExtracted == 0) {
                        Text("有効なURLが見つかりませんでした。")
                    } else {
                        Text("検出URL: ${summary.totalExtracted}件", fontWeight = FontWeight.Bold)
                        Text("・同期して追加: ${summary.syncedCount}件")
                        Text("・未対応サイト（保留登録）: ${summary.pendingUnsupportedUrls.size}件")
                        Text("・登録済みのためスキップ: ${summary.skippedExistingCount}件")
                        if (summary.failedItems.isNotEmpty()) {
                            Text(
                                "・取得失敗: ${summary.failedItems.size}件",
                                color = MaterialTheme.colorScheme.error
                            )
                        }

                        if (summary.pendingUnsupportedUrls.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                "未対応サイト（保留として本棚に追加済み）:",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold
                            )
                            summary.pendingUnsupportedUrls.take(10).forEach { url ->
                                Text(
                                    text = "• $url",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (summary.pendingUnsupportedUrls.size > 10) {
                                Text(
                                    text = "ほか ${summary.pendingUnsupportedUrls.size - 10} 件",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.outline
                                )
                            }
                        }

                        if (summary.failedItems.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                "取得失敗したURL:",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.error
                            )
                            summary.failedItems.take(10).forEach { item ->
                                Text(
                                    text = "• ${item.url}\n  (${item.reason})",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = { importSummaryDialog = null }) {
                    Text("閉じる")
                }
            },
            dismissButton = if (summary.pendingUnsupportedUrls.isNotEmpty()) {
                {
                    TextButton(
                        onClick = {
                            importSummaryDialog = null
                            viewModel.navigateTo(Screen.AdapterMarket)
                        }
                    ) {
                        Text("マーケットで定義を探す")
                    }
                }
            } else {
                null
            }
        )
    }

    // フルバックアップ作成オプションダイアログ
    if (showFullBackupDialog) {
        AlertDialog(
            onDismissRequest = { showFullBackupDialog = false },
            title = { Text("フルバックアップを作成") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "本棚データ・目次・既読状態・スクロール位置・サイト定義・各種設定を1つのZIPファイルへ保存します。",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { backupIncludeCache = !backupIncludeCache }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = backupIncludeCache,
                            onCheckedChange = { backupIncludeCache = it }
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Column {
                            Text("本文・挿絵キャッシュを含める", fontWeight = FontWeight.Medium)
                            Text(
                                "現在のキャッシュ容量: $cacheSize（オフにすると軽量なバックアップになります）",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showFullBackupDialog = false
                        fullBackupCreateLauncher.launch(viewModel.fullBackupManager.defaultBackupFileName())
                    }
                ) {
                    Text("保存先を選択")
                }
            },
            dismissButton = {
                TextButton(onClick = { showFullBackupDialog = false }) { Text("キャンセル") }
            }
        )
    }

    // フルバックアップ復元確認ダイアログ
    pendingRestoreTarget?.let { (sourceUri, manifest) ->
        AlertDialog(
            onDismissRequest = { pendingRestoreTarget = null },
            title = { Text("フルバックアップから復元") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("以下のバックアップ内容で現在のデータを上書き復元します。", style = MaterialTheme.typography.bodySmall)
                    Spacer(modifier = Modifier.height(4.dp))
                    Text("・作成日時: ${manifest.createdAt}", style = MaterialTheme.typography.bodyMedium)
                    Text("・作品数: ${manifest.novelCount}作品（全${manifest.episodeCount}話）", style = MaterialTheme.typography.bodyMedium)
                    Text("・サイト定義: ${manifest.adapterCount}件", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "・本文・挿絵キャッシュ: ${if (manifest.includeCache) "含む (${manifest.cachedFileCount}ファイル)" else "含まない"}",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = if (manifest.includeCache) {
                            "※現在の本棚・設定・キャッシュはすべてバックアップの内容へ置き換わります。"
                        } else {
                            "※現在の本棚・設定は上書きされ、端末内に残っている既存本文キャッシュも整合性のためクリアされます（必要に応じて再取得できます）。"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    onClick = {
                        pendingRestoreTarget = null
                        viewModel.restoreFullBackup(sourceUri) { res ->
                            res.onSuccess { restored ->
                                Toast.makeText(
                                    context,
                                    "復元が完了しました（${restored.novelCount}作品）",
                                    Toast.LENGTH_LONG
                                ).show()
                            }.onFailure { err ->
                                Toast.makeText(
                                    context,
                                    "復元に失敗しました: ${err.message}",
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                    }
                ) {
                    Text("復元を実行")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingRestoreTarget = null }) { Text("キャンセル") }
            }
        )
    }
}
