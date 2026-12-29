package com.escapethepoket.launcher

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
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.io.File

/**
 * UI-facing download state, shared between [DownloadService] and the
 * activity via the service's companion [MutableStateFlow]. The actual
 * depot download runs inside the foreground service so it continues
 * while the app is in the background / screen is off.
 */
sealed interface DownloadState {
    data object Idle : DownloadState

    data class Running(val progress: Float, val message: String) : DownloadState

    data class Finished(
        val success: Boolean,
        val cancelled: Boolean,
        val buildId: String?,
        /** Depot summary on success, error message on failure. */
        val summaryOrError: String,
        val finishedAtMs: Long
    ) : DownloadState
}

/** Persists the user's [DownloadSpeed] selection; read by the service at download start. */
object DownloadSpeedSetting {
    private const val PREFS_NAME = "download_prefs"
    private const val KEY_SPEED = "speed"

    fun load(context: Context): DownloadSpeed =
        DownloadSpeed.fromName(
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_SPEED, null)
        )

    fun save(context: Context, speed: DownloadSpeed) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_SPEED, speed.name)
            .apply()
    }
}

/**
 * Foreground service that downloads the game depot in the background.
 *
 * - Shows an ongoing progress notification while downloading.
 * - Posts a result notification on completion, error, or cancellation.
 * - Credentials and the target directory are read from the app's own
 *   storage (same sources the activity uses), so no secrets travel
 *   through intents.
 */
class DownloadService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var downloadJob: Job? = null

    @Volatile private var lastNotifiedPercent = -1
    @Volatile private var lastNotifiedMessage: String = ""

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            downloadJob?.cancel()
            if (downloadJob?.isActive != true) stopSelf()
            return START_NOT_STICKY
        }
        if (downloadJob?.isActive == true) {
            return START_NOT_STICKY
        }
        ensureChannels()
        // Must move to foreground quickly after startForegroundService().
        val initial = buildOngoingNotification(0, "ダウンロードを開始しています...")
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(
                ONGOING_NOTIFICATION_ID,
                initial,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(ONGOING_NOTIFICATION_ID, initial)
        }
        state.value = DownloadState.Running(0f, "ダウンロードを開始しています...")
        downloadJob = serviceScope.launch { runDownload() }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        downloadJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    private suspend fun runDownload() {
        val appContext = applicationContext
        val authManager = SteamAuthManager(appContext)
        val runtimeManager = RuntimeManager(appContext)
        try {
            val result = SteamContentDownloader(appContext).downloadApp(
                appId = OptimizationGenerator.STEAM_APP_ID.toInt(),
                username = authManager.loadSession().accountName,
                refreshToken = authManager.getRefreshToken(),
                targetDir = File(runtimeManager.getGameDirPath()),
                maxParallelChunks = DownloadSpeedSetting.load(appContext).parallelChunks,
                onProgress = { progress, message -> onDownloadProgress(progress, message) }
            )
            result.onSuccess { info ->
                runtimeManager.markRuntimeReady()
                state.value = DownloadState.Finished(
                    success = true,
                    cancelled = false,
                    buildId = info.buildId,
                    summaryOrError = info.summary,
                    finishedAtMs = System.currentTimeMillis()
                )
                postResultNotification(
                    title = "ダウンロード完了",
                    body = "Escape the Backrooms のダウンロードが完了しました (BuildID: ${info.buildId})",
                    bigText = info.summary
                )
            }.onFailure { err ->
                runtimeManager.markRuntimeReady()
                val message = err.message ?: "不明なエラー"
                state.value = DownloadState.Finished(
                    success = false,
                    cancelled = false,
                    buildId = null,
                    summaryOrError = message,
                    finishedAtMs = System.currentTimeMillis()
                )
                postResultNotification(
                    title = "ダウンロードエラー",
                    body = "ダウンロードでエラーが発生しました。再実行すると検証して不足分だけ再開します。",
                    bigText = message
                )
            }
        } catch (e: CancellationException) {
            state.value = DownloadState.Finished(
                success = false,
                cancelled = true,
                buildId = null,
                summaryOrError = "ダウンロードをキャンセルしました",
                finishedAtMs = System.currentTimeMillis()
            )
            postResultNotification(
                title = "ダウンロード中止",
                body = "ダウンロードを中止しました。再実行すると検証して不足分だけ再開します。",
                bigText = null
            )
        } catch (e: Throwable) {
            runtimeManager.markRuntimeReady()
            val message = e.message ?: "不明なエラー"
            state.value = DownloadState.Finished(
                success = false,
                cancelled = false,
                buildId = null,
                summaryOrError = message,
                finishedAtMs = System.currentTimeMillis()
            )
            postResultNotification(
                title = "ダウンロードエラー",
                body = "ダウンロードでエラーが発生しました。再実行すると検証して不足分だけ再開します。",
                bigText = message
            )
        } finally {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun onDownloadProgress(progress: Float, message: String) {
        val clamped = progress.coerceIn(0f, 1f)
        val percent = (clamped * 100).toInt()
        if (percent == lastNotifiedPercent && message == lastNotifiedMessage) return
        lastNotifiedPercent = percent
        lastNotifiedMessage = message
        state.value = DownloadState.Running(clamped, message)
        notificationManager()?.notify(
            ONGOING_NOTIFICATION_ID,
            buildOngoingNotification(percent, message)
        )
    }

    private fun buildOngoingNotification(percent: Int, message: String): Notification {
        val cancelIntent = PendingIntent.getService(
            this,
            0,
            Intent(this, DownloadService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_PROGRESS)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("ゲームデータをダウンロード中")
            .setContentText(message)
            .setSubText(if (percent in 1..99) "$percent%" else null)
            .setProgress(100, percent, percent <= 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppPendingIntent())
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                "キャンセル",
                cancelIntent
            )
            .build()
    }

    private fun postResultNotification(title: String, body: String, bigText: String?) {
        ensureChannels()
        val builder = NotificationCompat.Builder(this, CHANNEL_RESULT)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(body)
            .setAutoCancel(true)
            .setContentIntent(openAppPendingIntent())
        if (!bigText.isNullOrBlank()) {
            builder.setStyle(NotificationCompat.BigTextStyle().bigText(bigText.take(1200)))
        }
        notificationManager()?.notify(RESULT_NOTIFICATION_ID, builder.build())
    }

    private fun openAppPendingIntent(): PendingIntent {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        return PendingIntent.getActivity(
            this,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun ensureChannels() {
        val nm = notificationManager() ?: return
        if (nm.getNotificationChannel(CHANNEL_PROGRESS) == null) {
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_PROGRESS,
                    "ダウンロード進捗",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "バックグラウンドでのダウンロード進捗を表示します"
                }
            )
        }
        if (nm.getNotificationChannel(CHANNEL_RESULT) == null) {
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_RESULT,
                    "ダウンロード結果",
                    NotificationManager.IMPORTANCE_DEFAULT
                ).apply {
                    description = "ダウンロード完了・エラーの通知を表示します"
                }
            )
        }
    }

    private fun notificationManager(): NotificationManager? =
        getSystemService(NotificationManager::class.java)

    companion object {
        const val ACTION_CANCEL = "com.escapethepoket.launcher.action.CANCEL_DOWNLOAD"

        private const val CHANNEL_PROGRESS = "depot_download_progress"
        private const val CHANNEL_RESULT = "depot_download_result"
        private const val ONGOING_NOTIFICATION_ID = 1001
        private const val RESULT_NOTIFICATION_ID = 1002

        /** Shared UI state; collected by MainActivity to mirror progress/results. */
        val state = MutableStateFlow<DownloadState>(DownloadState.Idle)

        fun start(context: Context) {
            ContextCompat.startForegroundService(
                context,
                Intent(context, DownloadService::class.java)
            )
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, DownloadService::class.java))
        }

        fun clearFinished() {
            if (state.value is DownloadState.Finished) {
                state.value = DownloadState.Idle
            }
        }
    }
}
