package com.example.universalnovelreader.ui.bookshelf

import com.example.universalnovelreader.data.model.Novel
import com.example.universalnovelreader.data.model.SiteAdapter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BookshelfOrganizerTest {

    private val adapters = mapOf(
        1L to SiteAdapter(id = 1L, adapterId = "syosetu", name = "小説家になろう", domainPattern = ".*", content = ""),
        2L to SiteAdapter(id = 2L, adapterId = "kakuyomu", name = "カクヨム", domainPattern = ".*", content = "")
    )

    private val sampleNovels = listOf(
        Novel(
            id = 1L,
            siteAdapterId = 1L,
            title = "うさぎの冒険",
            author = "佐藤",
            topUrl = "https://ncode.syosetu.com/n1/",
            lastUpdatedAt = "2026-12-01 10:00",
            lastReadAt = "2026-12-05 20:00:00",
            createdAt = "2026-11-01 00:00:00"
        ),
        Novel(
            id = 2L,
            siteAdapterId = 2L,
            title = "あいうえお戦記",
            author = "青木",
            topUrl = "https://kakuyomu.jp/works/2",
            lastUpdatedAt = "2026-12-06 09:00",
            lastReadAt = null,
            createdAt = "2026-11-10 00:00:00"
        ),
        Novel(
            id = 3L,
            siteAdapterId = 1L,
            title = "Alpha Story",
            author = "佐藤",
            topUrl = "https://ncode.syosetu.com/n3/",
            lastUpdatedAt = "2026-12-03 15:00",
            lastReadAt = "2026-12-02 12:00:00",
            createdAt = "2026-11-20 00:00:00"
        ),
        Novel(
            id = 4L,
            siteAdapterId = null,
            title = "（未対応・保留）example.com",
            author = "",
            topUrl = "https://example.com/book/4",
            lastCheckedAt = "2026-12-04 08:00:00",
            lastUpdatedAt = null,
            lastReadAt = null,
            createdAt = "2026-12-04 08:00:00"
        )
    )

    @Test
    fun sortNovels_byUpdatedAtDesc_usesLastUpdatedAndFallbackCheckDate() {
        val sorted = BookshelfOrganizer.sortNovels(
            sampleNovels,
            TabSortOption(BookshelfSortField.UPDATED_AT, SortDirection.DESC)
        )
        assertEquals(listOf(2L, 4L, 3L, 1L), sorted.map { it.id })
    }

    @Test
    fun sortNovels_byLastRead_keepsUnreadAtBottomInBothDirections() {
        val desc = BookshelfOrganizer.sortNovels(
            sampleNovels,
            TabSortOption(BookshelfSortField.LAST_READ, SortDirection.DESC)
        )
        assertEquals(listOf(1L, 3L), desc.take(2).map { it.id })

        val asc = BookshelfOrganizer.sortNovels(
            sampleNovels,
            TabSortOption(BookshelfSortField.LAST_READ, SortDirection.ASC)
        )
        assertEquals(listOf(3L, 1L), asc.take(2).map { it.id })
    }

    @Test
    fun groupNovels_byAuthor_ordersGroupsAndItemsBySelectedSort() {
        // 更新日降順: 青木(12/06) -> 未同期(12/04) -> 佐藤(12/03)
        val byUpdated = BookshelfOrganizer.groupNovels(
            sampleNovels,
            BookshelfTab.BY_AUTHOR,
            TabSortOption(BookshelfSortField.UPDATED_AT, SortDirection.DESC),
            adapters
        )
        assertEquals(listOf("青木", BookshelfOrganizer.UNKNOWN_AUTHOR_LABEL, "佐藤"), byUpdated.map { it.title })
        // 佐藤グループ内も更新日降順 (id=3 -> id=1)
        assertEquals(listOf(3L, 1L), byUpdated.last().novels.map { it.id })

        // 名前順（辞書順・昇順）: 特殊グループ（作者不明・未同期）は末尾
        val byName = BookshelfOrganizer.groupNovels(
            sampleNovels,
            BookshelfTab.BY_AUTHOR,
            TabSortOption(BookshelfSortField.NAME, SortDirection.ASC),
            adapters
        )
        assertEquals(BookshelfOrganizer.UNKNOWN_AUTHOR_LABEL, byName.last().title)
        assertTrue(byName.last().isSpecialGroup)
    }

    @Test
    fun groupNovels_bySite_separatesUnsupportedGroupAtBottomForNameSort() {
        val byName = BookshelfOrganizer.groupNovels(
            sampleNovels,
            BookshelfTab.BY_SITE,
            TabSortOption(BookshelfSortField.NAME, SortDirection.ASC),
            adapters
        )
        assertEquals(3, byName.size)
        assertEquals(BookshelfOrganizer.UNSUPPORTED_SITE_LABEL, byName.last().title)
        assertEquals(listOf(4L), byName.last().novels.map { it.id })
    }
}
