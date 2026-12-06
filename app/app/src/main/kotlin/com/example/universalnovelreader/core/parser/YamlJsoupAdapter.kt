package com.example.universalnovelreader.core.parser

import com.example.universalnovelreader.data.model.ParsedEpisodeSummary
import com.example.universalnovelreader.data.model.ParsedNovelIndex
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.yaml.snakeyaml.Yaml
import java.net.URI

interface ISiteAdapter {
    val adapterId: String
    val name: String
    val customHeaders: Map<String, String>
    val cacheImages: Boolean
    val crawlIntervalMs: Long

    suspend fun parseIndex(html: String, baseUri: String): ParsedNovelIndex
    suspend fun parseEpisode(html: String, baseUri: String): ParsedEpisodeContent
}

const val DEFAULT_EPISODE_LOCK_REASON = "有料または閲覧制限のためダウンロードできません"

class EpisodeLockedException(
    val reason: String,
    val sourceUrl: String
) : Exception(reason)

class EpisodeContentNotFoundException(message: String) : Exception(message)

data class ParsedEpisodeContent(
    val title: String,
    val contentHtml: String,
    val imageUrls: List<String> = emptyList(),
    val prevUrl: String? = null,
    val nextUrl: String? = null,
    val isLocked: Boolean = false,
    val lockReason: String? = null
)

class YamlJsoupAdapter(
    yamlContent: String
) : ISiteAdapter {

    private val yamlConfig: Map<String, Any> = run {
        val yaml = Yaml()
        @Suppress("UNCHECKED_CAST")
        yaml.load<Map<String, Any>>(yamlContent) ?: emptyMap()
    }

    override val adapterId: String
        get() = getMetadataString("id") ?: "yaml_adapter"

    override val name: String
        get() = getMetadataString("name") ?: "YAML Adapter"

    override val customHeaders: Map<String, String>
        get() {
            @Suppress("UNCHECKED_CAST")
            val headersMap = yamlConfig["headers"] as? Map<String, Any> ?: emptyMap()
            return headersMap.mapValues { it.value.toString() }
        }

    override val cacheImages: Boolean
        get() {
            val crawl = yamlConfig["crawl"] as? Map<*, *>
            return (crawl?.get("cache_images") as? Boolean) ?: true
        }

    override val crawlIntervalMs: Long
        get() {
            val crawl = yamlConfig["crawl"] as? Map<*, *>
            val raw = (crawl?.get("interval_ms") as? Number)?.toLong() ?: 1500L
            return raw.coerceAtLeast(1000L) // サーバー保護のため最低1秒間隔を保証
        }

    /**
     * 任意の高速一括更新チェック設定 (YAML の update_check ブロック)。
     * 未指定の場合は null（通常の HTML 目次クロールを使用）。
     */
    val updateCheckConfig: UpdateCheckConfig?
        get() {
            val uc = yamlConfig["update_check"] as? Map<*, *> ?: return null
            val mode = uc["mode"]?.toString()?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val apiUrl = uc["api_url"]?.toString()?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val r18ApiUrl = uc["r18_api_url"]?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            val batchSize = (uc["batch_size"] as? Number)?.toInt()?.coerceIn(1, 500) ?: 50
            return UpdateCheckConfig(
                mode = mode,
                apiUrl = apiUrl,
                r18ApiUrl = r18ApiUrl,
                batchSize = batchSize
            )
        }

    private fun getMetadataString(key: String): String? {
        val metadata = yamlConfig["metadata"] as? Map<*, *>
        return metadata?.get(key)?.toString()
    }

    override suspend fun parseIndex(html: String, baseUri: String): ParsedNovelIndex {
        val indexConfig = yamlConfig["index"] as? Map<*, *> ?: emptyMap<String, Any>()

        // Next.js (__NEXT_DATA__ / Apollo State) 形式のサイト（カクヨム等）向け高速パーサー
        // 巨大な HTML 全体を Jsoup.parse せず、<script id="__NEXT_DATA__"> 部分のみ直接抽出する
        val mode = indexConfig["mode"]?.toString()?.trim()
        if (mode == "kakuyomu_next_data") {
            val scriptSelector = indexConfig["script_selector"]?.toString()?.ifBlank { null } ?: "script#__NEXT_DATA__"
            val fastJson = if (scriptSelector == "script#__NEXT_DATA__") {
                extractNextDataJsonFast(html)
            } else {
                null
            }
            if (fastJson != null) {
                return parseKakuyomuNextDataFromJson(fastJson, baseUri, fallbackTitle = null)
            }
            val doc = Jsoup.parse(html, baseUri)
            return parseKakuyomuNextDataIndex(doc, baseUri, indexConfig)
        }

        val doc = Jsoup.parse(html, baseUri)

        val title = extractText(doc, indexConfig["title"]) ?: doc.title() ?: "無題"
        val author = extractText(doc, indexConfig["author"])
        val synopsis = extractText(doc, indexConfig["synopsis"])
        val nextPageUrl = extractAttr(doc, indexConfig["next_page_url"], "abs:href")

        val episodes = mutableListOf<ParsedEpisodeSummary>()
        val episodesConfig = indexConfig["episodes"] as? Map<*, *>
        if (episodesConfig != null) {
            val containerSelector = episodesConfig["container"]?.toString() ?: ""
            val titleSelector = episodesConfig["title"]?.toString() ?: "a"
            val urlSelector = episodesConfig["url"]?.toString() ?: "a @href"
            val chapterSelector = episodesConfig["chapter"]?.toString()
            val updateSelector = episodesConfig["updated_at"]?.toString()
            val lockedSelector = episodesConfig["locked"]?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            val lockedTextPattern = episodesConfig["locked_text"]?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            val lockedReasonDefault = episodesConfig["locked_reason"]?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                ?: DEFAULT_EPISODE_LOCK_REASON
            val lockedRegex = lockedTextPattern?.let { runCatching { Regex(it) }.getOrNull() }

            val containers = if (containerSelector.isNotEmpty()) doc.select(containerSelector) else doc.select("body")
            var epIndex = 1
            var currentChapter: String? = null

            for (element in containers) {
                val epTitle = extractText(element, titleSelector) ?: "第${epIndex}話"
                val epUrl = extractAttr(element, urlSelector, "abs:href") ?: ""
                val isLockedBySelector = lockedSelector != null &&
                    (runCatching { element.`is`(lockedSelector) }.getOrDefault(false) ||
                        element.selectFirst(lockedSelector) != null)
                val isLockedByText = lockedRegex?.containsMatchIn(element.text()) == true
                val isLocked = isLockedBySelector || isLockedByText
                val lockReason = if (isLocked) lockedReasonDefault else null
                
                // 章タイトルの抽出（要素内または直前の兄弟要素から検索）
                var chapter: String? = null
                if (chapterSelector != null) {
                    val inElement = extractText(element, chapterSelector)
                    if (inElement != null) {
                        chapter = inElement
                        currentChapter = inElement
                    } else {
                        // 兄弟要素を上に辿って直近の章タイトルを取得
                        val prevChapter = element.previousElementSiblings().firstOrNull { sib ->
                            sib.selectFirst(chapterSelector) != null || sib.`is`(chapterSelector)
                        }
                        if (prevChapter != null) {
                            chapter = if (prevChapter.`is`(chapterSelector)) prevChapter.text().trim() else prevChapter.selectFirst(chapterSelector)?.text()?.trim()
                            currentChapter = chapter
                        } else {
                            chapter = currentChapter
                        }
                    }
                }
                
                val updatedAt = if (updateSelector != null) extractText(element, updateSelector) else null

                val resolvedUrl = when {
                    epUrl.isNotEmpty() -> resolveUrl(baseUri, epUrl)
                    isLocked -> "${baseUri.substringBefore('#')}#locked-$epIndex"
                    else -> ""
                }

                if (resolvedUrl.isNotEmpty()) {
                    episodes.add(
                        ParsedEpisodeSummary(
                            episodeIndex = epIndex++,
                            title = epTitle,
                            url = resolvedUrl,
                            chapter = chapter,
                            updatedAt = updatedAt,
                            isLocked = isLocked,
                            lockReason = lockReason
                        )
                    )
                }
            }
        }

        return ParsedNovelIndex(
            title = title,
            author = author,
            synopsis = synopsis,
            episodes = episodes,
            nextPageUrl = nextPageUrl?.let { resolveUrl(baseUri, it) }
        )
    }

    override suspend fun parseEpisode(html: String, baseUri: String): ParsedEpisodeContent {
        val doc = Jsoup.parse(html, baseUri)
        val epConfig = yamlConfig["episode"] as? Map<*, *> ?: emptyMap<String, Any>()

        val title = extractText(doc, epConfig["title"]) ?: doc.title() ?: ""
        val lockedSelector = epConfig["locked_selector"]?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        val lockedTextPattern = epConfig["locked_text"]?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        val lockedMessage = epConfig["locked_message"]?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            ?: DEFAULT_EPISODE_LOCK_REASON

        // 1. 有料・閲覧制限セレクタの優先判定（不要タグ削除前に確認）
        if (lockedSelector != null && doc.selectFirst(lockedSelector) != null) {
            return ParsedEpisodeContent(
                title = title,
                contentHtml = "",
                isLocked = true,
                lockReason = lockedMessage
            )
        }

        // 不要なタグの削除
        val removeSelector = epConfig["remove"]?.toString()
        if (!removeSelector.isNullOrEmpty()) {
            doc.select(removeSelector).remove()
        }

        // 本文の抽出
        val contentSelector = epConfig["content"]?.toString()?.trim()?.takeIf { it.isNotEmpty() } ?: "body"
        val matchedContent = doc.selectFirst(contentSelector)
        val lockedRegex = lockedTextPattern?.let { runCatching { Regex(it) }.getOrNull() }

        if (matchedContent == null) {
            // 本文コンテナが存在しない場合、テキスト判定で有料・閲覧制限を確認
            if (lockedRegex != null && lockedRegex.containsMatchIn(doc.text())) {
                return ParsedEpisodeContent(
                    title = title,
                    contentHtml = "",
                    isLocked = true,
                    lockReason = lockedMessage
                )
            }
            if (!contentSelector.equals("body", ignoreCase = true)) {
                throw EpisodeContentNotFoundException(
                    "本文要素（$contentSelector）が見つかりませんでした。有料・非公開、またはサイト構造が変更された可能性があります。"
                )
            }
        }

        val contentElement = matchedContent ?: doc.body()
        val plainText = contentElement.text().trim()
        // 本文要素はあるが中身が短い案内文で locked_text に一致する場合も有料・制限と判定
        if (lockedRegex != null && plainText.length < 300 && lockedRegex.containsMatchIn(plainText)) {
            return ParsedEpisodeContent(
                title = title,
                contentHtml = "",
                isLocked = true,
                lockReason = lockedMessage
            )
        }

        // 挿絵画像URLの抽出
        val imageUrls = mutableListOf<String>()
        val imagesSelector = epConfig["images"]?.toString()
        if (!imagesSelector.isNullOrEmpty()) {
            val candidates = imagesSelector.split(",")
            for (candidate in candidates) {
                val trimmed = candidate.trim()
                if (trimmed.isEmpty()) continue
                val (sel, attr) = if (trimmed.contains("@")) {
                    val p = trimmed.split("@")
                    p[0].trim() to p[1].trim()
                } else {
                    trimmed to "src"
                }
                for (img in contentElement.select(sel)) {
                    val src = img.absUrl(attr).ifEmpty { img.attr(attr) }
                    if (src.isNotEmpty() && !imageUrls.contains(src)) {
                        imageUrls.add(src)
                    }
                }
            }
        }

        val prevUrl = epConfig["prev_page_url"]?.let { extractAttr(doc, it, "abs:href") }
        val nextUrl = epConfig["next_page_url"]?.let { extractAttr(doc, it, "abs:href") }

        return ParsedEpisodeContent(
            title = title,
            contentHtml = contentElement.html(),
            imageUrls = imageUrls,
            prevUrl = prevUrl?.let { resolveUrl(baseUri, it) },
            nextUrl = nextUrl?.let { resolveUrl(baseUri, it) }
        )
    }

    private fun extractText(context: Element, rule: Any?): String? {
        if (rule == null) return null
        if (rule is String) {
            val target = context.selectFirst(rule) ?: return null
            return target.text().trim()
        }
        if (rule is Map<*, *>) {
            val selector = rule["selector"]?.toString() ?: return null
            val target = context.selectFirst(selector) ?: return null
            var text = target.text().trim()
            val regexReplace = rule["regex_replace"] as? List<*>
            if (regexReplace != null && regexReplace.size >= 2) {
                val pattern = regexReplace[0].toString()
                val replacement = regexReplace[1].toString()
                text = text.replace(Regex(pattern), replacement).trim()
            }
            return text
        }
        return null
    }

    private fun extractAttr(context: Element, rule: Any?, defaultAttr: String): String? {
        if (rule == null) return null
        val ruleStr = rule.toString().trim()
        val candidates = ruleStr.split(",")
        for (candidate in candidates) {
            val trimmed = candidate.trim()
            if (trimmed.isEmpty()) continue
            val (selector, attr) = if (trimmed.contains("@")) {
                val parts = trimmed.split("@")
                parts[0].trim() to parts[1].trim()
            } else {
                trimmed to defaultAttr
            }
            val target = context.selectFirst(selector) ?: continue
            val value = if (attr.startsWith("abs:")) {
                target.absUrl(attr.substringAfter("abs:"))
            } else {
                target.attr(attr)
            }
            if (value.isNotEmpty()) {
                return value
            }
        }
        return null
    }

    private fun parseKakuyomuNextDataIndex(
        doc: Document,
        baseUri: String,
        indexConfig: Map<*, *>
    ): ParsedNovelIndex {
        val scriptSelector = indexConfig["script_selector"]?.toString()?.ifBlank { null } ?: "script#__NEXT_DATA__"
        val scriptEl = doc.selectFirst(scriptSelector)
            ?: throw IllegalStateException("Next.jsデータ要素($scriptSelector)が見つかりません")

        return parseKakuyomuNextDataFromJson(
            jsonText = scriptEl.data(),
            baseUri = baseUri,
            fallbackTitle = doc.title().ifBlank { null }
        )
    }

    private fun parseKakuyomuNextDataFromJson(
        jsonText: String,
        baseUri: String,
        fallbackTitle: String?
    ): ParsedNovelIndex {
        val root = JSONObject(jsonText)
        val apollo = root.optJSONObject("props")
            ?.optJSONObject("pageProps")
            ?.optJSONObject("__APOLLO_STATE__")
            ?: throw IllegalStateException("__APOLLO_STATE__ が見つかりません")

        // URLから Work ID を抽出、なければ Apollo State から最初の Work:* を探す
        val workIdFromUrl = Regex("""/works/(\d+)""").find(baseUri)?.groupValues?.getOrNull(1)
        var workKey: String? = workIdFromUrl?.let { "Work:$it" }?.takeIf { apollo.has(it) }
        if (workKey == null) {
            val keys = apollo.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                if (k.startsWith("Work:")) {
                    workKey = k
                    break
                }
            }
        }
        val workObj = workKey?.let { apollo.optJSONObject(it) }
            ?: throw IllegalStateException("カクヨム作品情報(Work)が見つかりません")

        val workId = workObj.optString("id").ifBlank { workIdFromUrl ?: "" }
        val title = workObj.optString("title").ifBlank { fallbackTitle ?: "無題" }
        val authorRef = workObj.optJSONObject("author")?.optString("__ref")
        val authorObj = authorRef?.let { apollo.optJSONObject(it) }
        val author = workObj.optString("alternateAuthorName").ifBlank {
            authorObj?.optString("activityName")?.ifBlank {
                authorObj.optString("name")
            } ?: ""
        }.ifBlank { null }

        val synopsis = workObj.optString("introduction").ifBlank {
            workObj.optString("catchphrase")
        }.ifBlank { null }

        val episodes = mutableListOf<ParsedEpisodeSummary>()
        val tocRefs = mutableListOf<String>()

        // tableOfContentsV2 または tableOfContents から章リストを取得
        fun collectRefs(raw: Any?) {
            when (raw) {
                is JSONArray -> {
                    for (i in 0 until raw.length()) {
                        val ref = raw.optJSONObject(i)?.optString("__ref")
                        if (!ref.isNullOrBlank()) tocRefs.add(ref)
                    }
                }
                is JSONObject -> {
                    val ref = raw.optString("__ref")
                    if (ref.isNotBlank()) tocRefs.add(ref)
                }
            }
        }
        collectRefs(workObj.opt("tableOfContentsV2"))
        if (tocRefs.isEmpty()) {
            collectRefs(workObj.opt("tableOfContents"))
        }

        var epIndex = 1
        for (tocRef in tocRefs) {
            val tocObj = apollo.optJSONObject(tocRef) ?: continue
            val chapterRef = tocObj.optJSONObject("chapter")?.optString("__ref")
            val chapterTitle = chapterRef?.let { apollo.optJSONObject(it)?.optString("title") }?.ifBlank { null }

            val epUnions = tocObj.optJSONArray("episodeUnions") ?: continue
            for (i in 0 until epUnions.length()) {
                val epRef = epUnions.optJSONObject(i)?.optString("__ref") ?: continue
                val epObj = apollo.optJSONObject(epRef) ?: continue
                if (epObj.optString("__typename") != "Episode") continue
                val epId = epObj.optString("id")
                if (epId.isBlank()) continue
                val epTitle = epObj.optString("title").ifBlank { "第${epIndex}話" }
                val rawDate = epObj.optString("publishedAt")
                val formattedDate = formatIsoDate(rawDate)
                val epUrl = "https://kakuyomu.jp/works/$workId/episodes/$epId"
                episodes.add(
                    ParsedEpisodeSummary(
                        episodeIndex = epIndex++,
                        title = epTitle,
                        url = epUrl,
                        chapter = chapterTitle,
                        updatedAt = formattedDate
                    )
                )
            }
        }

        return ParsedNovelIndex(
            title = title,
            author = author,
            synopsis = synopsis,
            episodes = episodes,
            nextPageUrl = null
        )
    }

    private fun formatIsoDate(iso: String?): String? {
        if (iso.isNullOrBlank()) return null
        val m = Regex("""(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2})""").find(iso)
        return if (m != null) {
            "${m.groupValues[1]}/${m.groupValues[2]}/${m.groupValues[3]} ${m.groupValues[4]}:${m.groupValues[5]}"
        } else {
            iso
        }
    }

    private fun resolveUrl(baseUri: String, relativeUrl: String): String {
        return try {
            URI(baseUri).resolve(relativeUrl).toString()
        } catch (e: Exception) {
            relativeUrl
        }
    }

    companion object {
        private val NEXT_DATA_TAG_PATTERN = Regex(
            """<script\b[^>]*\bid\s*=\s*["']__NEXT_DATA__["'][^>]*>""",
            RegexOption.IGNORE_CASE
        )

        /**
         * 巨大な HTML 全体を Jsoup.parse せずに <script id="__NEXT_DATA__"> の JSON 本文だけを直接切り出す。
         */
        fun extractNextDataJsonFast(html: String): String? {
            val openMatch = NEXT_DATA_TAG_PATTERN.find(html) ?: return null
            val contentStart = openMatch.range.last + 1
            val closeIdx = html.indexOf("</script>", startIndex = contentStart, ignoreCase = true)
            if (closeIdx <= contentStart) return null
            return html.substring(contentStart, closeIdx).trim().takeIf { it.startsWith("{") }
        }
    }
}

