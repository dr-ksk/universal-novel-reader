package com.example.universalnovelreader.data.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ActivityLogRingBufferTest {

    @Test
    fun append_capsAtMaxEntriesAndReturnsNewestFirst() {
        val buf = ActivityLogRingBuffer(maxEntries = 3)
        buf.append(ActivityLogEntry("10:00:01", ActivityLogLevel.INFO, "msg1"))
        buf.append(ActivityLogEntry("10:00:02", ActivityLogLevel.INFO, "msg2"))
        buf.append(ActivityLogEntry("10:00:03", ActivityLogLevel.SUCCESS, "msg3"))
        val newestFirst = buf.append(ActivityLogEntry("10:00:04", ActivityLogLevel.WARN, "msg4"))

        assertEquals(3, newestFirst.size)
        assertEquals(listOf("msg4", "msg3", "msg2"), newestFirst.map { it.message })
        assertEquals(listOf("msg2", "msg3", "msg4"), buf.snapshotOldestFirst().map { it.message })
    }

    @Test
    fun loadAll_trimsOverflowAndClearEmpties() {
        val buf = ActivityLogRingBuffer(maxEntries = 2)
        buf.loadAll(
            listOf(
                ActivityLogEntry("10:00:01", ActivityLogLevel.INFO, "a"),
                ActivityLogEntry("10:00:02", ActivityLogLevel.INFO, "b"),
                ActivityLogEntry("10:00:03", ActivityLogLevel.ERROR, "c")
            )
        )
        assertEquals(listOf("c", "b"), buf.snapshotNewestFirst().map { it.message })
        assertTrue(buf.clear().isEmpty())
        assertTrue(buf.snapshotNewestFirst().isEmpty())
    }
}
