package com.example.universalnovelreader.core.parser

import com.example.universalnovelreader.data.model.Novel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SyosetuApiUpdateCheckerTest {

    @Test
    fun extractNcode_identifiesNormalAndR18() {
        assertEquals("n1234ab" to false, SyosetuApiUpdateChecker.extractNcode("https://ncode.syosetu.com/n1234ab/"))
        assertEquals("n9999zz" to true, SyosetuApiUpdateChecker.extractNcode("https://novel18.syosetu.com/N9999ZZ"))
        assertNull(SyosetuApiUpdateChecker.extractNcode("https://kakuyomu.jp/works/123456"))
    }

    @Test
    fun buildBatchApiUrl_joinsNcodesWithLimit() {
        val url = SyosetuApiUpdateChecker.buildBatchApiUrl(
            "https://api.syosetu.com/novelapi/api/",
            listOf("N1111AA", "n2222bb")
        )
        assertEquals(
            "https://api.syosetu.com/novelapi/api/?out=json&of=n-ga-gl&lim=2&ncode=n1111aa-n2222bb",
            url
        )
    }

    @Test
    fun parseApiResponse_skipsAllcountAndParsesMeta() {
        val sampleJson = """
            [
              {"allcount": 2},
              {"ncode": "N1111AA", "general_all_no": 120, "general_lastup": "2026-12-06 10:30:00"},
              {"ncode": "N2222BB", "general_all_no": 1, "general_lastup": "2026-11-20 08:00:00"}
            ]
        """.trimIndent()

        val parsed = SyosetuApiUpdateChecker.parseApiResponse(sampleJson)
        assertEquals(2, parsed.size)
        assertEquals(120, parsed["n1111aa"]?.generalAllNo)
        assertEquals("2026-12-06 10:30", parsed["n1111aa"]?.generalLastupNormalized)
        assertEquals(1, parsed["n2222bb"]?.generalAllNo)
    }

    @Test
    fun needsFullIndexSync_skipsWhenCountAndLastupUnchanged() {
        val baseNovel = Novel(
            id = 1L,
            siteAdapterId = 1L,
            title = "テスト作品",
            topUrl = "https://ncode.syosetu.com/n1111aa/",
            lastEpisodeIndex = 120,
            lastUpdatedAt = "2026-12-06 10:30"
        )
        val sameMeta = SyosetuNovelMeta("n1111aa", 120, "2026-12-06 10:30")
        assertFalse(SyosetuApiUpdateChecker.needsFullIndexSync(baseNovel, sameMeta))

        // 話数が増えた場合は同期が必要
        val addedEpisodeMeta = SyosetuNovelMeta("n1111aa", 121, "2026-12-06 12:00")
        assertTrue(SyosetuApiUpdateChecker.needsFullIndexSync(baseNovel, addedEpisodeMeta))

        // 話数は同じでも改稿で最終更新日時が新しくなった場合は同期が必要
        val revisedMeta = SyosetuNovelMeta("n1111aa", 120, "2026-12-06 15:00")
        assertTrue(SyosetuApiUpdateChecker.needsFullIndexSync(baseNovel, revisedMeta))

        // API 未返却時は安全のためフォールバック同期
        assertTrue(SyosetuApiUpdateChecker.needsFullIndexSync(baseNovel, null))
    }

    @Test
    fun yamlAdapter_parsesUpdateCheckBlock() {
        val yaml = """
            metadata:
              id: "syosetu_standard"
              name: "小説家になろう"
            update_check:
              mode: "syosetu_api"
              api_url: "https://api.syosetu.com/novelapi/api/"
              r18_api_url: "https://api.syosetu.com/novel18api/api/"
              batch_size: 50
        """.trimIndent()
        val adapter = YamlJsoupAdapter(yaml)
        val uc = adapter.updateCheckConfig
        assertNotNull(uc)
        assertEquals("syosetu_api", uc?.mode)
        assertEquals("https://api.syosetu.com/novelapi/api/", uc?.apiUrl)
        assertEquals("https://api.syosetu.com/novel18api/api/", uc?.r18ApiUrl)
        assertEquals(50, uc?.batchSize)
    }

    @Test
    fun computeTailStartPage_handlesBoundariesAndDeletions() {
        assertNull(SyosetuApiUpdateChecker.computeTailStartPage(0, 10))
        assertNull(SyosetuApiUpdateChecker.computeTailStartPage(100, 101))
        assertEquals(2, SyosetuApiUpdateChecker.computeTailStartPage(101, 102))
        assertEquals(7, SyosetuApiUpdateChecker.computeTailStartPage(674, 675))
        assertEquals(7, SyosetuApiUpdateChecker.computeTailStartPage(700, 701))
        assertEquals(44, SyosetuApiUpdateChecker.computeTailStartPage(4367, 4368))
        // 話数減少（削除あり）は安全のため全同期（null）
        assertNull(SyosetuApiUpdateChecker.computeTailStartPage(674, 670))
    }

    @Test
    fun buildPageUrl_appendsQueryParamCleanly() {
        assertEquals(
            "https://ncode.syosetu.com/n1234ab/",
            SyosetuApiUpdateChecker.buildPageUrl("https://ncode.syosetu.com/n1234ab", 1)
        )
        assertEquals(
            "https://ncode.syosetu.com/n1234ab/?p=7",
            SyosetuApiUpdateChecker.buildPageUrl("https://ncode.syosetu.com/n1234ab/", 7)
        )
        assertEquals(
            "https://novel18.syosetu.com/n9999zz/?p=44",
            SyosetuApiUpdateChecker.buildPageUrl("https://novel18.syosetu.com/n9999zz/?p=2#top", 44)
        )
    }

    @Test
    fun isTailSyncConsistent_validatesCountAndBoundaryUrls() {
        val baseOffset = 600
        val fetched = (601..675).map { "https://ncode.syosetu.com/n1234ab/$it/" }
        val existing = mapOf(
            601 to "https://ncode.syosetu.com/n1234ab/601/",
            674 to "http://ncode.syosetu.com/n1234ab/674"
        )
        // 正常追加（674 -> 675）
        assertTrue(
            SyosetuApiUpdateChecker.isTailSyncConsistent(
                baseOffset = baseOffset,
                existingEpisodeCount = 674,
                expectedTotalEpisodes = 675,
                fetchedTailUrls = fetched,
                existingUrlByIndex = existing
            )
        )
        // 合計話数不一致 -> フォールバック
        assertFalse(
            SyosetuApiUpdateChecker.isTailSyncConsistent(
                baseOffset = baseOffset,
                existingEpisodeCount = 674,
                expectedTotalEpisodes = 676,
                fetchedTailUrls = fetched,
                existingUrlByIndex = existing
            )
        )
        // 過去話削除で601話目のURLがズレた -> フォールバック
        val shiftedExisting = existing + (601 to "https://ncode.syosetu.com/n1234ab/600/")
        assertFalse(
            SyosetuApiUpdateChecker.isTailSyncConsistent(
                baseOffset = baseOffset,
                existingEpisodeCount = 674,
                expectedTotalEpisodes = 675,
                fetchedTailUrls = fetched,
                existingUrlByIndex = shiftedExisting
            )
        )
    }
}
