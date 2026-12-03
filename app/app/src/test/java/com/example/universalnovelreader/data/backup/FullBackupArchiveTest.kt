package com.example.universalnovelreader.data.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class FullBackupArchiveTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun createDummySqliteFile(): File {
        val f = tempFolder.newFile("universal_novel_reader.db")
        val header = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)
        f.writeBytes(header + ByteArray(64) { 0x42 })
        return f
    }

    @Test
    fun writeInspectAndExtractBackup_withCache_roundTripsAndRemapsImagePaths() {
        val dbFile = createDummySqliteFile()
        val oldFilesDir = tempFolder.newFolder("old_files")
        val cacheNovelsDir = File(oldFilesDir, "novels").apply { mkdirs() }
        val epDir = File(cacheNovelsDir, "1/episodes").apply { mkdirs() }
        val imgDir = File(epDir, "images").apply { mkdirs() }

        val imgFile = File(imgDir, "abc123.jpg").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val epJson = File(epDir, "1.json")
        epJson.writeText(
            """
            {
              "novelId": 1,
              "episodeIndex": 1,
              "episodeTitle": "第1話",
              "contentHtml": "<p>本文</p>",
              "images": ["/data/user/0/com.example.old/files/novels/1/episodes/images/abc123.jpg"]
            }
            """.trimIndent(),
            Charsets.UTF_8
        )

        val manifest = BackupManifest(
            formatVersion = 1,
            createdAt = "2026-12-03 23:30:00",
            dbVersion = 9,
            includeCache = true,
            novelCount = 3,
            episodeCount = 45,
            adapterCount = 4,
            cachedFileCount = 0
        )

        val baos = ByteArrayOutputStream()
        BackupArchiveCodec.writeBackupZip(
            outputStream = baos,
            manifest = manifest,
            dbFile = dbFile,
            autoSyncPayload = BackupAutoSyncPayload(enabled = true, intervalHours = 3),
            cacheNovelsDir = cacheNovelsDir
        )
        val zipBytes = baos.toByteArray()

        // 事前検査
        val inspected = BackupArchiveCodec.inspectBackupZip(ByteArrayInputStream(zipBytes), maxSupportedDbVersion = 9)
        assertTrue(inspected.includeCache)
        assertEquals(3, inspected.novelCount)
        assertEquals(2, inspected.cachedFileCount)

        // 展開と検証
        val stagingDir = tempFolder.newFolder("staging")
        BackupArchiveCodec.extractBackupZip(ByteArrayInputStream(zipBytes), stagingDir)

        val extractedDb = File(stagingDir, BackupArchiveCodec.ENTRY_DATABASE)
        assertTrue(BackupArchiveCodec.isValidSqliteFile(extractedDb))
        assertEquals(dbFile.readBytes().toList(), extractedDb.readBytes().toList())

        val extractedNovelsDir = File(stagingDir, "cache/novels")
        assertTrue(File(extractedNovelsDir, "1/episodes/images/abc123.jpg").exists())
        assertEquals(imgFile.length(), File(extractedNovelsDir, "1/episodes/images/abc123.jpg").length())

        // 別環境 filesDir への画像パスリマップ検証
        val newFilesDir = tempFolder.newFolder("new_files")
        BackupArchiveCodec.remapCachedImagePaths(extractedNovelsDir, newFilesDir)
        val updatedJson = File(extractedNovelsDir, "1/episodes/1.json").readText(Charsets.UTF_8)
        val expectedPath = "${newFilesDir.absolutePath.trimEnd('/', '\\')}/novels/1/episodes/images/abc123.jpg"
        assertTrue("Expected remapped path in: $updatedJson", updatedJson.contains(expectedPath.replace("\\", "\\\\")) || updatedJson.contains(expectedPath))
    }

    @Test
    fun writeBackupZip_withoutCache_omitsCacheEntries() {
        val dbFile = createDummySqliteFile()
        val cacheNovelsDir = tempFolder.newFolder("novels_ignored")
        File(cacheNovelsDir, "1/episodes").apply { mkdirs() }
        File(cacheNovelsDir, "1/episodes/1.json").writeText("{}", Charsets.UTF_8)

        val manifest = BackupManifest(
            createdAt = "2026-12-03 23:30:00",
            dbVersion = 9,
            includeCache = false,
            novelCount = 1,
            episodeCount = 10,
            adapterCount = 2,
            cachedFileCount = 0
        )

        val baos = ByteArrayOutputStream()
        BackupArchiveCodec.writeBackupZip(
            outputStream = baos,
            manifest = manifest,
            dbFile = dbFile,
            autoSyncPayload = null,
            cacheNovelsDir = cacheNovelsDir
        )

        val inspected = BackupArchiveCodec.inspectBackupZip(ByteArrayInputStream(baos.toByteArray()), 9)
        assertFalse(inspected.includeCache)
        assertEquals(0, inspected.cachedFileCount)

        val stagingDir = tempFolder.newFolder("staging_nocache")
        BackupArchiveCodec.extractBackupZip(ByteArrayInputStream(baos.toByteArray()), stagingDir)
        assertFalse(File(stagingDir, "cache/novels").exists())
    }

    @Test(expected = IOException::class)
    fun inspectBackupZip_rejectsNewerDbVersion() {
        val dbFile = createDummySqliteFile()
        val manifest = BackupManifest(
            createdAt = "2026-12-03 23:30:00",
            dbVersion = 99,
            includeCache = false,
            novelCount = 1,
            episodeCount = 1,
            adapterCount = 2,
            cachedFileCount = 0
        )
        val baos = ByteArrayOutputStream()
        BackupArchiveCodec.writeBackupZip(baos, manifest, dbFile, null, null)
        BackupArchiveCodec.inspectBackupZip(ByteArrayInputStream(baos.toByteArray()), maxSupportedDbVersion = 9)
    }

    @Test(expected = SecurityException::class)
    fun extractBackupZip_rejectsPathTraversal() {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            zos.putNextEntry(ZipEntry("../../evil.txt"))
            zos.write("bad".toByteArray())
            zos.closeEntry()
        }
        val stagingDir = tempFolder.newFolder("staging_evil")
        BackupArchiveCodec.extractBackupZip(ByteArrayInputStream(baos.toByteArray()), stagingDir)
    }

    @Test
    fun isValidSqliteFile_rejectsNonSqliteData() {
        val bad = tempFolder.newFile("corrupt.db").apply { writeText("not a sqlite file") }
        assertFalse(BackupArchiveCodec.isValidSqliteFile(bad))
    }
}
