package com.example.universalnovelreader.engine

/**
 * JavaScript サイト定義の実行エンジン振り分け判定。
 * デフォルトは WebView を使わない高速・省メモリの QuickJS＋ネイティブJsoup エンジンで実行し、
 * ブラウザ実レンダリングや WebView Cookie が必須な定義だけを WebView へフォールバックする。
 */
object ScriptEngineRouting {

    private val explicitUseWebViewRegex = Regex("""(?i)\buse_?web_?view\s*:\s*true\b""")
    private val checkBatchDeclRegex = Regex("""\bcheckBatch\s*[:(]""")

    fun hasExplicitUseWebViewFlag(scriptContent: String): Boolean {
        return explicitUseWebViewRegex.containsMatchIn(scriptContent) ||
            scriptContent.contains("@use-webview", ignoreCase = true)
    }

    fun supportsBatchPrecheck(scriptContent: String): Boolean {
        return checkBatchDeclRegex.containsMatchIn(scriptContent) &&
            !shouldUseWebViewForIndex(scriptContent)
    }

    fun shouldUseWebViewForIndex(scriptContent: String): Boolean {
        if (hasExplicitUseWebViewFlag(scriptContent)) return true
        // 既存互換: document.cookie の直接読み書きに依存する定義
        if (scriptContent.contains("document.cookie")) return true
        return false
    }

    fun shouldUseWebViewForEpisode(scriptContent: String): Boolean {
        if (hasExplicitUseWebViewFlag(scriptContent)) return true
        if (scriptContent.contains("document.cookie")) return true
        // 既存互換: ページ内の非同期JS描画完了を live DOM ポーリングで待つ定義（例: アルファポリス本文）
        if (scriptContent.contains("#novelBody") && scriptContent.contains("document.querySelector")) {
            return true
        }
        return false
    }
}
