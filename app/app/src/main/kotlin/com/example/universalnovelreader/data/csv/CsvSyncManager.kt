package com.example.universalnovelreader.data.csv

import android.content.Context
import android.net.Uri
import com.example.universalnovelreader.core.parser.SiteAdapterManager
import com.example.universalnovelreader.core.parser.UrlRegistrationStatus
import com.example.universalnovelreader.data.db.NovelRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * URL リストの軽量エクスポート（URLのみ）および差分取り込み＋自動同期を担うマネージャー。
 */
class CsvSyncManager(
    private val context: Context,
    private val repository: NovelRepository
) {
    /**
     * 本棚の全作品 URL を 1 行 1 URL のプレーンテキストとして生成する。
     * （タイトル・作者など URL から再取得可能なメタ情報は含めない）
     */
    suspend fun buildUrlListText(): Pair<String, Int> = withContext(Dispatchers.IO) {
        val novels = repository.getAllNovels()
        val text = novels.joinToString(separator = "\n") { it.topUrl } +
            if (novels.isNotEmpty()) "\n" else ""
        text to novels.size
    }

    /**
     * SAF で選択された保存先 URI へ URL リスト (.txt) を直接書き出す。
     */
    suspend fun exportUrlListToUri(targetUri: Uri): Result<Int> = withContext(Dispatchers.IO) {
        try {
            val (text, count) = buildUrlListText()
            val out = context.contentResolver.openOutputStream(targetUri, "wt")
                ?: return@withContext Result.failure(IOException("保存先ファイルを開けませんでした"))
            out.use { stream ->
                stream.write(text.toByteArray(Charsets.UTF_8))
                stream.flush()
            }
            Result.success(count)
        } catch (e: Exception) {
            e.printStackTrace()
            Result.failure(e)
        }
    }

    /**
     * テキストまたは CSV から URL を抽出し、差分取り込みと自動目次同期を実行する。
     * - 既存登録済み URL: スキップ（未対応保留だったものが対応済みになっていれば昇格同期）
     * - 対応アダプターありの新規 URL: 自動で目次同期して登録
     * - 対応アダプターなしの新規 URL: 「未対応（保留）」として仮登録
     */
    suspend fun importUrlsAndSync(
        rawText: String,
        adapterManager: SiteAdapterManager,
        onProgress: (current: Int, total: Int, url: String) -> Unit = { _, _, _ -> }
    ): UrlImportSummary = withContext(Dispatchers.IO) {
        val urls = UrlNormalizer.extractUrlsFromText(rawText)
        if (urls.isEmpty()) {
            return@withContext UrlImportSummary(
                totalExtracted = 0,
                syncedCount = 0,
                pendingUnsupportedUrls = emptyList(),
                skippedExistingCount = 0,
                failedItems = emptyList()
            )
        }

        var syncedCount = 0
        var skippedExistingCount = 0
        val pendingUnsupportedUrls = mutableListOf<String>()
        val failedItems = mutableListOf<FailedUrlItem>()

        for ((index, url) in urls.withIndex()) {
            onProgress(index + 1, urls.size, url)
            val result = adapterManager.registerOrSyncUrl(url)
            when (result.status) {
                UrlRegistrationStatus.SYNCED -> syncedCount++
                UrlRegistrationStatus.ALREADY_EXISTS -> skippedExistingCount++
                UrlRegistrationStatus.PENDING_UNSUPPORTED -> pendingUnsupportedUrls.add(result.normalizedUrl)
                UrlRegistrationStatus.SYNC_FAILED -> {
                    failedItems.add(
                        FailedUrlItem(
                            url = result.normalizedUrl,
                            reason = result.errorMessage ?: "同期に失敗しました"
                        )
                    )
                }
            }

            // サーバー負荷軽減のため、ネットワーク通信を行った直後のみ安全ウェイトを挟む
            if (result.performedNetworkRequest && index < urls.lastIndex) {
                delay(1200L)
            }
        }

        UrlImportSummary(
            totalExtracted = urls.size,
            syncedCount = syncedCount,
            pendingUnsupportedUrls = pendingUnsupportedUrls,
            skippedExistingCount = skippedExistingCount,
            failedItems = failedItems
        )
    }

    data class FailedUrlItem(
        val url: String,
        val reason: String
    )

    data class UrlImportSummary(
        val totalExtracted: Int,
        val syncedCount: Int,
        val pendingUnsupportedUrls: List<String>,
        val skippedExistingCount: Int,
        val failedItems: List<FailedUrlItem>
    )
}
