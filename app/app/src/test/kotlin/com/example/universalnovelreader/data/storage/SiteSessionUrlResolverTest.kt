package com.example.universalnovelreader.data.storage

import com.example.universalnovelreader.data.model.Novel
import com.example.universalnovelreader.data.model.SiteAdapter
import org.junit.Assert.assertEquals
import org.junit.Test

class SiteSessionUrlResolverTest {

    @Test
    fun guessHomeUrlFromPattern_extractsCanonicalHosts() {
        assertEquals(
            "https://syosetu.org/",
            SiteSessionUrlResolver.guessHomeUrlFromPattern("""^https?://(h\.)?syosetu\.org/novel/\d+(/.*)?$""")
        )
        assertEquals(
            "https://ncode.syosetu.com/",
            SiteSessionUrlResolver.guessHomeUrlFromPattern("""^https?://(ncode|novel18)\.syosetu\.com/[a-z0-9]+(/.*)?$""")
        )
        assertEquals(
            "https://kakuyomu.jp/",
            SiteSessionUrlResolver.guessHomeUrlFromPattern("""^https?://kakuyomu\.jp/works/\d+(/.*)?$""")
        )
    }

    @Test
    fun resolveInitialUrl_prefersAlertSampleThenMatchingNovelThenPattern() {
        val adapter = SiteAdapter(
            id = 4L,
            adapterId = "hameln_standard",
            name = "ハーメルン",
            domainPattern = """^https?://(h\.)?syosetu\.org/novel/\d+(/.*)?$""",
            content = ""
        )
        val novel = Novel(
            id = 218L,
            siteAdapterId = 4L,
            title = "作品A",
            topUrl = "https://syosetu.org/novel/427987/"
        )

        assertEquals(
            "https://syosetu.org/novel/999999/",
            SiteSessionUrlResolver.resolveInitialUrl(
                adapter = adapter,
                alertSampleUrl = "https://syosetu.org/novel/999999/",
                matchingNovels = listOf(novel)
            )
        )
        assertEquals(
            "https://syosetu.org/novel/427987/",
            SiteSessionUrlResolver.resolveInitialUrl(
                adapter = adapter,
                alertSampleUrl = null,
                matchingNovels = listOf(novel)
            )
        )
        assertEquals(
            "https://syosetu.org/",
            SiteSessionUrlResolver.resolveInitialUrl(
                adapter = adapter,
                alertSampleUrl = null,
                matchingNovels = emptyList()
            )
        )
    }
}
