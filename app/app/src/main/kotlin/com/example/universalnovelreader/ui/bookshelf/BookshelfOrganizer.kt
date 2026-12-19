package com.example.universalnovelreader.ui.bookshelf

import com.example.universalnovelreader.data.model.Novel
import com.example.universalnovelreader.data.model.SiteAdapter
import com.example.universalnovelreader.data.util.DateTimeNormalizer
import java.text.Collator
import java.text.Normalizer
import java.util.Locale

enum class BookshelfTab(val label: String) {
    ALL("すべて"),
    BY_AUTHOR("作者別"),
    BY_SITE("サイト別")
}

enum class SortDirection {
    DESC,
    ASC;

    fun toggle(): SortDirection = if (this == DESC) ASC else DESC

    fun labelFor(field: BookshelfSortField): String = when (field) {
        BookshelfSortField.NAME -> if (this == ASC) "昇順 (A→Z / あ→ん)" else "降順 (Z→A / ん→あ)"
        BookshelfSortField.UPDATED_AT -> if (this == DESC) "新しい順" else "古い順"
        BookshelfSortField.LAST_READ -> if (this == DESC) "最近読んだ順" else "古い順"
        BookshelfSortField.ADDED_AT -> if (this == DESC) "新しい順" else "古い順"
    }

    fun shortLabelFor(field: BookshelfSortField): String = when (field) {
        BookshelfSortField.NAME -> if (this == ASC) "昇順" else "降順"
        else -> if (this == DESC) "新しい順" else "古い順"
    }
}

enum class BookshelfSortField(
    val label: String,
    val defaultDirection: SortDirection
) {
    UPDATED_AT("更新日順", SortDirection.DESC),
    LAST_READ("読書履歴順", SortDirection.DESC),
    NAME("名前順（辞書順）", SortDirection.ASC),
    ADDED_AT("追加順", SortDirection.DESC)
}

data class TabSortOption(
    val field: BookshelfSortField,
    val direction: SortDirection = field.defaultDirection
)

data class BookshelfDisplayConfig(
    val activeTab: BookshelfTab = BookshelfTab.ALL,
    val sortByTab: Map<BookshelfTab, TabSortOption> = defaultSortByTab()
) {
    fun currentSort(): TabSortOption = sortByTab[activeTab] ?: defaultSortForTab(activeTab)

    fun sortFor(tab: BookshelfTab): TabSortOption = sortByTab[tab] ?: defaultSortForTab(tab)

    companion object {
        fun defaultSortForTab(tab: BookshelfTab): TabSortOption = when (tab) {
            BookshelfTab.ALL -> TabSortOption(BookshelfSortField.UPDATED_AT, SortDirection.DESC)
            BookshelfTab.BY_AUTHOR -> TabSortOption(BookshelfSortField.NAME, SortDirection.ASC)
            BookshelfTab.BY_SITE -> TabSortOption(BookshelfSortField.UPDATED_AT, SortDirection.DESC)
        }

        fun defaultSortByTab(): Map<BookshelfTab, TabSortOption> = mapOf(
            BookshelfTab.ALL to defaultSortForTab(BookshelfTab.ALL),
            BookshelfTab.BY_AUTHOR to defaultSortForTab(BookshelfTab.BY_AUTHOR),
            BookshelfTab.BY_SITE to defaultSortForTab(BookshelfTab.BY_SITE)
        )
    }
}

data class NovelGroup(
    val key: String,
    val title: String,
    val isSpecialGroup: Boolean,
    val novels: List<Novel>,
    val representativeDateLabel: String?
)

/**
 * 本棚の作品ソートおよび作者別・サイト別グループ化を行う純粋ロジック。
 */
object BookshelfOrganizer {
    const val UNKNOWN_AUTHOR_KEY = "__unknown_author__"
    const val UNKNOWN_AUTHOR_LABEL = "作者不明・未同期"
    const val UNSUPPORTED_SITE_KEY = "__unsupported_site__"
    const val UNSUPPORTED_SITE_LABEL = "未対応サイト（保留）"

    private fun japaneseCollator(): Collator =
        Collator.getInstance(Locale.JAPANESE).apply {
            strength = Collator.SECONDARY
        }

    /**
     * 更新日ソートおよび表示に使う有効な更新日時 ("yyyy-MM-dd HH:mm")。
     * サイト更新日 → チェック日時 → 登録日時の順にフォールバックする。
     */
    fun effectiveUpdatedAt(novel: Novel): String? {
        return DateTimeNormalizer.normalize(novel.lastUpdatedAt)
            ?: DateTimeNormalizer.normalize(novel.lastCheckedAt)
            ?: DateTimeNormalizer.normalize(novel.createdAt)
    }

    /**
     * 読書履歴ソートに使う最終読書日時 ("yyyy-MM-dd HH:mm")。
     */
    fun effectiveLastReadAt(novel: Novel): String? {
        return DateTimeNormalizer.normalize(novel.lastReadAt)
    }

    /**
     * 検索クエリ（半角/全角スペース区切り AND）で作品を絞り込む。
     * タイトル・作者名・サイト名・URL に対し、大文字小文字・全角半角・ひらがな/カタカナの
     * 表記ゆれを吸収した部分一致で判定する。
     */
    fun filterNovels(
        novels: List<Novel>,
        query: String,
        adaptersById: Map<Long, SiteAdapter> = emptyMap()
    ): List<Novel> {
        val tokens = query
            .trim()
            .split(Regex("""[\s\u3000]+"""))
            .map { normalizeForSearch(it) }
            .filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return novels

        return novels.filter { novel ->
            val siteName = novel.siteAdapterId?.let { adaptersById[it]?.name }.orEmpty()
            val haystack = normalizeForSearch(
                "${novel.title}\n${novel.author}\n$siteName\n${novel.topUrl}"
            )
            tokens.all { token -> haystack.contains(token) }
        }
    }

    internal fun normalizeForSearch(input: String): String {
        if (input.isEmpty()) return ""
        val nfkc = Normalizer.normalize(input, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
        val sb = StringBuilder(nfkc.length)
        for (ch in nfkc) {
            // カタカナ (ァ..ヶ) をひらがな (ぁ..ゖ) に寄せて表記ゆれを吸収
            if (ch in '\u30A1'..'\u30F6') {
                sb.append((ch.code - 0x60).toChar())
            } else {
                sb.append(ch)
            }
        }
        return sb.toString()
    }

    /**
     * 指定された並び順で作品リストをソートする。
     * 日時系ソートで値が null の作品は、昇順・降順にかかわらず常に末尾へ配置する。
     */
    fun sortNovels(novels: List<Novel>, sort: TabSortOption): List<Novel> {
        val collator = japaneseCollator()
        val comparator = Comparator<Novel> { a, b ->
            val primary = when (sort.field) {
                BookshelfSortField.UPDATED_AT -> compareNullableStringsWithNullsLast(
                    effectiveUpdatedAt(a),
                    effectiveUpdatedAt(b),
                    sort.direction
                )
                BookshelfSortField.LAST_READ -> compareNullableStringsWithNullsLast(
                    effectiveLastReadAt(a),
                    effectiveLastReadAt(b),
                    sort.direction
                )
                BookshelfSortField.NAME -> compareLexicographically(
                    a.title,
                    b.title,
                    sort.direction,
                    collator
                )
                BookshelfSortField.ADDED_AT -> {
                    val createdCmp = compareNullableStringsWithNullsLast(
                        DateTimeNormalizer.normalize(a.createdAt),
                        DateTimeNormalizer.normalize(b.createdAt),
                        sort.direction
                    )
                    if (createdCmp != 0) createdCmp else compareIds(a.id, b.id, sort.direction)
                }
            }
            if (primary != 0) return@Comparator primary

            // タイブレーカー: 更新日降順 → ID降順
            val updatedTie = compareNullableStringsWithNullsLast(
                effectiveUpdatedAt(a),
                effectiveUpdatedAt(b),
                SortDirection.DESC
            )
            if (updatedTie != 0) updatedTie else b.id.compareTo(a.id)
        }
        return novels.sortedWith(comparator)
    }

    /**
     * 作者別またはサイト別に作品をグループ化し、グループ順・グループ内順をともに並び順へ連動させる。
     */
    fun groupNovels(
        novels: List<Novel>,
        tab: BookshelfTab,
        sort: TabSortOption,
        adaptersById: Map<Long, SiteAdapter>
    ): List<NovelGroup> {
        if (tab == BookshelfTab.ALL || novels.isEmpty()) return emptyList()

        data class GroupKeyMeta(
            val key: String,
            val title: String,
            val isSpecial: Boolean
        )

        val buckets = LinkedHashMap<GroupKeyMeta, MutableList<Novel>>()
        for (novel in novels) {
            val meta = when (tab) {
                BookshelfTab.BY_AUTHOR -> {
                    val trimmedAuthor = novel.author.trim()
                    if (trimmedAuthor.isEmpty()) {
                        GroupKeyMeta(UNKNOWN_AUTHOR_KEY, UNKNOWN_AUTHOR_LABEL, isSpecial = true)
                    } else {
                        GroupKeyMeta("author:$trimmedAuthor", trimmedAuthor, isSpecial = false)
                    }
                }
                BookshelfTab.BY_SITE -> {
                    val siteName = novel.siteAdapterId?.let { adaptersById[it]?.name }?.trim()
                    if (siteName.isNullOrEmpty()) {
                        GroupKeyMeta(UNSUPPORTED_SITE_KEY, UNSUPPORTED_SITE_LABEL, isSpecial = true)
                    } else {
                        GroupKeyMeta("site:${novel.siteAdapterId}", siteName, isSpecial = false)
                    }
                }
                BookshelfTab.ALL -> continue
            }
            buckets.getOrPut(meta) { mutableListOf() }.add(novel)
        }

        val groups = buckets.map { (meta, items) ->
            val sortedItems = sortNovels(items, sort)
            val latestUpdated = items.mapNotNull { effectiveUpdatedAt(it) }.maxOrNull()
            val latestRead = items.mapNotNull { effectiveLastReadAt(it) }.maxOrNull()
            val repLabel = when (sort.field) {
                BookshelfSortField.LAST_READ -> {
                    DateTimeNormalizer.formatForDisplay(latestRead)?.let { "最終読書: $it" }
                }
                else -> {
                    DateTimeNormalizer.formatForDisplay(latestUpdated)?.let { "最終更新: $it" }
                }
            }
            NovelGroup(
                key = meta.key,
                title = meta.title,
                isSpecialGroup = meta.isSpecial,
                novels = sortedItems,
                representativeDateLabel = repLabel
            )
        }

        val collator = japaneseCollator()
        val groupComparator = Comparator<NovelGroup> { a, b ->
            val primary = when (sort.field) {
                BookshelfSortField.UPDATED_AT -> compareNullableStringsWithNullsLast(
                    a.novels.mapNotNull { effectiveUpdatedAt(it) }.maxOrNull(),
                    b.novels.mapNotNull { effectiveUpdatedAt(it) }.maxOrNull(),
                    sort.direction
                )
                BookshelfSortField.LAST_READ -> compareNullableStringsWithNullsLast(
                    a.novels.mapNotNull { effectiveLastReadAt(it) }.maxOrNull(),
                    b.novels.mapNotNull { effectiveLastReadAt(it) }.maxOrNull(),
                    sort.direction
                )
                BookshelfSortField.NAME -> {
                    // 特殊グループ（未対応・作者不明）は辞書順では常に末尾へ配置
                    if (a.isSpecialGroup != b.isSpecialGroup) {
                        if (a.isSpecialGroup) 1 else -1
                    } else {
                        compareLexicographically(a.title, b.title, sort.direction, collator)
                    }
                }
                BookshelfSortField.ADDED_AT -> {
                    val createdCmp = compareNullableStringsWithNullsLast(
                        a.novels.mapNotNull { DateTimeNormalizer.normalize(it.createdAt) }.maxOrNull(),
                        b.novels.mapNotNull { DateTimeNormalizer.normalize(it.createdAt) }.maxOrNull(),
                        sort.direction
                    )
                    if (createdCmp != 0) {
                        createdCmp
                    } else {
                        compareIds(
                            a.novels.maxOfOrNull { it.id } ?: 0L,
                            b.novels.maxOfOrNull { it.id } ?: 0L,
                            sort.direction
                        )
                    }
                }
            }
            if (primary != 0) return@Comparator primary

            if (a.isSpecialGroup != b.isSpecialGroup) {
                if (a.isSpecialGroup) 1 else -1
            } else {
                compareLexicographically(a.title, b.title, SortDirection.ASC, collator)
            }
        }

        return groups.sortedWith(groupComparator)
    }

    private fun compareNullableStringsWithNullsLast(
        a: String?,
        b: String?,
        direction: SortDirection
    ): Int {
        if (a == null && b == null) return 0
        if (a == null) return 1
        if (b == null) return -1
        val cmp = a.compareTo(b)
        return if (direction == SortDirection.DESC) -cmp else cmp
    }

    private fun compareLexicographically(
        a: String,
        b: String,
        direction: SortDirection,
        collator: Collator
    ): Int {
        val raw = collator.compare(a, b)
        val cmp = if (raw != 0) raw else a.compareTo(b)
        return if (direction == SortDirection.DESC) -cmp else cmp
    }

    private fun compareIds(a: Long, b: Long, direction: SortDirection): Int {
        val cmp = a.compareTo(b)
        return if (direction == SortDirection.DESC) -cmp else cmp
    }
}
