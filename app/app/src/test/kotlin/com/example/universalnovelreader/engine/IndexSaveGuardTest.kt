package com.example.universalnovelreader.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class IndexSaveGuardTest {

    @Test
    fun rejectsZeroEpisodesForExistingNovelWithEpisodes() {
        assertThrows(IllegalStateException::class.java) {
            IndexSaveGuard.requireValidIndexResult(
                hasExistingNovel = true,
                existingEpisodeCount = 120,
                existingStoredEpisodeCount = 120,
                incomingTitle = "無題",
                incomingEpisodeCount = 0
            )
        }
    }

    @Test
    fun rejectsZeroEpisodesEvenWhenLastEpisodeIndexWasZeroButStoredRowsExist() {
        assertThrows(IllegalStateException::class.java) {
            IndexSaveGuard.requireValidIndexResult(
                hasExistingNovel = true,
                existingEpisodeCount = 0,
                existingStoredEpisodeCount = 243,
                incomingTitle = "無題",
                incomingEpisodeCount = 0
            )
        }
    }

    @Test
    fun rejectsZeroEpisodesWithPlaceholderTitleForNewNovel() {
        assertThrows(IllegalStateException::class.java) {
            IndexSaveGuard.requireValidIndexResult(
                hasExistingNovel = false,
                existingEpisodeCount = 0,
                existingStoredEpisodeCount = 0,
                incomingTitle = "無題",
                incomingEpisodeCount = 0
            )
        }
    }

    @Test
    fun resolveSafeTitle_preservesExistingValidTitleAgainstPlaceholder() {
        assertEquals("異世界のんびり農家", IndexSaveGuard.resolveSafeTitle("無題", "異世界のんびり農家"))
        assertEquals("異世界のんびり農家", IndexSaveGuard.resolveSafeTitle("", "異世界のんびり農家"))
    }

    @Test
    fun resolveSafeTitle_recoversFromPlaceholderExistingTitle() {
        assertEquals("極東救世主伝説", IndexSaveGuard.resolveSafeTitle("極東救世主伝説", "無題"))
        assertEquals("新作タイトル", IndexSaveGuard.resolveSafeTitle("新作タイトル", null))
        assertEquals("回復タイトル", IndexSaveGuard.resolveSafeTitle("回復タイトル", "しばらくお待ちください..."))
    }

    @Test
    fun rejectsChallengeOrAuthTitleWithZeroEpisodes() {
        assertThrows(ChallengeOrAuthPageException::class.java) {
            IndexSaveGuard.requireValidIndexResult(
                hasExistingNovel = false,
                existingEpisodeCount = 0,
                existingStoredEpisodeCount = 0,
                incomingTitle = "しばらくお待ちください...",
                incomingEpisodeCount = 0
            )
        }
        assertThrows(ChallengeOrAuthPageException::class.java) {
            IndexSaveGuard.requireValidIndexResult(
                hasExistingNovel = true,
                existingEpisodeCount = 0,
                existingStoredEpisodeCount = 0,
                incomingTitle = "Just a moment...",
                incomingEpisodeCount = 0
            )
        }
    }

    @Test
    fun detectsAuthErrorMessages() {
        assertEquals(true, IndexSaveGuard.isAuthErrorMessage("HTTP error code: 403 for URL: https://syosetu.org/"))
        assertEquals(true, IndexSaveGuard.isAuthErrorMessage("年齢確認ページが表示されました"))
        assertEquals(true, IndexSaveGuard.isAuthErrorMessage("サイト側の確認画面またはログイン画面が表示されたため取得できませんでした"))
        assertEquals(false, IndexSaveGuard.isAuthErrorMessage("タイムアウトしました"))
    }
}
