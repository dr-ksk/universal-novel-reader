package com.example.universalnovelreader.core.parser

import com.example.universalnovelreader.data.model.Novel
import com.example.universalnovelreader.data.util.DateTimeNormalizer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.util.Locale

data class UpdateCheckConfig(
    val mode: String,
    val apiUrl: String,
    val r18ApiUrl: String? = null,
    val batchSize: Int = 50
)

data class SyosetuNovelMeta(
    val ncode: String,
    val generalAllNo: Int,
    val generalLastupNormalized: String?
)

/**
 * 小説家になろう / ノクターン / ムーンライト公式 API を用いた
 * 一括差分チェック用の純粋ロジック（URL解析・リクエストURL生成・JSONパース・更新要否判定）。
 */
object SyosetuApiUpdateChecker {
    private val NCODE_URL_PATTERN = Regex(
        """^https?://(ncode|novel18)\.syosetu\.com/([a-z0-9]+)(?:/.*)?$""",
        RegexOption.IGNORE_CASE
    )

    private val json = Json { ignoreUnknownKeys = true }

    /**
     * 作品 URL から (小文字 ncode, R18かどうか) を抽出する。
     */
    fun extractNcode(topUrl: String): Pair<String, Boolean>? {
        val m = NCODE_URL_PATTERN.find(topUrl.trim()) ?: return null
        val hostPrefix = m.groupValues[1].lowercase(Locale.US)
        val ncode = m.groupValues[2].lowercase(Locale.US)
        return ncode to (hostPrefix == "novel18")
    }

    /**
     * 複数 ncode を 1 リクエストにまとめた公式 API URL を生成する。
     */
    fun buildBatchApiUrl(baseApiUrl: String, ncodes: List<String>): String {
        val cleanBase = baseApiUrl.trim()
        val sep = if (cleanBase.contains("?")) "&" else "?"
        val joined = ncodes.joinToString("-") { it.lowercase(Locale.US) }
        val limit = ncodes.size.coerceIn(1, 500)
        return "${cleanBase}${sep}out=json&of=n-ga-gl&lim=${limit}&ncode=${joined}"
    }

    /**
     * なろう公式 API の JSON 配列レスポンスをパースし、小文字 ncode -> メタ情報マップを返す。
     * 先頭要素 {"allcount": N} は自動でスキップする。
     */
    fun parseApiResponse(jsonText: String): Map<String, SyosetuNovelMeta> {
        val root = json.parseToJsonElement(jsonText) as? JsonArray ?: return emptyMap()
        val result = LinkedHashMap<String, SyosetuNovelMeta>()
        for (elem in root) {
            val obj = elem as? JsonObject ?: continue
            val rawNcode = obj["ncode"]?.jsonPrimitive?.contentOrNull?.trim() ?: continue
            if (rawNcode.isEmpty()) continue
            val ncode = rawNcode.lowercase(Locale.US)
            val generalAllNo = obj["general_all_no"]?.jsonPrimitive?.intOrNull ?: continue
            val rawLastup = obj["general_lastup"]?.jsonPrimitive?.contentOrNull
            val normalizedLastup = DateTimeNormalizer.normalize(rawLastup)
            result[ncode] = SyosetuNovelMeta(
                ncode = ncode,
                generalAllNo = generalAllNo,
                generalLastupNormalized = normalizedLastup
            )
        }
        return result
    }

    /**
     * API レスポンスとローカル DB の状態を比較し、HTML 目次同期が必要かを判定する。
     */
    fun needsFullIndexSync(novel: Novel, meta: SyosetuNovelMeta?): Boolean {
        if (meta == null) return true
        if (novel.siteAdapterId == null) return true
        if (novel.lastEpisodeIndex <= 0) return true
        if (meta.generalAllNo != novel.lastEpisodeIndex) return true

        val remoteLastup = meta.generalLastupNormalized
        if (remoteLastup != null) {
            val localUpdated = DateTimeNormalizer.normalize(novel.lastUpdatedAt)
            if (localUpdated == null || remoteLastup > localUpdated) {
                return true
            }
        }
        return false
    }
}
