package com.example.universalnovelreader.engine

/**
 * 目次同期結果の保存前に通信エラー・空HTML・パース失敗による既存データ破壊を防ぐ共通ガード。
 * JavaScript（QuickJS / WebView）と YAML の両方から共用する。
 */
object IndexSaveGuard {

    private val placeholderTitles = setOf("", "無題", "untitled")

    fun isPlaceholderTitle(title: String?): Boolean {
        val normalized = title?.trim()?.lowercase() ?: return true
        return normalized in placeholderTitles
    }

    /**
     * 異常な空パース結果を保存前に拒否する。
     * @throws IllegalStateException 空HTMLや通信エラーによる0話結果を検知した場合
     */
    fun requireValidIndexResult(
        hasExistingNovel: Boolean,
        existingEpisodeCount: Int,
        existingStoredEpisodeCount: Int,
        incomingTitle: String,
        incomingEpisodeCount: Int
    ) {
        if (incomingEpisodeCount <= 0) {
            if (hasExistingNovel && (existingEpisodeCount > 0 || existingStoredEpisodeCount > 0)) {
                throw IllegalStateException("目次取得結果が空（0話）のため既存データを保護しました")
            }
            if (isPlaceholderTitle(incomingTitle)) {
                throw IllegalStateException("目次ページの取得または解析に失敗しました（エピソード0件）")
            }
        }
    }

    /**
     * 既存作品の有効なタイトルを「無題」や空文字で上書きしないよう保護する。
     * 既存タイトルが「無題」等で今回正常なタイトルが取れた場合は新しいタイトルを採用する。
     */
    fun resolveSafeTitle(incomingTitle: String, existingTitle: String?): String {
        val cleanIncoming = incomingTitle.trim()
        val cleanExisting = existingTitle?.trim().orEmpty()
        if (isPlaceholderTitle(cleanIncoming) && !isPlaceholderTitle(cleanExisting)) {
            return cleanExisting
        }
        return cleanIncoming.ifEmpty { cleanExisting.ifEmpty { "無題" } }
    }
}
