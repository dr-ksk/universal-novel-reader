package com.example.universalnovelreader.data.csv

import java.net.URI
import java.util.Locale
import java.util.regex.Pattern

/**
 * URL の抽出・クリーニング・重複判定用正規化・未対応保留タイトル生成を行うユーティリティ。
 */
object UrlNormalizer {
    private val URL_PATTERN = Pattern.compile("https?://[^\\s\"'<>、。]+", Pattern.CASE_INSENSITIVE)

    /**
     * 入力文字列から単一の URL をクリーニングして返す。
     * 不正な URL の場合は null。
     */
    fun cleanUrl(raw: String): String? {
        val trimmed = raw.trim().removePrefix("\uFEFF")
        if (trimmed.isEmpty()) return null

        val candidate = if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            trimmed
        } else {
            val matcher = URL_PATTERN.matcher(trimmed)
            if (matcher.find()) matcher.group() else return null
        }

        val stripped = stripTrailingDelimiters(candidate)
        val uri = parseUri(stripped) ?: return null
        val scheme = uri.scheme?.lowercase(Locale.US) ?: return null
        if (scheme != "http" && scheme != "https") return null
        val host = uri.host?.lowercase(Locale.US) ?: return null

        // スキームとホストのみ小文字化し、パス・クエリの大文字小文字は維持する
        val schemeIdx = stripped.indexOf("://")
        if (schemeIdx < 0) return null
        val afterScheme = stripped.substring(schemeIdx + 3)
        val authorityEnd = afterScheme.indexOfAny(charArrayOf('/', '?', '#'))
        val authority = if (authorityEnd >= 0) afterScheme.substring(0, authorityEnd) else afterScheme
        val rest = if (authorityEnd >= 0) afterScheme.substring(authorityEnd) else ""
        val normalizedAuthority = authority.lowercase(Locale.US)
        if (!normalizedAuthority.contains(host)) return null

        return "$scheme://$normalizedAuthority$rest"
    }

    /**
     * 重複判定用の正規化キーを生成する。
     * - スキーム・ホストを小文字化
     * - デフォルトポート (:80, :443) を除去
     * - フラグメント (#...) を除去
     * - パス末尾の連続 '/' を除去
     */
    fun canonicalKey(url: String): String {
        val cleaned = cleanUrl(url) ?: url.trim()
        val uri = parseUri(cleaned) ?: return cleaned.trimEnd('/')
        val scheme = uri.scheme?.lowercase(Locale.US) ?: return cleaned.trimEnd('/')
        val host = uri.host?.lowercase(Locale.US) ?: return cleaned.trimEnd('/')
        val portPart = when {
            uri.port == -1 -> ""
            scheme == "http" && uri.port == 80 -> ""
            scheme == "https" && uri.port == 443 -> ""
            else -> ":${uri.port}"
        }
        val rawPath = (uri.rawPath ?: "").trimEnd('/')
        val queryPart = uri.rawQuery?.takeIf { it.isNotEmpty() }?.let { "?$it" } ?: ""
        return "$scheme://$host$portPart$rawPath$queryPart"
    }

    /**
     * テキストまたは CSV から URL 一覧を抽出する（入力内の重複は正規化キーで除去）。
     */
    fun extractUrlsFromText(text: String): List<String> {
        val results = mutableListOf<String>()
        val seenKeys = LinkedHashSet<String>()

        val lines = text.removePrefix("\uFEFF").lines()
        for (rawLine in lines) {
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty()) continue
            if (trimmed.startsWith("#") || trimmed.startsWith("//")) continue
            if (trimmed.equals("url", ignoreCase = true) ||
                trimmed.startsWith("url,", ignoreCase = true) ||
                trimmed.startsWith("\"url\"", ignoreCase = true)
            ) {
                continue
            }

            // CSV 行の場合は最初の列に URL が入っているケースが多いが、
            // 任意位置の URL や複数 URL が含まれる場合にも対応する
            val matcher = URL_PATTERN.matcher(trimmed)
            while (matcher.find()) {
                val found = matcher.group()
                // カンマ区切りCSVでURL直後にカンマと他列が続いている場合を分離
                val beforeComma = found.substringBefore(',')
                val cleaned = cleanUrl(beforeComma) ?: continue
                val key = canonicalKey(cleaned)
                if (seenKeys.add(key)) {
                    results.add(cleaned)
                }
            }
        }
        return results
    }

    /**
     * 未対応ドメインを保留登録する際の仮タイトルを生成する。
     */
    fun buildPendingTitle(url: String): String {
        val host = extractHost(url)
        return if (!host.isNullOrBlank()) {
            "（未対応・保留）$host"
        } else {
            "（未対応・保留）$url"
        }
    }

    fun extractHost(url: String): String? {
        return parseUri(url)?.host?.lowercase(Locale.US)
    }

    private fun stripTrailingDelimiters(raw: String): String {
        var s = raw.trim()
        while (s.isNotEmpty()) {
            val last = s.last()
            when {
                last == ',' || last == ';' || last == '"' || last == '\'' || last == '>' -> {
                    s = s.dropLast(1)
                }
                last == ')' && s.count { it == '(' } < s.count { it == ')' } -> {
                    s = s.dropLast(1)
                }
                last == ']' && s.count { it == '[' } < s.count { it == ']' } -> {
                    s = s.dropLast(1)
                }
                last == '.' && !s.endsWith("..") -> {
                    s = s.dropLast(1)
                }
                else -> break
            }
        }
        return s
    }

    private fun parseUri(raw: String): URI? {
        return try {
            URI(raw)
        } catch (_: Exception) {
            null
        }
    }
}
