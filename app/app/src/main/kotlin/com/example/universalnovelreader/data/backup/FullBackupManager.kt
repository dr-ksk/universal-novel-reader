package com.example.universalnovelreader.data.backup

import android.content.Context
import android.net.Uri
import com.example.universalnovelreader.data.db.DatabaseHelper
import com.example.universalnovelreader.data.db.NovelRepository
import com.example.universalnovelreader.worker.AutoSyncManager
import com.example.universalnovelreader.worker.AutoSyncSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

@Serializable
data class BackupManifest(
    val formatVersion: Int = 1,
    val appName: String = "万能小説",
    val createdAt: String,
    val dbVersion: Int,
    val includeCache: Boolean,
    val novelCount: Int,
    val episodeCount: Int,
    val adapterCount: Int,
    val cachedFileCount: Int
)

@Serializable
data class BackupAutoSyncPayload(
    val enabled: Boolean = false,
    val intervalHours: Int = 6,
    val wifiOnly: Boolean = true,
    val notifyOnNewEpisodes: Boolean = true,
    val lastSyncAt: String? = null,
    val lastSyncSummary: String? = null
)

/**
 * Android 非依存の ZIP アーカイブ作成・検査・安全展開・パスリマップ処理。
 */
object BackupArchiveCodec {
    const val ENTRY_MANIFEST = "manifest.json"
    const val ENTRY_DATABASE = "database/${DatabaseHelper.DATABASE_NAME}"
    const val ENTRY_AUTO_SYNC = "prefs/auto_sync.json"
    const val PREFIX_CACHE = "cache/novels/"

    private val SQLITE_MAGIC = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)

    val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
    }

    /**
     * 指定されたファイル群を 1 つの ZIP ストリームに書き込む。
     * 先頭に manifest.json を配置することで復元前検査を高速化する。
     */
    fun writeBackupZip(
        outputStream: OutputStream,
        manifest: BackupManifest,
        dbFile: File,
        autoSyncPayload: BackupAutoSyncPayload?,
        cacheNovelsDir: File?,
        onProgress: (String) -> Unit = {}
    ) {
        val cacheFiles = if (manifest.includeCache && cacheNovelsDir != null && cacheNovelsDir.exists()) {
            collectFilesRecursively(cacheNovelsDir)
        } else {
            emptyList()
        }

        val finalManifest = manifest.copy(cachedFileCount = cacheFiles.size)

        ZipOutputStream(BufferedOutputStream(outputStream)).use { zos ->
            // 1. manifest.json（先頭）
            writeBytesEntry(zos, ENTRY_MANIFEST, json.encodeToString(finalManifest).toByteArray(Charsets.UTF_8))

            // 2. SQLite DB 本体
            onProgress("データベースをバックアップ中...")
            writeFileEntry(zos, ENTRY_DATABASE, dbFile)

            // 3. 定期更新設定
            if (autoSyncPayload != null) {
                writeBytesEntry(
                    zos,
                    ENTRY_AUTO_SYNC,
                    json.encodeToString(autoSyncPayload).toByteArray(Charsets.UTF_8)
                )
            }

            // 4. 本文・挿絵キャッシュ
            if (manifest.includeCache && cacheNovelsDir != null && cacheFiles.isNotEmpty()) {
                val basePath = cacheNovelsDir.canonicalFile
                cacheFiles.forEachIndexed { idx, file ->
                    if (idx == 0 || (idx + 1) % 25 == 0 || idx == cacheFiles.lastIndex) {
                        onProgress("本文・挿絵キャッシュを圧縮中 (${idx + 1}/${cacheFiles.size})...")
                    }
                    val relPath = file.canonicalFile.relativeTo(basePath).path.replace('\\', '/')
                    writeFileEntry(zos, "$PREFIX_CACHE$relPath", file)
                }
            }
        }
    }

    /**
     * ZIP ストリームから manifest.json と必須エントリの存在を検査する。
     */
    fun inspectBackupZip(inputStream: InputStream, maxSupportedDbVersion: Int): BackupManifest {
        var manifest: BackupManifest? = null
        var hasDatabase = false

        ZipInputStream(BufferedInputStream(inputStream)).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                val name = entry.name
                validateEntryName(name)
                when (name) {
                    ENTRY_MANIFEST -> {
                        val text = zis.readBytes().toString(Charsets.UTF_8)
                        manifest = json.decodeFromString<BackupManifest>(text)
                    }
                    ENTRY_DATABASE -> {
                        hasDatabase = true
                    }
                }
                zis.closeEntry()
                if (manifest != null && hasDatabase) {
                    break
                }
            }
        }

        val foundManifest = manifest
            ?: throw IOException("バックアップ情報 (manifest.json) が見つかりません。万能小説のフルバックアップZIPを選択してください。")
        if (!hasDatabase) {
            throw IOException("データベースファイルが含まれていない不正なバックアップです。")
        }
        if (foundManifest.dbVersion > maxSupportedDbVersion) {
            throw IOException(
                "より新しいバージョンのアプリで作成されたバックアップです (DB v${foundManifest.dbVersion} > v$maxSupportedDbVersion)。アプリを更新してから復元してください。"
            )
        }
        return foundManifest
    }

    /**
     * ZIP スリップ対策を行いつつ、指定ステージングディレクトリへ展開する。
     */
    fun extractBackupZip(
        inputStream: InputStream,
        stagingDir: File,
        onProgress: (String) -> Unit = {}
    ) {
        if (!stagingDir.exists()) stagingDir.mkdirs()
        val canonicalRoot = stagingDir.canonicalFile
        var extractedCount = 0

        ZipInputStream(BufferedInputStream(inputStream)).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                val name = entry.name
                validateEntryName(name)

                val outFile = File(canonicalRoot, name).canonicalFile
                if (!outFile.path.startsWith(canonicalRoot.path + File.separator)) {
                    throw SecurityException("不正なパスが含まれています: $name")
                }

                if (entry.isDirectory) {
                    outFile.mkdirs()
                } else {
                    outFile.parentFile?.mkdirs()
                    FileOutputStream(outFile).use { fos ->
                        zis.copyTo(fos)
                    }
                    extractedCount++
                    if (extractedCount == 1 || extractedCount % 30 == 0) {
                        onProgress("バックアップを展開中 (${extractedCount}ファイル)...")
                    }
                }
                zis.closeEntry()
            }
        }
    }

    /**
     * ファイルが有効な SQLite 3 データベースヘッダを持つか検証する。
     */
    fun isValidSqliteFile(file: File): Boolean {
        if (!file.exists() || file.length() < SQLITE_MAGIC.size) return false
        val header = ByteArray(SQLITE_MAGIC.size)
        FileInputStream(file).use { fis ->
            val read = fis.read(header)
            if (read != SQLITE_MAGIC.size) return false
        }
        return header.contentEquals(SQLITE_MAGIC)
    }

    /**
     * 別端末・別プロファイル環境へ復元した際でも挿絵画像が表示できるよう、
     * エピソードキャッシュ JSON 内の images 絶対パスを現環境の filesDir に書き換える。
     */
    fun remapCachedImagePaths(novelsDir: File, currentFilesDir: File) {
        if (!novelsDir.exists()) return
        val newBase = currentFilesDir.absolutePath.trimEnd('/', '\\')

        val allJsonFiles = collectFilesRecursively(novelsDir).filter {
            it.name.endsWith(".json", ignoreCase = true)
        }
        for (jsonFile in allJsonFiles) {
            try {
                val raw = jsonFile.readText(Charsets.UTF_8)
                val root = json.parseToJsonElement(raw).jsonObject
                val imagesElem = root["images"] as? JsonArray ?: continue
                if (imagesElem.isEmpty()) continue

                var modified = false
                val remapped = imagesElem.map { elem ->
                    val originalPath = (elem as? JsonPrimitive)?.contentOrNull
                    if (originalPath != null) {
                        val fixedPath = remapSingleImagePath(originalPath, newBase)
                        if (fixedPath != originalPath) {
                            modified = true
                        }
                        JsonPrimitive(fixedPath)
                    } else {
                        elem
                    }
                }
                if (modified) {
                    val updatedMap = root.toMutableMap()
                    updatedMap["images"] = JsonArray(remapped)
                    jsonFile.writeText(json.encodeToString(JsonObject(updatedMap)), Charsets.UTF_8)
                }
            } catch (_: Exception) {
                // 壊れた個別JSONはスキップして復元全体を止めない
            }
        }
    }

    fun remapSingleImagePath(originalPath: String, currentFilesDirPath: String): String {
        val normalized = originalPath.replace('\\', '/')
        val marker = "/novels/"
        val idx = normalized.indexOf(marker)
        if (idx < 0) return originalPath
        val relative = normalized.substring(idx) // "/novels/..."
        val cleanBase = currentFilesDirPath.trimEnd('/', '\\')
        return "$cleanBase$relative"
    }

    fun collectFilesRecursively(dir: File): List<File> {
        if (!dir.exists()) return emptyList()
        val result = mutableListOf<File>()
        fun walk(current: File) {
            val children = current.listFiles()?.sortedBy { it.name } ?: return
            for (child in children) {
                if (child.isDirectory) {
                    walk(child)
                } else if (child.isFile) {
                    result.add(child)
                }
            }
        }
        walk(dir)
        return result
    }

    private fun validateEntryName(name: String) {
        if (name.isBlank() || name.startsWith("/") || name.startsWith("\\") || name.contains("..")) {
            throw SecurityException("不正なZIPエントリ名です: $name")
        }
    }

    private fun writeBytesEntry(zos: ZipOutputStream, entryName: String, data: ByteArray) {
        zos.putNextEntry(ZipEntry(entryName))
        zos.write(data)
        zos.closeEntry()
    }

    private fun writeFileEntry(zos: ZipOutputStream, entryName: String, file: File) {
        zos.putNextEntry(ZipEntry(entryName))
        FileInputStream(file).use { fis ->
            fis.copyTo(zos)
        }
        zos.closeEntry()
    }
}

/**
 * Android アプリの SQLite DB・定期更新設定・本文＆挿絵キャッシュを
 * 単一 ZIP ファイルとしてバックアップ／完全復元するマネージャー。
 */
class FullBackupManager(
    private val context: Context,
    private val repository: NovelRepository
) {
    private val appContext = context.applicationContext

    fun defaultBackupFileName(): String {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
        return "universal_novel_reader_backup_$stamp.zip"
    }

    /**
     * フルバックアップ ZIP を SAF で選択された保存先 URI に作成する。
     */
    suspend fun createBackup(
        targetUri: Uri,
        includeCache: Boolean,
        onProgress: (String) -> Unit = {}
    ): Result<BackupManifest> = withContext(Dispatchers.IO) {
        try {
            onProgress("データベースを同期中...")
            repository.checkpointDatabase()

            val dbFile = appContext.getDatabasePath(DatabaseHelper.DATABASE_NAME)
            if (!dbFile.exists()) {
                return@withContext Result.failure(IOException("データベースファイルが見つかりません"))
            }

            val (novelCount, episodeCount, adapterCount) = repository.getDatabaseCounts()
            val cacheDir = File(appContext.filesDir, "novels")
            val cachedCount = if (includeCache) BackupArchiveCodec.collectFilesRecursively(cacheDir).size else 0

            val createdAt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
            val manifest = BackupManifest(
                formatVersion = 1,
                createdAt = createdAt,
                dbVersion = DatabaseHelper.DATABASE_VERSION,
                includeCache = includeCache,
                novelCount = novelCount,
                episodeCount = episodeCount,
                adapterCount = adapterCount,
                cachedFileCount = cachedCount
            )

            val autoSync = AutoSyncManager.loadSettings(appContext)
            val autoSyncPayload = BackupAutoSyncPayload(
                enabled = autoSync.enabled,
                intervalHours = autoSync.intervalHours,
                wifiOnly = autoSync.wifiOnly,
                notifyOnNewEpisodes = autoSync.notifyOnNewEpisodes,
                lastSyncAt = autoSync.lastSyncAt,
                lastSyncSummary = autoSync.lastSyncSummary
            )

            val outputStream = appContext.contentResolver.openOutputStream(targetUri, "wt")
                ?: return@withContext Result.failure(IOException("保存先ファイルを開けませんでした"))

            outputStream.use { out ->
                BackupArchiveCodec.writeBackupZip(
                    outputStream = out,
                    manifest = manifest,
                    dbFile = dbFile,
                    autoSyncPayload = autoSyncPayload,
                    cacheNovelsDir = if (includeCache) cacheDir else null,
                    onProgress = onProgress
                )
            }

            Result.success(manifest)
        } catch (e: Exception) {
            e.printStackTrace()
            Result.failure(e)
        }
    }

    /**
     * 復元前の確認ダイアログ用に ZIP 内の manifest.json を検査する。
     */
    suspend fun inspectBackup(sourceUri: Uri): Result<BackupManifest> = withContext(Dispatchers.IO) {
        try {
            val input = appContext.contentResolver.openInputStream(sourceUri)
                ?: return@withContext Result.failure(IOException("バックアップファイルを開けませんでした"))
            val manifest = input.use { stream ->
                BackupArchiveCodec.inspectBackupZip(stream, DatabaseHelper.DATABASE_VERSION)
            }
            Result.success(manifest)
        } catch (e: Exception) {
            e.printStackTrace()
            Result.failure(e)
        }
    }

    /**
     * バックアップ ZIP からアプリデータを完全復元する。
     * - 既存の DB とキャッシュは安全に差し替えられる
     * - キャッシュを含まないバックアップの場合は既存キャッシュおよび DB のキャッシュ済みフラグをクリアする
     */
    suspend fun restoreBackup(
        sourceUri: Uri,
        onProgress: (String) -> Unit = {}
    ): Result<BackupManifest> = withContext(Dispatchers.IO) {
        val stagingDir = File(appContext.cacheDir, "unr_restore_${System.currentTimeMillis()}")
        val rollbackDbFile = File(appContext.cacheDir, "unr_rollback_${System.currentTimeMillis()}.db")
        try {
            onProgress("バックアップを読み込み中...")
            val input = appContext.contentResolver.openInputStream(sourceUri)
                ?: return@withContext Result.failure(IOException("バックアップファイルを開けませんでした"))

            input.use { stream ->
                BackupArchiveCodec.extractBackupZip(stream, stagingDir, onProgress)
            }

            val manifestFile = File(stagingDir, BackupArchiveCodec.ENTRY_MANIFEST)
            if (!manifestFile.exists()) {
                return@withContext Result.failure(IOException("manifest.json が見つかりません"))
            }
            val manifest = BackupArchiveCodec.json.decodeFromString<BackupManifest>(
                manifestFile.readText(Charsets.UTF_8)
            )
            if (manifest.dbVersion > DatabaseHelper.DATABASE_VERSION) {
                return@withContext Result.failure(
                    IOException("新しいバージョンのアプリで作成されたバックアップのため復元できません (DB v${manifest.dbVersion})")
                )
            }

            val stagedDb = File(stagingDir, BackupArchiveCodec.ENTRY_DATABASE)
            if (!BackupArchiveCodec.isValidSqliteFile(stagedDb)) {
                return@withContext Result.failure(IOException("バックアップ内のデータベースが破損しています"))
            }

            onProgress("データベースを復元中...")
            repository.checkpointDatabase()
            val dbFile = appContext.getDatabasePath(DatabaseHelper.DATABASE_NAME)
            dbFile.parentFile?.mkdirs()
            if (dbFile.exists()) {
                dbFile.copyTo(rollbackDbFile, overwrite = true)
            }

            repository.closeDatabase()
            try {
                deleteSqliteSidecars(dbFile)
                stagedDb.copyTo(dbFile, overwrite = true)
                repository.reopenDatabase()
            } catch (dbErr: Exception) {
                // DB 復元に失敗した場合は元 DB をロールバック
                if (rollbackDbFile.exists()) {
                    deleteSqliteSidecars(dbFile)
                    rollbackDbFile.copyTo(dbFile, overwrite = true)
                    repository.reopenDatabase()
                }
                throw dbErr
            }

            // キャッシュ復元（キャッシュなしバックアップでも既存キャッシュはクリアして不整合を防止）
            onProgress(
                if (manifest.includeCache) "本文・挿絵キャッシュを復元中..." else "既存キャッシュをクリア中..."
            )
            val targetNovelsDir = File(appContext.filesDir, "novels")
            if (targetNovelsDir.exists()) {
                targetNovelsDir.deleteRecursively()
            }

            val stagedCacheDir = File(stagingDir, "cache/novels")
            if (manifest.includeCache && stagedCacheDir.exists()) {
                copyDirectory(stagedCacheDir, targetNovelsDir)
                BackupArchiveCodec.remapCachedImagePaths(targetNovelsDir, appContext.filesDir)
            } else if (!manifest.includeCache) {
                repository.clearAllEpisodeCacheMetadata()
            }

            // 定期更新設定の復元
            val autoSyncFile = File(stagingDir, BackupArchiveCodec.ENTRY_AUTO_SYNC)
            if (autoSyncFile.exists()) {
                try {
                    val payload = BackupArchiveCodec.json.decodeFromString<BackupAutoSyncPayload>(
                        autoSyncFile.readText(Charsets.UTF_8)
                    )
                    AutoSyncManager.saveAndApply(
                        appContext,
                        AutoSyncSettings(
                            enabled = payload.enabled,
                            intervalHours = payload.intervalHours,
                            wifiOnly = payload.wifiOnly,
                            notifyOnNewEpisodes = payload.notifyOnNewEpisodes,
                            lastSyncAt = payload.lastSyncAt,
                            lastSyncSummary = payload.lastSyncSummary
                        )
                    )
                    if (payload.lastSyncAt != null && payload.lastSyncSummary != null) {
                        AutoSyncManager.recordLastSync(appContext, payload.lastSyncAt, payload.lastSyncSummary)
                    }
                } catch (prefErr: Exception) {
                    prefErr.printStackTrace()
                }
            }

            Result.success(manifest)
        } catch (e: Exception) {
            e.printStackTrace()
            Result.failure(e)
        } finally {
            stagingDir.deleteRecursively()
            if (rollbackDbFile.exists()) rollbackDbFile.delete()
        }
    }

    private fun deleteSqliteSidecars(dbFile: File) {
        if (dbFile.exists()) dbFile.delete()
        listOf("-wal", "-shm", "-journal").forEach { suffix ->
            val f = File(dbFile.path + suffix)
            if (f.exists()) f.delete()
        }
    }

    private fun copyDirectory(sourceDir: File, targetDir: File) {
        if (!targetDir.exists()) targetDir.mkdirs()
        sourceDir.listFiles()?.forEach { child ->
            val dest = File(targetDir, child.name)
            if (child.isDirectory) {
                copyDirectory(child, dest)
            } else if (child.isFile) {
                child.copyTo(dest, overwrite = true)
            }
        }
    }
}
