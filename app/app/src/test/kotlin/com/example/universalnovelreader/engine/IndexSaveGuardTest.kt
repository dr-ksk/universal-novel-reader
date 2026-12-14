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
    }
}
