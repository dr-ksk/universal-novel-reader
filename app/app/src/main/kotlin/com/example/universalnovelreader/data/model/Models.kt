package com.example.universalnovelreader.data.model

import kotlinx.serialization.Serializable

@Serializable
data class SiteAdapter(
    val id: Long = 0,
    val adapterId: String,
    val name: String,
    val domainPattern: String,
    val adapterType: String = "yaml", // "yaml" または "javascript"
    val content: String,             // YAML定義 または JSスクリプト
    val customCss: String? = null,   // ドメイン専用カスタムCSS
    val version: String = "1.0.0",
    val isBuiltin: Boolean = false,
    val isEnabled: Boolean = true,
    val createdAt: String = "",
    val updatedAt: String = ""
)

@Serializable
data class ReaderSettings(
    val id: Long = 0,
    val siteAdapterId: Long? = null, // null: 全体デフォルト設定, 非null: ドメイン別上書き設定
    val theme: String = "sepia",      // "white", "sepia", "dark", "black"
    val writingMode: String = "horizontal-tb", // 横書き標準
    val fontFamily: String = "sans-serif",    // "sans-serif" (ゴシック) または "serif" (明朝)
    val fontSize: Float = 18.0f,     // 文字サイズ(px)
    val lineHeight: Float = 1.85f,   // 行間比率
    val letterSpacing: Float = 0.05f,// 字間(em)
    val marginHorizontal: Float = 16.0f, // 左右余白(px)
    val marginVertical: Float = 24.0f,   // 上下余白(px)
    val customCss: String? = null    // カスタムCSS
)

@Serializable
data class Novel(
    val id: Long = 0,
    val siteAdapterId: Long?,
    val title: String,
    val author: String = "",
    val synopsis: String = "",
    val topUrl: String,
    val coverImagePath: String? = null,
    val lastEpisodeIndex: Int = 0,
    val lastReadEpisodeId: Long? = null,
    val lastReadAt: String? = null,
    val lastCheckedAt: String? = null,
    val lastUpdatedAt: String? = null,
    val httpEtag: String? = null,
    val httpLastModified: String? = null,
    val createdAt: String = "",
    val maxReadEpisodeIndex: Int = 0,
    val lastReadEpisodeIndex: Int = 0
) {
    /**
     * 現在の既読位置から残っている話数を返す。
     * 途中から読んでいる場合は、それ以前の未読話数は数えない。
     * - 既読(is_read=1)の最大話数、または最後に開いた話の1つ前(lastReadEpisodeIndex - 1)のうち大きい方を基準とする
     * - 1話も読んでいない場合は全話数(lastEpisodeIndex)を返す
     */
    fun remainingUnreadCount(): Int {
        if (lastEpisodeIndex <= 0) return 0
        val anchor = maxOf(
            maxReadEpisodeIndex.coerceAtLeast(0),
            (lastReadEpisodeIndex - 1).coerceAtLeast(0)
        )
        return (lastEpisodeIndex - anchor).coerceAtLeast(0)
    }

    /** 1話以上読んだ／開いた履歴があるか */
    fun hasReadingProgress(): Boolean = maxReadEpisodeIndex > 0 || lastReadEpisodeIndex > 0

    /** 読書履歴（最終読書日時・前回話・既読話）が1つでもあるか */
    fun hasReadingHistory(): Boolean =
        lastReadAt != null || lastReadEpisodeId != null || hasReadingProgress()
}

@Serializable
data class Episode(
    val id: Long = 0,
    val novelId: Long,
    val episodeIndex: Int,
    val chapterTitle: String? = null,
    val title: String,
    val url: String,
    val isRead: Boolean = false,
    val scrollPosition: Float = 0.0f, // 読書進行率 (0.0f ~ 1.0f)
    val cachedAt: String? = null,
    val cacheFilePath: String? = null,
    val updatedAtSite: String? = null,
    val isLocked: Boolean = false,
    val lockReason: String? = null,
    val createdAt: String = ""
)

@Serializable
data class EpisodeCacheData(
    val novelId: Long,
    val episodeIndex: Int,
    val episodeTitle: String,
    val chapterTitle: String? = null,
    val contentHtml: String,
    val cachedAt: String,
    val sourceUrl: String,
    val prevUrl: String? = null,
    val nextUrl: String? = null,
    val images: List<String> = emptyList() // キャッシュされた画像ファイルパスのリスト
)

@Serializable
data class ParsedEpisodeSummary(
    val episodeIndex: Int,
    val title: String,
    val url: String,
    val chapter: String? = null,
    val updatedAt: String? = null,
    val contentHtml: String? = null,
    val isLocked: Boolean = false,
    val lockReason: String? = null
)

@Serializable
data class ParsedNovelIndex(
    val title: String,
    val author: String? = null,
    val synopsis: String? = null,
    val episodes: List<ParsedEpisodeSummary> = emptyList(),
    val nextPageUrl: String? = null
)
