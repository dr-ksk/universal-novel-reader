package com.example.universalnovelreader.data.storage

import android.content.Context
import com.example.universalnovelreader.data.model.Novel
import com.example.universalnovelreader.data.model.SiteAdapter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Serializable
data class SiteSessionAlert(
    val adapterId: Long,
    val adapterName: String,
    val sampleUrl: String,
    val reason: String,
    val detectedAt: String
)

/**
 * サイト定義ごとの「Cookie切れ・ログイン／確認が必要」アラートを永続管理するストア。
 * フォアグラウンド同期だけでなくバックグラウンド定期更新（WorkManager）からの検知も
 * SharedPreferences 経由で本棚へ確実に反映する。
 */
object SiteSessionAlertStore {
    private const val PREF_NAME = "site_session_alerts_prefs"
    private const val KEY_ALERTS_JSON = "alerts_json"

    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Any()

    private val _alerts = MutableStateFlow<List<SiteSessionAlert>>(emptyList())
    val alerts: StateFlow<List<SiteSessionAlert>> = _alerts.asStateFlow()

    fun init(context: Context) {
        reload(context)
    }

    fun reload(context: Context) {
        synchronized(lock) {
            _alerts.value = loadFromPrefs(context)
        }
    }

    fun recordAlert(
        context: Context,
        adapterId: Long,
        adapterName: String,
        sampleUrl: String,
        reason: String
    ) {
        synchronized(lock) {
            val now = SimpleDateFormat("MM/dd HH:mm", Locale.getDefault()).format(Date())
            val current = loadFromPrefs(context).filterNot { it.adapterId == adapterId }.toMutableList()
            current.add(
                0,
                SiteSessionAlert(
                    adapterId = adapterId,
                    adapterName = adapterName,
                    sampleUrl = sampleUrl,
                    reason = reason,
                    detectedAt = now
                )
            )
            saveToPrefs(context, current)
            _alerts.value = current
        }
    }

    fun clearAlert(context: Context, adapterId: Long) {
        synchronized(lock) {
            val current = loadFromPrefs(context)
            val filtered = current.filterNot { it.adapterId == adapterId }
            if (filtered.size != current.size) {
                saveToPrefs(context, filtered)
            }
            _alerts.value = filtered
        }
    }

    private fun loadFromPrefs(context: Context): List<SiteSessionAlert> {
        return try {
            val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            val raw = prefs.getString(KEY_ALERTS_JSON, null) ?: return emptyList()
            json.decodeFromString<List<SiteSessionAlert>>(raw)
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveToPrefs(context: Context, list: List<SiteSessionAlert>) {
        try {
            val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            prefs.edit().putString(KEY_ALERTS_JSON, json.encodeToString(list)).apply()
        } catch (_: Exception) {
        }
    }
}

/**
 * サイト定義のアプリ内ブラウザ初期 URL を推定する純粋ユーティリティ。
 */
object SiteSessionUrlResolver {

    private val hostExtractRegex = Regex(
        """(?i)([a-z0-9-]+(?:\.[a-z0-9-]+)+)"""
    )

    fun resolveInitialUrl(
        adapter: SiteAdapter,
        alertSampleUrl: String? = null,
        matchingNovels: List<Novel> = emptyList()
    ): String {
        if (!alertSampleUrl.isNullOrBlank() && isHttpUrl(alertSampleUrl)) {
            return alertSampleUrl.trim()
        }
        val firstNovelUrl = matchingNovels.firstOrNull { isHttpUrl(it.topUrl) }?.topUrl
        if (!firstNovelUrl.isNullOrBlank()) {
            return firstNovelUrl.trim()
        }
        return guessHomeUrlFromPattern(adapter.domainPattern)
    }

    fun guessHomeUrlFromPattern(domainPattern: String): String {
        if (domainPattern.isBlank()) return "https://"
        // 正規表現のエスケープを解除し、選択グループ (a|b) は最初の候補、(x\.)? のような任意サブドメインは除去
        var cleaned = domainPattern
            .replace("""\.""", ".")
            .replace(Regex("""^\^?https\??://"""), "")
            .replace(Regex("""\([^()|]+\)\?"""), "")
        cleaned = Regex("""\(([^()|]+)\|[^()]+\)""").replace(cleaned) { m -> m.groupValues[1] }
        cleaned = cleaned.replace("(", "").replace(")", "").replace("?", "")

        val hostCandidate = cleaned.substringBefore('/')
        val match = hostExtractRegex.find(hostCandidate)
        val host = match?.groupValues?.get(1)?.trim('.')
        return if (!host.isNullOrBlank() && host.contains('.')) {
            "https://$host/"
        } else {
            "https://"
        }
    }

    private fun isHttpUrl(url: String): Boolean {
        val lower = url.trim().lowercase(Locale.ROOT)
        return lower.startsWith("http://") || lower.startsWith("https://")
    }
}
