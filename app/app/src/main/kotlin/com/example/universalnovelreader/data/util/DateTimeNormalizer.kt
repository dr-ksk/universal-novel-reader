package com.example.universalnovelreader.data.util

import java.util.Locale

/**
 * 各小説サイトの更新日時表記ゆれを統一形式 ("yyyy-MM-dd HH:mm") へ正規化し、
 * 作品の最終更新日時を算出するユーティリティ。
 */
object DateTimeNormalizer {
    // 4桁年 + 区切り (/ - . 年) + 月 + 日 + 任意時刻 (時:分 / 時分)
    private val FULL_YEAR_PATTERN = Regex(
        """(\d{4})\s*[/\-\.年]\s*(\d{1,2})\s*[/\-\.月]\s*(\d{1,2})日?(?:[\sT]+(\d{1,2})\s*[:時]\s*(\d{1,2}))?"""
    )

    // 2桁年 (例: ノベルアップ＋の "26/7/6 4:29")
    private val SHORT_YEAR_PATTERN = Regex(
        """(?<!\d)(\d{2})\s*[/\-\.]\s*(\d{1,2})\s*[/\-\.]\s*(\d{1,2})(?:[\sT]+(\d{1,2})\s*[:時]\s*(\d{1,2}))?"""
    )

    /**
     * 様々な日時文字列をソート可能な "yyyy-MM-dd HH:mm" 形式へ正規化する。
     * パースできない場合は null。
     */
    fun normalize(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        // 括弧内の補足（例: "(改)"）や全角数字を前処理
        val cleaned = toHalfWidthDigits(raw)
            .replace(Regex("""[（(][^）)]*[）)]"""), " ")
            .trim()
        if (cleaned.isEmpty()) return null

        val fullMatch = FULL_YEAR_PATTERN.find(cleaned)
        if (fullMatch != null) {
            val year = fullMatch.groupValues[1].toIntOrNull() ?: return null
            val month = fullMatch.groupValues[2].toIntOrNull() ?: return null
            val day = fullMatch.groupValues[3].toIntOrNull() ?: return null
            val hour = fullMatch.groupValues[4].toIntOrNull() ?: 0
            val minute = fullMatch.groupValues[5].toIntOrNull() ?: 0
            return formatValidated(year, month, day, hour, minute)
        }

        val shortMatch = SHORT_YEAR_PATTERN.find(cleaned)
        if (shortMatch != null) {
            val yy = shortMatch.groupValues[1].toIntOrNull() ?: return null
            val year = 2000 + yy
            val month = shortMatch.groupValues[2].toIntOrNull() ?: return null
            val day = shortMatch.groupValues[3].toIntOrNull() ?: return null
            val hour = shortMatch.groupValues[4].toIntOrNull() ?: 0
            val minute = shortMatch.groupValues[5].toIntOrNull() ?: 0
            return formatValidated(year, month, day, hour, minute)
        }

        return null
    }

    /**
     * 候補日時リストの中から最も新しい正規化日時 ("yyyy-MM-dd HH:mm") を返す。
     */
    fun resolveLatestNormalizedDate(candidates: Collection<String?>): String? {
        var latest: String? = null
        for (raw in candidates) {
            val norm = normalize(raw) ?: continue
            if (latest == null || norm > latest) {
                latest = norm
            }
        }
        return latest
    }

    /**
     * 作品の最終更新日時を算出する。
     * - サイト側のエピソード更新日時が取得できる場合はその最新値を採用する。
     * - 個人サイトなど更新日時が無い場合は、初回取得時または話数変化時のチェック日時を採用する。
     */
    fun resolveNovelUpdatedAt(
        episodeUpdatedAts: Collection<String?>,
        previousEpisodeCount: Int,
        newEpisodeCount: Int,
        existingLastUpdatedAt: String?,
        checkTimestamp: String
    ): String {
        val siteLatest = resolveLatestNormalizedDate(episodeUpdatedAts)
        if (siteLatest != null) {
            return siteLatest
        }

        val normalizedExisting = normalize(existingLastUpdatedAt)
        val normalizedCheck = normalize(checkTimestamp) ?: checkTimestamp
        return if (normalizedExisting == null || newEpisodeCount != previousEpisodeCount) {
            normalizedCheck
        } else {
            normalizedExisting
        }
    }

    /**
     * 表示用に "yyyy/MM/dd HH:mm" 形式へ整形する（00:00 の場合は日付のみ）。
     */
    fun formatForDisplay(raw: String?): String? {
        val norm = normalize(raw) ?: return raw?.takeIf { it.isNotBlank() }
        val slashed = norm.replace('-', '/')
        return if (slashed.endsWith(" 00:00")) {
            slashed.removeSuffix(" 00:00")
        } else {
            slashed
        }
    }

    private fun formatValidated(year: Int, month: Int, day: Int, hour: Int, minute: Int): String? {
        if (year !in 1970..2199) return null
        if (month !in 1..12) return null
        if (day !in 1..31) return null
        if (hour !in 0..23) return null
        if (minute !in 0..59) return null
        return String.format(Locale.US, "%04d-%02d-%02d %02d:%02d", year, month, day, hour, minute)
    }

    private fun toHalfWidthDigits(input: String): String {
        val sb = StringBuilder(input.length)
        for (c in input) {
            if (c in '０'..'９') {
                sb.append((c.code - '０'.code + '0'.code).toChar())
            } else {
                sb.append(c)
            }
        }
        return sb.toString()
    }
}
