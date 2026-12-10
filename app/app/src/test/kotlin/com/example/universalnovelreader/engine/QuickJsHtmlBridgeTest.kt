package com.example.universalnovelreader.engine

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickJsHtmlBridgeTest {

    @Test
    fun parseAndSelect_extractsTextHtmlAttrsAndRemovesNoise() {
        val html = """
            <html>
              <head><title>テスト小説</title></head>
              <body>
                <h1 class="p-novel__title">第1話 はじまり</h1>
                <div class="p-novel__body">
                  <script>alert("x")</script>
                  <p><ruby>漢字<rt>かんじ</rt></ruby>のテスト</p>
                </div>
                <div class="p-eplist">
                  <div class="p-eplist__chapter-title">第一章</div>
                  <div class="p-eplist__sublist"><a class="p-eplist__subtitle" href="/n1234ab/1/">第一話</a></div>
                </div>
              </body>
            </html>
        """.trimIndent()

        val bridge = QuickJsHtmlBridge()
        val doc = bridge.parse(html, "https://ncode.syosetu.com/n1234ab/")

        assertEquals("テスト小説", bridge.title(doc))
        assertEquals("第1話 はじまり", bridge.selectText(doc, ".p-novel__title"))

        bridge.removeAll(doc, "script, style")
        val bodyHtml = bridge.selectHtml(doc, ".p-novel__body")
        assertFalse(bodyHtml.contains("alert"))
        assertTrue(bodyHtml.contains("<ruby>漢字<rt>かんじ</rt></ruby>"))

        val ids = bridge.querySelectorAllCsv(doc, ".p-eplist__chapter-title, .p-eplist__sublist")
            .split(",").map { it.toInt() }
        assertEquals(2, ids.size)
        assertTrue(bridge.matches(ids[0], ".p-eplist__chapter-title"))
        assertEquals("第一章", bridge.text(ids[0]))
        assertEquals("/n1234ab/1/", bridge.selectAttr(ids[1], "a", "href"))
        assertNull(bridge.selectAttr(ids[1], "a", "data-missing"))
    }

    @Test
    fun scriptElementText_returnsRawJsonDataForNextData() {
        val html = """
            <html><body>
              <script id="__NEXT_DATA__" type="application/json">{"props":{"workId":"999"}}</script>
            </body></html>
        """.trimIndent()

        val bridge = QuickJsHtmlBridge()
        val doc = bridge.parse(html, "https://kakuyomu.jp/works/999")
        val scriptHandle = bridge.querySelector(doc, "script#__NEXT_DATA__")
        assertTrue(scriptHandle > 0)
        assertEquals("""{"props":{"workId":"999"}}""", bridge.text(scriptHandle))
        assertEquals("""{"props":{"workId":"999"}}""", bridge.selectText(doc, "script#__NEXT_DATA__"))
    }

    @Test
    fun evictsOldDocumentsWhileKeepingPinnedDoc() {
        val bridge = QuickJsHtmlBridge(maxLiveDocs = 3)
        val pinned = bridge.parse("<html><body><p>pinned</p></body></html>", pin = true)
        val d2 = bridge.parse("<html><body><p>d2</p></body></html>")
        val d3 = bridge.parse("<html><body><p>d3</p></body></html>")
        val d4 = bridge.parse("<html><body><p>d4</p></body></html>")

        assertEquals(3, bridge.liveDocumentCount())
        assertEquals("pinned", bridge.selectText(pinned, "p"))
        assertEquals("", bridge.selectText(d2, "p"))
        assertEquals("d3", bridge.selectText(d3, "p"))
        assertEquals("d4", bridge.selectText(d4, "p"))
    }

    @Test
    fun resolveUrlAndParseUrlToJson_handlesRelativeAndQuery() {
        assertEquals(
            "https://ncode.syosetu.com/n1234ab/2/",
            QuickJsHtmlBridge.resolveUrl("/n1234ab/2/", "https://ncode.syosetu.com/n1234ab/?p=1")
        )

        val parsed = Json.parseToJsonElement(
            QuickJsHtmlBridge.parseUrlToJson("/novel/show.php?id=12345#top", "https://www.pixiv.net/")
        ).jsonObject
        assertEquals("https://www.pixiv.net/novel/show.php?id=12345#top", parsed["href"]?.jsonPrimitive?.content)
        assertEquals("https://www.pixiv.net", parsed["origin"]?.jsonPrimitive?.content)
        assertEquals("/novel/show.php", parsed["pathname"]?.jsonPrimitive?.content)
        assertEquals("?id=12345", parsed["search"]?.jsonPrimitive?.content)
        assertEquals("#top", parsed["hash"]?.jsonPrimitive?.content)
    }
}
