package com.example.universalnovelreader.ui

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView

/**
 * サイトごとのログイン・年齢確認・サイト側確認画面をユーザー本人の操作で表示・完了するための
 * 可視アプリ内ブラウザ画面。完了時に WebView の CookieManager を永続化する。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SiteBrowserScreen(
    adapterId: Long,
    initialUrl: String,
    returnTo: Screen,
    viewModel: ReaderViewModel,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val adapters by viewModel.adapters.collectAsState()
    val adapter = remember(adapters, adapterId) { adapters.firstOrNull { it.id == adapterId } }

    var currentUrl by remember(initialUrl) { mutableStateOf(initialUrl) }
    var pageTitle by remember(adapter?.name) { mutableStateOf(adapter?.name ?: "サイト確認・ログイン") }
    var loadProgress by remember { mutableIntStateOf(0) }
    var isPageLoading by remember { mutableStateOf(true) }
    var canGoBack by remember { mutableStateOf(false) }
    var canGoForward by remember { mutableStateOf(false) }
    var showUrlDialog by remember { mutableStateOf(false) }
    var showClearCookieDialog by remember { mutableStateOf(false) }
    var urlInput by remember { mutableStateOf(initialUrl) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    fun flushCookies() {
        runCatching { CookieManager.getInstance().flush() }
    }

    fun closeBrowser(clearAlert: Boolean) {
        flushCookies()
        if (clearAlert) {
            viewModel.clearSiteSessionAlert(adapterId)
        }
        viewModel.navigateTo(returnTo)
    }

    BackHandler {
        val wv = webViewRef
        if (wv != null && wv.canGoBack()) {
            wv.goBack()
        } else {
            closeBrowser(clearAlert = false)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            flushCookies()
            runCatching { webViewRef?.destroy() }
            webViewRef = null
        }
    }

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = {
                        Column(
                            modifier = Modifier.clickable {
                                urlInput = currentUrl
                                showUrlDialog = true
                            }
                        ) {
                            Text(
                                text = adapter?.name ?: pageTitle,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = currentUrl,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = { closeBrowser(clearAlert = false) }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "閉じる")
                        }
                    },
                    actions = {
                        IconButton(onClick = { webViewRef?.reload() }) {
                            Icon(Icons.Default.Refresh, contentDescription = "再読み込み")
                        }
                        IconButton(onClick = { showClearCookieDialog = true }) {
                            Icon(Icons.Default.DeleteSweep, contentDescription = "Cookieを削除")
                        }
                    }
                )
                if (isPageLoading && loadProgress in 1..99) {
                    LinearProgressIndicator(
                        progress = { loadProgress / 100f },
                        modifier = Modifier.fillMaxWidth()
                    )
                } else if (isPageLoading) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        },
        bottomBar = {
            Surface(
                tonalElevation = 3.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        enabled = canGoBack,
                        onClick = { webViewRef?.goBack() }
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "前のページ")
                    }
                    IconButton(
                        enabled = canGoForward,
                        onClick = { webViewRef?.goForward() }
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "次のページ")
                    }
                    Text(
                        text = "ログイン・確認後に完了を押してください",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 6.dp)
                    )
                    Button(
                        onClick = {
                            Toast.makeText(context, "セッションを保存しました", Toast.LENGTH_SHORT).show()
                            closeBrowser(clearAlert = true)
                        },
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
                    ) {
                        Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("完了")
                    }
                }
            }
        },
        modifier = modifier
    ) { padding ->
        AndroidView(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            factory = { ctx ->
                @SuppressLint("SetJavaScriptEnabled")
                WebView(ctx).apply {
                    runCatching {
                        val cm = CookieManager.getInstance()
                        cm.setAcceptCookie(true)
                        cm.setAcceptThirdPartyCookies(this, true)
                    }
                    settings.apply {
                        javaScriptEnabled = true
                        domStorageEnabled = true
                        databaseEnabled = true
                        useWideViewPort = true
                        loadWithOverviewMode = true
                        builtInZoomControls = true
                        displayZoomControls = false
                    }
                    webChromeClient = object : WebChromeClient() {
                        override fun onProgressChanged(view: WebView?, newProgress: Int) {
                            loadProgress = newProgress
                            isPageLoading = newProgress < 100
                        }

                        override fun onReceivedTitle(view: WebView?, title: String?) {
                            if (!title.isNullOrBlank()) {
                                pageTitle = title
                            }
                        }
                    }
                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(
                            view: WebView?,
                            request: WebResourceRequest?
                        ): Boolean {
                            val reqUrl = request?.url?.toString() ?: return false
                            return !(reqUrl.startsWith("http://") || reqUrl.startsWith("https://"))
                        }

                        override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                            super.onPageStarted(view, url, favicon)
                            if (!url.isNullOrBlank()) currentUrl = url
                            isPageLoading = true
                            canGoBack = view?.canGoBack() == true
                            canGoForward = view?.canGoForward() == true
                        }

                        override fun onPageFinished(view: WebView?, url: String?) {
                            super.onPageFinished(view, url)
                            if (!url.isNullOrBlank()) currentUrl = url
                            isPageLoading = false
                            canGoBack = view?.canGoBack() == true
                            canGoForward = view?.canGoForward() == true
                            flushCookies()
                        }
                    }
                    webViewRef = this
                    if (initialUrl.startsWith("http://") || initialUrl.startsWith("https://")) {
                        loadUrl(initialUrl)
                    }
                }
            }
        )
    }

    if (showUrlDialog) {
        AlertDialog(
            onDismissRequest = { showUrlDialog = false },
            title = { Text("URLを開く") },
            text = {
                OutlinedTextField(
                    value = urlInput,
                    onValueChange = { urlInput = it },
                    label = { Text("URL") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    enabled = urlInput.trim().startsWith("http://") || urlInput.trim().startsWith("https://"),
                    onClick = {
                        val target = urlInput.trim()
                        showUrlDialog = false
                        currentUrl = target
                        webViewRef?.loadUrl(target)
                    }
                ) {
                    Text("開く")
                }
            },
            dismissButton = {
                TextButton(onClick = { showUrlDialog = false }) { Text("キャンセル") }
            }
        )
    }

    if (showClearCookieDialog) {
        AlertDialog(
            onDismissRequest = { showClearCookieDialog = false },
            title = { Text("このサイトのCookieを削除") },
            text = {
                Text(
                    text = "現在表示中のサイト（${Uri.parse(currentUrl).host ?: currentUrl}）の保存済み Cookie を削除して再読み込みします。\nログインし直したいときなどに使用してください。",
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    onClick = {
                        showClearCookieDialog = false
                        clearCookiesForUrl(currentUrl)
                        Toast.makeText(context, "Cookieを削除しました", Toast.LENGTH_SHORT).show()
                        webViewRef?.reload()
                    }
                ) {
                    Text("削除して再読込")
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearCookieDialog = false }) { Text("キャンセル") }
            }
        )
    }
}

private fun clearCookiesForUrl(url: String) {
    runCatching {
        val cm = CookieManager.getInstance()
        val uri = Uri.parse(url)
        val host = uri.host ?: return
        val scheme = uri.scheme ?: "https"
        val origin = "$scheme://$host"
        val rawCookies = cm.getCookie(url) ?: cm.getCookie(origin) ?: return
        val hostParts = host.split('.')
        val parentDomain = if (hostParts.size >= 2) {
            "." + hostParts.takeLast(2).joinToString(".")
        } else {
            null
        }
        rawCookies.split(';').forEach { pair ->
            val name = pair.substringBefore('=').trim()
            if (name.isNotEmpty()) {
                cm.setCookie(origin, "$name=; Max-Age=0; path=/")
                cm.setCookie(origin, "$name=; Max-Age=0; path=/; domain=$host")
                if (parentDomain != null) {
                    cm.setCookie(origin, "$name=; Max-Age=0; path=/; domain=$parentDomain")
                }
            }
        }
        cm.flush()
    }
}
