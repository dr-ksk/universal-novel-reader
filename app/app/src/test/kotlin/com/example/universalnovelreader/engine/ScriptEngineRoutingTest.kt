package com.example.universalnovelreader.engine

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScriptEngineRoutingTest {

    @Test
    fun standardAdaptersRunOnQuickJsByDefault() {
        val patternAScript = """
            const SiteAdapter = {
              metadata: { id: "sample", name: "Sample" },
              parseIndex: async function(html, url) {
                const doc = Html.parse(html, url);
                window.AppBridge.saveNovelIndex(JSON.stringify({ topUrl: url, title: doc.text("h1"), episodes: [] }));
              },
              parseEpisode: async function(html, url) {
                const doc = Html.parse(html, url);
                window.AppBridge.saveEpisodeContent(JSON.stringify({ episodeUrl: url, episodeTitle: "t", contentHtml: doc.html(".body") }));
              }
            };
        """.trimIndent()

        assertFalse(ScriptEngineRouting.shouldUseWebViewForIndex(patternAScript))
        assertFalse(ScriptEngineRouting.shouldUseWebViewForEpisode(patternAScript))
    }

    @Test
    fun explicitUseWebViewFlagRoutesToWebView() {
        val metaFlag = """const SiteAdapter = { metadata: { id: "spa", use_webview: true } };"""
        val commentFlag = """// @use-webview\nconst SiteAdapter = {};"""

        assertTrue(ScriptEngineRouting.shouldUseWebViewForIndex(metaFlag))
        assertTrue(ScriptEngineRouting.shouldUseWebViewForEpisode(metaFlag))
        assertTrue(ScriptEngineRouting.shouldUseWebViewForIndex(commentFlag))
        assertTrue(ScriptEngineRouting.shouldUseWebViewForEpisode(commentFlag))
    }

    @Test
    fun legacyCookieAndLiveDomScriptsFallbackSafely() {
        val cookieScript = """document.cookie = "over18=yes";"""
        assertTrue(ScriptEngineRouting.shouldUseWebViewForIndex(cookieScript))
        assertTrue(ScriptEngineRouting.shouldUseWebViewForEpisode(cookieScript))

        val alphapolisLike = """
            const SiteAdapter = {
              parseIndex: function(html, url) {},
              parseEpisode: async function(html, url) {
                const bodyEl = document.querySelector("#novelBody, .novel-body");
              }
            };
        """.trimIndent()
        assertFalse(ScriptEngineRouting.shouldUseWebViewForIndex(alphapolisLike))
        assertTrue(ScriptEngineRouting.shouldUseWebViewForEpisode(alphapolisLike))
    }

    @Test
    fun supportsBatchPrecheck_detectsCheckBatchOnQuickJsOnly() {
        val withBatch = """const SiteAdapter = { checkBatch: async function(urls) { return urls; } };"""
        val withMethodShorthand = """const SiteAdapter = { async checkBatch(urls) { return urls; } };"""
        val withoutBatch = """const SiteAdapter = { parseIndex: async function(html, url) {} };"""
        val withWebViewFlag = """const SiteAdapter = { metadata: { use_webview: true }, checkBatch: async function(urls) { return urls; } };"""

        assertTrue(ScriptEngineRouting.supportsBatchPrecheck(withBatch))
        assertTrue(ScriptEngineRouting.supportsBatchPrecheck(withMethodShorthand))
        assertFalse(ScriptEngineRouting.supportsBatchPrecheck(withoutBatch))
        assertFalse(ScriptEngineRouting.supportsBatchPrecheck(withWebViewFlag))
    }
}
