package com.example.universalnovelreader.worker

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.example.universalnovelreader.MainActivity
import com.example.universalnovelreader.R
import com.example.universalnovelreader.data.storage.ActivityLogLevel
import com.example.universalnovelreader.data.storage.ActivityLogStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * アプリ全体の長時間同期処理（一括更新・目次更新・URL一括取り込み等）の
 * 実行状態・フォアグラウンド保護・キャンセルを一元管理するコーディネーター。
 */
object SyncTaskCoordinator {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val lock = Any()
    private var activeJob: Job? = null
    private var activeTitle: String = "小説データを同期中..."
    private var activeAppContext: Context? = null

    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private val _currentLabel = MutableStateFlow<String?>(null)
    val currentLabel: StateFlow<String?> = _currentLabel.asStateFlow()

    /**
     * 汎用データ同期タスクをフォアグラウンド保護付きで開始する。
     * すでに別の同期タスクが動作中の場合は false を返す。
     */
    fun launchTask(
        context: Context,
        title: String,
        onFinally: suspend () -> Unit = {},
        block: suspend (updateNotification: (String) -> Unit) -> Unit
    ): Boolean {
        val appContext = context.applicationContext
        synchronized(lock) {
            if (activeJob?.isActive == true) return false
            activeTitle = title
            activeAppContext = appContext
            _isRunning.value = true
            _currentLabel.value = title
            SyncForegroundService.start(appContext, title)
            activeJob = serviceScope.launch {
                try {
                    block { progressText ->
                        _currentLabel.value = progressText
                        SyncForegroundService.updateText(appContext, title, progressText)
                    }
                } catch (e: CancellationException) {
                    ActivityLogStore.log(appContext, "処理を中止しました", ActivityLogLevel.WARN)
                    throw e
                } finally {
                    try {
                        onFinally()
                    } finally {
                        synchronized(lock) {
                            activeJob = null
                            _isRunning.value = false
                            _currentLabel.value = null
                        }
                        SyncForegroundService.stop(appContext)
                    }
                }
            }
            return true
        }
    }

    fun onProgressLog(message: String) {
        val ctx: Context
        val title: String
        synchronized(lock) {
            if (activeJob?.isActive != true) return
            ctx = activeAppContext ?: return
            title = activeTitle
        }
        _currentLabel.value = message
        SyncForegroundService.updateText(ctx, title, message)
    }

    /**
     * 実行中の同期タスクを即座にキャンセルする（動作ログ画面・通知バー共通）。
     */
    fun cancelActiveTask(context: Context? = null): Boolean {
        val jobToCancel: Job?
        synchronized(lock) {
            jobToCancel = activeJob
        }
        if (jobToCancel != null && jobToCancel.isActive) {
            jobToCancel.cancel(CancellationException("Cancelled by user"))
            context?.let { SyncForegroundService.stop(it.applicationContext) }
            return true
        }
        context?.let { SyncForegroundService.stop(it.applicationContext) }
        return false
    }
}

/**
 * 画面オフや別アプリ遷移中も同期処理（一括更新・目次更新・URL一括取り込み）が
 * OS によって途中凍結されないように保護する汎用 dataSync フォアグラウンドサービス。
 * FOREGROUND_SERVICE_DEFERRED を指定しているため、数秒で終わる処理では通知は表示されない。
 */
class SyncForegroundService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL -> {
                ensureChannel()
                startForegroundCompat(buildNotification("同期を中止しています...", ""))
                SyncTaskCoordinator.cancelActiveTask(this)
                stopForegroundSafely()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_STOP -> {
                ensureChannel()
                startForegroundCompat(buildNotification("同期を終了しています...", ""))
                stopForegroundSafely()
                stopSelf()
                return START_NOT_STICKY
            }
            else -> {
                val title = intent?.getStringExtra(EXTRA_TITLE)?.takeIf { it.isNotBlank() }
                    ?: "小説データを同期中..."
                val text = intent?.getStringExtra(EXTRA_TEXT)?.takeIf { it.isNotBlank() }
                    ?: "タップして動作ログを確認"
                ensureChannel()
                startForegroundCompat(buildNotification(title, text))
                // 起動直前にすでにタスク完了していた場合は即座に終了（ForegroundServiceDidNotStartInTimeException 回避）
                if (!SyncTaskCoordinator.isRunning.value) {
                    stopForegroundSafely()
                    stopSelf()
                }
                return START_NOT_STICKY
            }
        }
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        ActivityLogStore.log(
            this,
            "OS のフォアグラウンド実行時間上限に達したため同期を停止しました",
            ActivityLogLevel.WARN
        )
        SyncTaskCoordinator.cancelActiveTask(this)
        stopForegroundSafely()
        stopSelf()
    }

    override fun onDestroy() {
        super.onDestroy()
    }

    private fun stopForegroundSafely() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (manager.getNotificationChannel(CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "データ同期の進行状況",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "一括更新・目次更新・URL取り込みの進行状況と中止操作を表示します"
                    setShowBadge(false)
                }
                manager.createNotificationChannel(channel)
            }
        }
    }

    private fun buildNotification(title: String, text: String): Notification {
        val openLogIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(EXTRA_OPEN_ACTIVITY_LOG, true)
        }
        val openLogPendingIntent = PendingIntent.getActivity(
            this,
            REQ_OPEN_LOG,
            openLogIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val cancelIntent = Intent(this, SyncForegroundService::class.java).apply {
            action = ACTION_CANCEL
        }
        val cancelPendingIntent = PendingIntent.getService(
            this,
            REQ_CANCEL,
            cancelIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setProgress(0, 0, true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_DEFERRED)
            .setContentIntent(openLogPendingIntent)
            .addAction(0, "中止", cancelPendingIntent)
            .build()
    }

    companion object {
        const val CHANNEL_ID = "universal_novel_reader_sync_progress"
        const val NOTIFICATION_ID = 1002
        const val EXTRA_OPEN_ACTIVITY_LOG = "extra_open_activity_log"

        private const val ACTION_START = "com.example.universalnovelreader.action.SYNC_START"
        private const val ACTION_STOP = "com.example.universalnovelreader.action.SYNC_STOP"
        private const val ACTION_CANCEL = "com.example.universalnovelreader.action.SYNC_CANCEL"
        private const val EXTRA_TITLE = "extra_title"
        private const val EXTRA_TEXT = "extra_text"
        private const val REQ_OPEN_LOG = 2001
        private const val REQ_CANCEL = 2002
        @Volatile
        private var startedAtMs: Long = 0L
        @Volatile
        private var lastNotifiedAtMs: Long = 0L

        fun start(context: Context, title: String, text: String = "タップして動作ログを確認") {
            startedAtMs = System.currentTimeMillis()
            lastNotifiedAtMs = 0L
            val intent = Intent(context, SyncForegroundService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_TEXT, text)
            }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (e: Exception) {
                // バックグラウンド制約等で FGS 起動できない場合も同期処理自体は継続する
                android.util.Log.w("SyncForegroundService", "startForegroundService skipped: ${e.message}")
            }
        }

        fun updateText(context: Context, title: String, text: String) {
            if (!SyncTaskCoordinator.isRunning.value) return
            val now = System.currentTimeMillis()
            // 短時間（3秒未満）で終わる更新では deferred 通知を不要に前倒し表示しない
            if (now - startedAtMs < 3_000L) return
            if (now - lastNotifiedAtMs < 1_000L) return
            lastNotifiedAtMs = now
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                if (manager.getNotificationChannel(CHANNEL_ID) == null) return
            }
            val openLogIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(EXTRA_OPEN_ACTIVITY_LOG, true)
            }
            val openLogPendingIntent = PendingIntent.getActivity(
                context,
                REQ_OPEN_LOG,
                openLogIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val cancelIntent = Intent(context, SyncForegroundService::class.java).apply {
                action = ACTION_CANCEL
            }
            val cancelPendingIntent = PendingIntent.getService(
                context,
                REQ_CANCEL,
                cancelIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notification = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_launcher_monochrome)
                .setContentTitle(title)
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setProgress(0, 0, true)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_DEFERRED)
                .setContentIntent(openLogPendingIntent)
                .addAction(0, "中止", cancelPendingIntent)
                .build()
            runCatching { manager.notify(NOTIFICATION_ID, notification) }
        }

        fun stop(context: Context) {
            val intent = Intent(context, SyncForegroundService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching { context.stopService(intent) }
        }
    }
}
