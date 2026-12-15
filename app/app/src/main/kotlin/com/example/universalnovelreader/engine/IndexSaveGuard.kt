package com.example.universalnovelreader.engine

/**
 * サイト側の確認画面（ボット検証・人間確認・年齢確認・ログイン画面など）により
 * 目次や本文が取得できなかったことを示す例外。
 */
class ChallengeOrAuthPageException(message: String) : IllegalStateException(message)

/**
 * 目次同期結果の保存前に通信エラー・空HTML・パース失敗・確認ページによる既存データ破壊を防ぐ共通ガード。
 * JavaScript（QuickJS / WebView）と YAML の両方から共用する。
 */
object IndexSaveGuard {

    private val placeholderTitles = setOf("", "無題", "untitled")

    private val challengeTitleMarkers = listOf(
        "しばらくお待ちください",
        "just a moment",
        "attention required",
        "checking your browser",
        "verify you are human",
        "human verification",
        "please wait",
        "access denied",
        "403 forbidden",
        "401 unauthorized",
        "年齢確認",
        "18歳未満",
        "ログイン"
    )

    private val authErrorMessageMarkers = listOf(
        "確認画面",
        "ボット検証",
        "しばらくお待ちください",
        "just a moment",
        "年齢確認",
        "ログイン",
        "http error code: 403",
        "http error code: 401",
        "403 forbidden",
        "401 unauthorized",
        "セッション"
    )

    fun isChallengeOrAuthTitle(title: String?): Boolean {
        val normalized = title?.trim()?.lowercase() ?: return false
        if (normalized.isEmpty()) return false
        return challengeTitleMarkers.any { marker -> normalized.contains(marker) }
    }

    fun isPlaceholderTitle(title: String?): Boolean {
        val normalized = title?.trim()?.lowercase() ?: return true
        return normalized in placeholderTitles || isChallengeOrAuthTitle(normalized)
    }

    fun isAuthErrorMessage(message: String?): Boolean {
        val normalized = message?.trim()?.lowercase() ?: return false
        if (normalized.isEmpty()) return false
        return authErrorMessageMarkers.any { marker -> normalized.contains(marker) }
    }

    /**
     * 異常な空パース結果や確認ページを保存前に拒否する。
     * @throws ChallengeOrAuthPageException 確認・認証ページ（0話）を検知した場合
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
            if (isChallengeOrAuthTitle(incomingTitle)) {
                throw ChallengeOrAuthPageException(
                    "サイト側の確認画面またはログイン画面が表示されたため取得できませんでした（設定 → サイト定義管理 からブラウザで開いて確認してください）"
                )
            }
            if (hasExistingNovel && (existingEpisodeCount > 0 || existingStoredEpisodeCount > 0)) {
                throw IllegalStateException("目次取得結果が空（0話）のため既存データを保護しました")
            }
            if (isPlaceholderTitle(incomingTitle)) {
                throw IllegalStateException("目次ページの取得または解析に失敗しました（エピソード0件）")
            }
        }
    }

    /**
     * 既存作品の有効なタイトルを「無題」・空文字・確認ページタイトルで上書きしないよう保護する。
     * 既存タイトルが「無題」や確認ページタイトル等で今回正常なタイトルが取れた場合は新しいタイトルを採用する。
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
