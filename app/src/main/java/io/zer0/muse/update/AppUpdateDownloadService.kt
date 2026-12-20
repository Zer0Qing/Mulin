package io.zer0.muse.update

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
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.MainActivity
import io.zer0.muse.R
import io.zer0.muse.util.GlobalCoroutineExceptionHandler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import org.koin.core.context.GlobalContext

class AppUpdateDownloadService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + GlobalCoroutineExceptionHandler)
    private var downloadJob: Job? = null
    private var lastPercent = -1
    private var lastUpdateAt = 0L

    override fun onCreate() {
        super.onCreate()
        ensureChannels()
        startForegroundCompat(buildProgressNotification(getString(R.string.app_update_notif_preparing), null, null))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            downloadJob?.cancel()
            if (downloadJob == null) {
                stopForegroundCompat()
                stopSelf()
            }
            return START_NOT_STICKY
        }
        val releaseJson = intent?.getStringExtra(EXTRA_RELEASE_JSON)
        val release = releaseJson?.let { raw ->
            resultOf { AppJson.decodeFromString(UpdateChecker.ReleaseInfo.serializer(), raw) }
                .onError { msg, _ -> Logger.w(TAG, "Invalid release extra: $msg") }
                .getOrNull()
        }
        if (release == null) {
            stopForegroundCompat()
            stopSelf()
            return START_NOT_STICKY
        }
        if (downloadJob?.isActive == true) {
            Logger.i(TAG, "App update download already in progress")
            return START_NOT_STICKY
        }

        val manager = GlobalContext.getOrNull()?.getOrNull<AppUpdateManager>()
        if (manager == null) {
            Logger.w(TAG, "AppUpdateManager unavailable in GlobalContext")
            stopForegroundCompat()
            stopSelf()
            return START_NOT_STICKY
        }

        notificationManager.cancel(NOTIF_ID_RESULT)
        downloadJob = scope.launch {
            val observer = launch {
                manager.state.collectLatest { state ->
                    maybeUpdateProgressNotification(state)
                }
            }
            val result = try {
                manager.runDownloadInService(release)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Logger.e(TAG, "App update service failed: ${error.message}", error)
                AppUpdateDownloadState.Failed(
                    release = release,
                    asset = null,
                    arch = "unknown",
                    reason = UpdateFailureReason.NETWORK_FAILED,
                    detail = error.message,
                )
            } finally {
                observer.cancel()
            }
            stopForegroundCompat()
            when (result) {
                is AppUpdateDownloadState.ReadyToInstall -> postReadyNotification(result)
                is AppUpdateDownloadState.Failed -> postFailedNotification(result.release)
                else -> Unit
            }
        }
        downloadJob?.invokeOnCompletion {
            stopForegroundCompat()
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun maybeUpdateProgressNotification(state: AppUpdateDownloadState) {
        val now = System.currentTimeMillis()
        when (state) {
            is AppUpdateDownloadState.Downloading -> {
                val percent = state.progressPercent ?: -1
                if (percent >= 0 && percent == lastPercent && now - lastUpdateAt < NOTIFY_THROTTLE_MS) return
                if (now - lastUpdateAt < NOTIFY_THROTTLE_MS && percent < 100) return
                lastPercent = percent
                lastUpdateAt = now
                val title = getString(R.string.app_update_notif_downloading, state.release.tagName)
                val channelLabel = getString(
                    if (state.channel == UpdateDownloadChannel.MIRROR) {
                        R.string.app_update_channel_mirror
                    } else {
                        R.string.app_update_channel_direct
                    },
                )
                val text = if (percent >= 0) {
                    getString(R.string.app_update_notif_progress, percent, channelLabel)
                } else {
                    channelLabel
                }
                notificationManager.notify(
                    NOTIF_ID_PROGRESS,
                    buildProgressNotification(title, percent.takeIf { it >= 0 }, text),
                )
            }

            is AppUpdateDownloadState.Verifying -> {
                lastUpdateAt = now
                notificationManager.notify(
                    NOTIF_ID_PROGRESS,
                    buildProgressNotification(
                        getString(R.string.app_update_notif_verifying, state.release.tagName),
                        null,
                        null,
                    ),
                )
            }

            else -> Unit
        }
    }

    private fun buildProgressNotification(title: String, progressPercent: Int?, text: String?): Notification {
        val openPending = buildOpenAppPendingIntent(REQ_OPEN_PROGRESS)
        val cancelIntent = Intent(this, AppUpdateDownloadService::class.java).apply { action = ACTION_CANCEL }
        val cancelPending = PendingIntent.getService(
            this,
            REQ_CANCEL,
            cancelIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_PROGRESS)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openPending)
            .setProgress(100, (progressPercent ?: 0).coerceIn(0, 100), progressPercent == null)
            .addAction(0, getString(R.string.common_cancel), cancelPending)
            .build()
    }

    private fun postReadyNotification(state: AppUpdateDownloadState.ReadyToInstall) {
        val canInstall = AppUpdateInstaller.canInstallPackages(this)
        val actionPending = if (canInstall) {
            resultOf {
                PendingIntent.getActivity(
                    this,
                    REQ_INSTALL_READY,
                    AppUpdateInstaller.buildInstallApkIntent(this, state.apkFile),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
            }.onError { msg, _ ->
                Logger.w(TAG, "Failed to build install PendingIntent: $msg")
            }.getOrNull() ?: buildOpenAppPendingIntent(REQ_OPEN_RESULT)
        } else {
            buildOpenAppPendingIntent(REQ_OPEN_RESULT)
        }
        val notification = NotificationCompat.Builder(this, CHANNEL_RESULT)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(getString(R.string.app_update_notif_ready_title, state.release.tagName))
            .setContentText(getString(R.string.app_update_notif_ready_text))
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(actionPending)
            .addAction(0, getString(R.string.app_update_action_install), actionPending)
            .build()
        resultOf { notificationManager.notify(NOTIF_ID_RESULT, notification) }
            .onError { msg, _ -> Logger.w(TAG, "Notify ready failed: $msg") }
    }

    private fun postFailedNotification(release: UpdateChecker.ReleaseInfo) {
        val retryIntent = Intent(this, AppUpdateDownloadService::class.java).apply {
            action = ACTION_START
            putExtra(EXTRA_RELEASE_JSON, AppJson.encodeToString(UpdateChecker.ReleaseInfo.serializer(), release))
        }
        val retryPending = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            PendingIntent.getForegroundService(
                this,
                REQ_RETRY,
                retryIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        } else {
            PendingIntent.getService(
                this,
                REQ_RETRY,
                retryIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }
        val officialPending = PendingIntent.getActivity(
            this,
            REQ_OPEN_OFFICIAL,
            UpdateNotifier.buildOfficialDownloadIntent(),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(this, CHANNEL_RESULT)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle(getString(R.string.app_update_notif_failed_title, release.tagName))
            .setContentText(getString(R.string.app_update_notif_failed_text))
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(buildOpenAppPendingIntent(REQ_OPEN_RESULT))
            .addAction(0, getString(R.string.app_update_action_retry), retryPending)
            .addAction(0, getString(R.string.app_update_action_official), officialPending)
            .build()
        resultOf { notificationManager.notify(NOTIF_ID_RESULT, notification) }
            .onError { msg, _ -> Logger.w(TAG, "Notify failed failed: $msg") }
    }

    private fun buildOpenAppPendingIntent(requestCode: Int): PendingIntent {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra(EXTRA_OPEN_APP_UPDATE, true)
        }
        return PendingIntent.getActivity(
            this,
            requestCode,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun ensureChannels() {
        val manager = notificationManager
        if (manager.getNotificationChannel(CHANNEL_PROGRESS) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_PROGRESS,
                    getString(R.string.app_update_notif_channel_progress),
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = getString(R.string.app_update_notif_channel_progress_desc)
                    setShowBadge(false)
                },
            )
        }
        if (manager.getNotificationChannel(CHANNEL_RESULT) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_RESULT,
                    getString(R.string.app_update_notif_channel_result),
                    NotificationManager.IMPORTANCE_DEFAULT,
                ).apply {
                    description = getString(R.string.app_update_notif_channel_result_desc)
                },
            )
        }
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID_PROGRESS, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID_PROGRESS, notification)
        }
    }

    private fun stopForegroundCompat() {
        resultOf { stopForeground(STOP_FOREGROUND_REMOVE) }
            .onError { msg, _ -> Logger.d(TAG, "stopForeground ignored: $msg") }
    }

    private val notificationManager: NotificationManager
        get() = getSystemService(NotificationManager::class.java)

    companion object {
        private const val TAG = "AppUpdateService"
        private const val CHANNEL_PROGRESS = "app_update_progress"
        private const val CHANNEL_RESULT = "app_update_result"
        private const val NOTIF_ID_PROGRESS = 9010
        private const val NOTIF_ID_RESULT = 9011
        private const val NOTIFY_THROTTLE_MS = 500L

        const val ACTION_START = "io.zer0.muse.update.START"
        const val ACTION_CANCEL = "io.zer0.muse.update.CANCEL"
        const val EXTRA_RELEASE_JSON = "app_update_release_json"
        const val EXTRA_OPEN_APP_UPDATE = "open_app_update_dialog"

        private const val REQ_OPEN_PROGRESS = 9012
        private const val REQ_OPEN_RESULT = 9013
        private const val REQ_CANCEL = 9014
        private const val REQ_INSTALL_READY = 9015
        private const val REQ_RETRY = 9016
        private const val REQ_OPEN_OFFICIAL = 9017

        fun start(context: Context, release: UpdateChecker.ReleaseInfo) {
            val intent = Intent(context, AppUpdateDownloadService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_RELEASE_JSON, AppJson.encodeToString(UpdateChecker.ReleaseInfo.serializer(), release))
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun cancel(context: Context) {
            resultOf {
                context.startService(
                    Intent(context, AppUpdateDownloadService::class.java).apply { action = ACTION_CANCEL },
                )
            }.onError { msg, _ ->
                Logger.d(TAG, "Cancel service ignored: $msg")
            }
        }
    }
}
