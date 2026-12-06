package com.example.universalnovelreader.data.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DateTimeNormalizerTest {

    @Test
    fun normalize_parsesMultipleSiteFormats() {
        assertEquals("2026-12-04 12:00", DateTimeNormalizer.normalize("2026/12/04 12:00 (改)"))
        assertEquals("2026-12-04 00:00", DateTimeNormalizer.normalize("2026.12.04 00:00"))
        assertEquals("2026-07-06 04:29", DateTimeNormalizer.normalize("26/7/6 4:29"))
        assertEquals("2026-12-04 09:15", DateTimeNormalizer.normalize("2026-12-04T09:15:30+09:00"))
        assertEquals("2026-12-04 00:00", DateTimeNormalizer.normalize("2026年12月4日"))
        assertEquals("2026-12-04 18:45", DateTimeNormalizer.normalize("２０２６年１２月４日 １８時４５分"))
        assertNull(DateTimeNormalizer.normalize("日付なし"))
    }

    @Test
    fun resolveNovelUpdatedAt_prefersSiteDateOverCheckTimestamp() {
        val resolved = DateTimeNormalizer.resolveNovelUpdatedAt(
            episodeUpdatedAts = listOf("2026/11/01 10:00", "2026/12/04 20:30 (改)", "2026/12/01 08:00"),
            previousEpisodeCount = 2,
            newEpisodeCount = 3,
            existingLastUpdatedAt = "2026-11-01 10:00",
            checkTimestamp = "2026-12-06 12:00:00"
        )
        assertEquals("2026-12-04 20:30", resolved)
    }

    @Test
    fun resolveNovelUpdatedAt_fallsBackToCheckDateForPersonalSites() {
        // 初回取得（更新日なし）→ チェック日時を採用
        val first = DateTimeNormalizer.resolveNovelUpdatedAt(
            episodeUpdatedAts = listOf(null, ""),
            previousEpisodeCount = -1,
            newEpisodeCount = 5,
            existingLastUpdatedAt = null,
            checkTimestamp = "2026-12-01 10:00:00"
        )
        assertEquals("2026-12-01 10:00", first)

        // 変化なしチェック → 前回の更新日時を維持
        val unchanged = DateTimeNormalizer.resolveNovelUpdatedAt(
            episodeUpdatedAts = listOf(null, null),
            previousEpisodeCount = 5,
            newEpisodeCount = 5,
            existingLastUpdatedAt = first,
            checkTimestamp = "2026-12-06 12:00:00"
        )
        assertEquals("2026-12-01 10:00", unchanged)

        // 話数増加時 → 新しいチェック日時へ更新
        val added = DateTimeNormalizer.resolveNovelUpdatedAt(
            episodeUpdatedAts = listOf(null, null),
            previousEpisodeCount = 5,
            newEpisodeCount = 6,
            existingLastUpdatedAt = first,
            checkTimestamp = "2026-12-06 12:00:00"
        )
        assertEquals("2026-12-06 12:00", added)
    }
}
