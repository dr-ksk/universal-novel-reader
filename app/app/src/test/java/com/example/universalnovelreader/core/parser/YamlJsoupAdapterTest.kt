package com.example.universalnovelreader.core.parser

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class YamlJsoupAdapterTest {

    private val syosetuYaml = """
metadata:
  id: "syosetu_standard"
  name: "小説家になろう"
  version: "1.0.0"
  domain_pattern: "^https?://(ncode|novel18)\\.syosetu\\.com/[a-z0-9]+/?$"

headers:
  User-Agent: "TestAgent/1.0"
  Cookie: "over18=yes"

index:
  title: ".novel_title, p.novel_title, h1"
  author:
    selector: ".novel_writername"
    regex_replace: ["^作者：\\s*", ""]
  synopsis: "#novel_ex"
  episodes:
    container: ".novel_sublist2"
    title: "dd.subtitle a, a"
    url: "dd.subtitle a @href"
    updated_at: "dt.long_update"
    chapter: ".chapter_title"

episode:
  title: ".novel_subtitle, .p-novel__title"
  content: "#novel_honbun, .p-novel__body"
  remove: "script, style, iframe, .ads, .novel_attention"
  images: "#novel_honbun img @src, .p-novel__body img @src"

crawl:
  interval_ms: 2500
  cache_images: true
""".trimIndent()

    @Test
    fun testParseIndex() = runBlocking {
        val adapter = YamlJsoupAdapter(syosetuYaml)

        assertEquals("syosetu_standard", adapter.adapterId)
        assertEquals("小説家になろう", adapter.name)
        assertTrue(adapter.cacheImages)
        assertEquals("over18=yes", adapter.customHeaders["Cookie"])

        val mockIndexHtml = """
            <!DOCTYPE html>
            <html>
            <head><title>なろう小説テスト</title></head>
            <body>
                <p class="novel_title">異世界転生テスト物語</p>
                <div class="novel_writername">作者： なろう太郎</div>
                <div id="novel_ex">これは異世界に転生したプログラマーの物語です。</div>
                <div class="novel_sublist2">
                    <dt class="long_update">2026/01/01 12:00</dt>
                    <dd class="subtitle"><a href="/n1234a/1/">第1話 プロローグ</a></dd>
                </div>
                <div class="novel_sublist2">
                    <dt class="long_update">2026/01/02 18:00</dt>
                    <dd class="subtitle"><a href="/n1234a/2/">第2話 覚醒の刻</a></dd>
                </div>
            </body>
            </html>
        """.trimIndent()

        val parsed = adapter.parseIndex(mockIndexHtml, "https://ncode.syosetu.com/n1234a/")

        assertEquals("異世界転生テスト物語", parsed.title)
        assertEquals("なろう太郎", parsed.author)
        assertEquals("これは異世界に転生したプログラマーの物語です。", parsed.synopsis)
        assertEquals(2, parsed.episodes.size)
        assertEquals("第1話 プロローグ", parsed.episodes[0].title)
        assertEquals("https://ncode.syosetu.com/n1234a/1/", parsed.episodes[0].url)
        assertEquals("第2話 覚醒の刻", parsed.episodes[1].title)
        assertEquals("https://ncode.syosetu.com/n1234a/2/", parsed.episodes[1].url)
    }

    @Test
    fun testParseEpisode() = runBlocking {
        val adapter = YamlJsoupAdapter(syosetuYaml)

        val mockEpisodeHtml = """
            <!DOCTYPE html>
            <html>
            <body>
                <p class="novel_subtitle">第1話 プロローグ</p>
                <div id="novel_honbun">
                    <p>目が覚めると、見知らぬ天井だった。</p>
                    <div class="ads">スポンサー広告</div>
                    <p>枕元には剣が置かれていた。<img src="https://static.syosetu.com/images/sword.png" alt="聖剣" /></p>
                </div>
            </body>
            </html>
        """.trimIndent()

        val parsed = adapter.parseEpisode(mockEpisodeHtml, "https://ncode.syosetu.com/n1234a/1/")

        assertEquals("第1話 プロローグ", parsed.title)
        // 広告タグが除去されていること
        assertFalse(parsed.contentHtml.contains("スポンサー広告"))
        // 本文が含まれていること
        assertTrue(parsed.contentHtml.contains("目が覚めると、見知らぬ天井だった。"))
        // 挿絵画像が抽出されていること
        assertEquals(1, parsed.imageUrls.size)
        assertEquals("https://static.syosetu.com/images/sword.png", parsed.imageUrls[0])
    }

    private val alphapolisLikeYaml = """
metadata:
  id: "alphapolis_test"
  name: "アルファポリス風テスト"
  version: "1.0.0"
  domain_pattern: "^https?://www\\.alphapolis\\.co\\.jp/novel/\\d+/\\d+/?$"

index:
  title: "h1.title"
  author: ".author a"
  episodes:
    container: ".episode"
    title: "a .title, .title"
    url: "a @href"
    locked: ".rental-icon, .locked"
    locked_text: "レンタル|有料"
    locked_reason: "有料（レンタル）のためダウンロードできません"

episode:
  title: "h2.episode-title"
  content: "#novelBoby"
  locked_selector: ".novel-rental-box"
  locked_text: "レンタルして読む|有料エピソード"
  locked_message: "有料（レンタル）のためダウンロードできません"
""".trimIndent()

    @Test
    fun testParseIndex_detectsLockedEpisodesBySelectorAndText() = runBlocking {
        val adapter = YamlJsoupAdapter(alphapolisLikeYaml)
        val html = """
            <html><body>
              <h1 class="title">レンタル混在テスト小説</h1>
              <div class="author"><a>テスト著者</a></div>
              <div class="episode"><a href="/novel/1/2/episode/101"><span class="title">第1話 無料話</span></a></div>
              <div class="episode"><a href="/novel/1/2/episode/102"><span class="rental-icon">🔒</span><span class="title">第2話 有料レンタル話</span></a></div>
              <div class="episode locked"><span class="title">第3話 書籍化非公開話（レンタル）</span></div>
            </body></html>
        """.trimIndent()

        val parsed = adapter.parseIndex(html, "https://www.alphapolis.co.jp/novel/1/2")
        assertEquals(3, parsed.episodes.size)

        assertFalse(parsed.episodes[0].isLocked)
        assertNull(parsed.episodes[0].lockReason)

        assertTrue(parsed.episodes[1].isLocked)
        assertEquals("有料（レンタル）のためダウンロードできません", parsed.episodes[1].lockReason)
        assertEquals("https://www.alphapolis.co.jp/novel/1/2/episode/102", parsed.episodes[1].url)

        assertTrue(parsed.episodes[2].isLocked)
        assertTrue(parsed.episodes[2].url.contains("#locked-"))
    }

    @Test
    fun testParseEpisode_detectsLockedBySelector() = runBlocking {
        val adapter = YamlJsoupAdapter(alphapolisLikeYaml)
        val html = """
            <html><body>
              <h2 class="episode-title">第2話 有料レンタル話</h2>
              <div class="novel-rental-box">このエピソードはチケットでレンタルして読めます。</div>
            </body></html>
        """.trimIndent()

        val parsed = adapter.parseEpisode(html, "https://www.alphapolis.co.jp/novel/1/2/episode/102")
        assertTrue(parsed.isLocked)
        assertEquals("有料（レンタル）のためダウンロードできません", parsed.lockReason)
        assertEquals("", parsed.contentHtml)
    }

    @Test
    fun testParseEpisode_detectsLockedByTextWhenContentMissing() = runBlocking {
        val adapter = YamlJsoupAdapter(alphapolisLikeYaml)
        val html = """
            <html><body>
              <h2 class="episode-title">第2話 有料レンタル話</h2>
              <div class="notice">この話はレンタルして読む必要があります。</div>
            </body></html>
        """.trimIndent()

        val parsed = adapter.parseEpisode(html, "https://www.alphapolis.co.jp/novel/1/2/episode/102")
        assertTrue(parsed.isLocked)
        assertEquals("有料（レンタル）のためダウンロードできません", parsed.lockReason)
    }

    @Test(expected = EpisodeContentNotFoundException::class)
    fun testParseEpisode_throwsWhenExplicitContentSelectorMissing() = runBlocking {
        val adapter = YamlJsoupAdapter(alphapolisLikeYaml)
        val html = """
            <html><body>
              <header>サイトメニュー</header>
              <div class="unexpected-page">一時的なメンテナンス中です</div>
            </body></html>
        """.trimIndent()

        adapter.parseEpisode(html, "https://www.alphapolis.co.jp/novel/1/2/episode/999")
        Unit
    }

    @Test
    fun extractNextDataJsonFast_extractsScriptJsonWithoutJsoup() {
        val html = """
            <!DOCTYPE html><html><head><title>カクヨム</title></head><body>
            <div class="huge">大量のHTML...</div>
            <script id="__NEXT_DATA__" type="application/json">{"props":{"pageProps":{"__APOLLO_STATE__":{"Work:1":{"id":"1","title":"テスト"}}}}}</script>
            </body></html>
        """.trimIndent()
        val extracted = YamlJsoupAdapter.extractNextDataJsonFast(html)
        assertNotNull(extracted)
        assertTrue(extracted!!.contains("\"Work:1\""))
        assertTrue(extracted.endsWith("}"))
    }
}

