package com.example.universalnovelreader.data.storage

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Serializable
enum class ActivityLogLevel {
    INFO,
    SUCCESS,
    WARN,
    ERROR
}

@Serializable
data class ActivityLogEntry(
    val timestamp: String,
    val level: ActivityLogLevel = ActivityLogLevel.INFO,
    val message: String
)

/**
 * 最大件数（リングバッファ）を管理する純粋ロジッククラス（単体テスト可能）。
 */
class ActivityLogRingBuffer(
    val maxEntries: Int = DEFAULT_MAX_ENTRIES
) {
    private val entries = ArrayDeque<ActivityLogEntry>()

    fun loadAll(initial: List<ActivityLogEntry>) {
        entries.clear()
        val trimmed = if (initial.size > maxEntries) initial.takeLast(maxEntries) else initial
        entries.addAll(trimmed)
    }

    fun append(entry: ActivityLogEntry): List<ActivityLogEntry> {
        entries.addLast(entry)
        while (entries.size > maxEntries) {
            entries.removeFirst()
        }
        return snapshotNewestFirst()
    }

    fun clear(): List<ActivityLogEntry> {
        entries.clear()
        return emptyList()
    }

    fun snapshotOldestFirst(): List<ActivityLogEntry> = entries.toList()

    fun snapshotNewestFirst(): List<ActivityLogEntry> = entries.asReversed().toList()

    companion object {
        const val DEFAULT_MAX_ENTRIES = 200
    }
}

/**
 * アプリ全体（画面操作・一括更新・バックグラウンド定期更新）で共有する動作ログストア。
 * 最新最大 200 件だけを JSON ファイルへ軽量永続化する。
 */
object ActivityLogStore {
    const val MAX_ENTRIES = ActivityLogRingBuffer.DEFAULT_MAX_ENTRIES
    private const val FILE_NAME = "activity_logs.json"

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val lock = Any()
    private val buffer = ActivityLogRingBuffer(MAX_ENTRIES)
    private var initialized = false
    private var logFile: File? = null

    private val _logs = MutableStateFlow<List<ActivityLogEntry>>(emptyList())
    val logs: StateFlow<List<ActivityLogEntry>> = _logs.asStateFlow()

    fun init(context: Context) {
        synchronized(lock) {
            if (initialized) return
            val file = File(context.applicationContext.filesDir, FILE_NAME)
            logFile = file
            if (file.exists()) {
                runCatching {
                    val loaded = json.decodeFromString<List<ActivityLogEntry>>(file.readText(Charsets.UTF_8))
                    buffer.loadAll(loaded)
                }
            }
            _logs.value = buffer.snapshotNewestFirst()
            initialized = true
        }
    }

    fun log(
        context: Context? = null,
        message: String,
        level: ActivityLogLevel = ActivityLogLevel.INFO
    ) {
        val trimmed = message.trim()
        if (trimmed.isEmpty()) return
        context?.let { init(it) }
        val ts = SimpleDateFormat("MM/dd HH:mm:ss", Locale.getDefault()).format(Date())
        synchronized(lock) {
            val snapshot = buffer.append(
                ActivityLogEntry(
                    timestamp = ts,
                    level = level,
                    message = trimmed
                )
            )
            _logs.value = snapshot
            persistLocked()
        }
        com.example.universalnovelreader.worker.SyncTaskCoordinator.onProgressLog(trimmed)
    }

    fun clear(context: Context? = null) {
        context?.let { init(it) }
        synchronized(lock) {
            _logs.value = buffer.clear()
            persistLocked()
        }
    }

    fun formatForExport(): String {
        val list = _logs.value
        if (list.isEmpty()) return ""
        return list.joinToString("\n") { "[${it.timestamp}] [${it.level.name}] ${it.message}" }
    }

    private fun persistLocked() {
        val file = logFile ?: return
        runCatching {
            file.writeText(json.encodeToString(buffer.snapshotOldestFirst()), Charsets.UTF_8)
        }
    }
}
