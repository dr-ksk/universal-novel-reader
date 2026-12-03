package com.example.universalnovelreader.data.csv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UrlNormalizerTest {

    @Test
    fun cleanUrl_normalizesSchemeAndHostAndStripsDelimiters() {
        assertEquals(
            "https://ncode.syosetu.com/n1234Ab/",
            UrlNormalizer.cleanUrl("  \"HTTPS://NCODE.SYOSETU.COM/n1234Ab/\",  ")
        )
        assertEquals(
            "https://kakuyomu.jp/works/1681733065",
            UrlNormalizer.cleanUrl("(https://kakuyomu.jp/works/1681733065)")
        )
        assertNull(UrlNormalizer.cleanUrl("not a url"))
        assertNull(UrlNormalizer.cleanUrl("ftp://example.com/file"))
    }

    @Test
    fun canonicalKey_treatsTrailingSlashAndDefaultPortsAsEqual() {
        val k1 = UrlNormalizer.canonicalKey("https://ncode.syosetu.com/n1234ab/")
        val k2 = UrlNormalizer.canonicalKey("https://ncode.syosetu.com/n1234ab")
        val k3 = UrlNormalizer.canonicalKey("HTTPS://NCODE.SYOSETU.COM:443/n1234ab/#top")
        assertEquals(k1, k2)
        assertEquals(k1, k3)
    }

    @Test
    fun extractUrlsFromText_handlesPlainListCsvAndDeduplicates() {
        val input = """
            # お気に入りメモ
            url,title,author
            https://ncode.syosetu.com/n1234ab/
            https://ncode.syosetu.com/n1234ab,重複作品,作者A
            "https://kakuyomu.jp/works/999999","カクヨム作品","作者B"
            // コメント行 https://ignored.example.com/1
            https://unknown-site.example.org/novels/42/
        """.trimIndent()

        val extracted = UrlNormalizer.extractUrlsFromText(input)
        assertEquals(
            listOf(
                "https://ncode.syosetu.com/n1234ab/",
                "https://kakuyomu.jp/works/999999",
                "https://unknown-site.example.org/novels/42/"
            ),
            extracted
        )
    }

    @Test
    fun buildPendingTitle_usesLowercaseHost() {
        assertEquals(
            "（未対応・保留）unknown-site.example.org",
            UrlNormalizer.buildPendingTitle("https://UNKNOWN-SITE.example.org/book/1")
        )
    }
}
