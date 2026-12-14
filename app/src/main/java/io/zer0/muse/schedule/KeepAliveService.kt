package io.zer0.muse.schedule

import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.KeepAlivePolicy
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.notification.MuseNotificationManager
import io.zer0.muse.util.GlobalCoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.koin.core.context.GlobalContext

/**
 * v2.6.9: 常驻保活前台服务（用户显式开启）。
 *
 * 为什么需要它：
 * 定时任务、AI 主动私信、朋友圈调度都跑在应用进程里。进程被 ROM 回收后，
 * WorkManager 最快也要 15 分钟才回来，中间的消息全部错过。
 * 一个常驻前台服务能把进程钉在前台级别，这是 Android 上唯一「合规且有效」的保活手段。
 *
 * 与 [ChatGenerationService] 的区别：
 * 那个是「生成期间临时进入前台」，生成完就退；这个是「用户主动开启的常驻」，
 * 生命周期由设置开关控制，不随单次生成结束。
 *
 * 诚实边界（写清楚，避免误导用户）：
 *  - Android 强制要求前台服务必须有可见通知，**不能隐藏**。任何声称能隐藏的都不是正规手段。
 *  - 国产 ROM（MIUI/EMUI/ColorOS…）会额外清理后台，仍需用户在系统设置里放自启动白名单，
 *    这部分只能引导、无法自动完成。
 *  - 不做任何伪装成其他应用的形为：改包名/仿冒图标/隐藏图标都属于恶意软件特征，
 *    会被应用商店判定为风险应用。
 *
 * 保活手段（全部合规）：
 *  1. startForeground + 常驻通知（进程优先级提升到前台）
 *  2. 可选 WakeLock（用户开启时持有，防止 Doze 让 CPU 休眠导致网络挂起）
 *  3. onTaskRemoved 触发重启（用户从最近任务划掉后尝试拉起）
 *  4. START_STICKY（系统内存回收后自动重建）
 *  5. 心跳协程定期刷新存活状态（错过的调度由各功能自己的 Worker 与前台补触发负责，不在这里做）
 */
class KeepAliveService : Service() {

    companion object {
        private const val TAG = "KeepAliveService"

        const val ACTION_START = "io.zer0.muse.action.KEEP_ALIVE_START"
        const val ACTION_STOP = "io.zer0.muse.action.KEEP_ALIVE_STOP"

        private const val NOTIFICATION_ID = 31001
        private const val CHANNEL_ID = MuseNotificationManager.CHANNEL_KEEP_ALIVE
        private const val HEARTBEAT_INTERVAL_MS = 60_000L

        private val state = MutableStateFlow(KeepAliveStatus.Stopped)
        internal val status = state.asStateFlow()

        fun start(context: Context): Boolean {
            if (state.value != KeepAliveStatus.Running) state.value = KeepAliveStatus.Starting
            return resultOf {
                val intent = Intent(context, KeepAliveService::class.java).setAction(ACTION_START)
                val started = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
                checkNotNull(started)
                true
            }.onError { _, error ->
                Logger.w(TAG, "启动常驻服务失败", error)
                state.compareAndSet(KeepAliveStatus.Starting, KeepAliveStatus.StartFailed)
            }.getOrNull() == true
        }

        fun stop(context: Context) {
            resultOf {
                context.stopService(Intent(context, KeepAliveService::class.java))
                state.value = KeepAliveStatus.Stopped
            }.onError { _, error ->
                Logger.w(TAG, "停止常驻服务失败", error)
                state.value = KeepAliveStatus.StopFailed
            }
        }
    }

    // 服务回调、设置应用和锁的释放在同一线程串行，销毁后不会再补申请锁。
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + GlobalCoroutineExceptionHandler)
    private var wakeLock: PowerManager.WakeLock? = null
    private var foreground = false

    override fun onCreate() {
        super.onCreate()
        foreground = enterForeground()
        if (!foreground) {
            failStart()
            return
        }
        state.value = KeepAliveStatus.Running
        observePolicy()
    }

    private fun failStart() {
        state.value = KeepAliveStatus.StartFailed
        shutDown()
    }

    private fun shutDown() {
        serviceScope.cancel()
        releaseWakeLock()
        if (foreground) stopForeground(STOP_FOREGROUND_REMOVE)
        foreground = false
        stopSelf()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) state.value = KeepAliveStatus.Stopped
        if (!foreground || intent?.action == ACTION_STOP) {
            shutDown()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /**
     * 用户从最近任务划掉应用时触发。
     *
     * 这里尝试重新拉起自己——划掉后进程通常还会存活很短时间，
     * 这个窗口内重启服务成功率较高。ROM 深度清理时仍会失败，属预期。
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        if (foreground && state.value == KeepAliveStatus.Running) start(applicationContext)
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        serviceScope.cancel()
        releaseWakeLock()
        if (foreground) {
            state.compareAndSet(KeepAliveStatus.Running, KeepAliveStatus.Stopped)
            state.compareAndSet(KeepAliveStatus.StopFailed, KeepAliveStatus.Stopped)
        }
        super.onDestroy()
    }

    private fun enterForeground(customTitle: String = "", customText: String = ""): Boolean = resultOf {
        if (!foreground) MuseNotificationManager(this).ensureChannels()
        val notification = buildNotification(customTitle, customText)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        true
    }.onError { _, error -> Logger.e(TAG, "常驻通知启动失败", error) }.getOrNull() == true

    private fun buildNotification(customTitle: String, customText: String): Notification {
        val title = customTitle.ifBlank { getString(R.string.keep_alive_notification_title) }
        val body = customText.ifBlank { getString(R.string.keep_alive_notification_text) }

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_muse_logo)
            .setContentTitle(title)
            .setContentText(body)
            .setOngoing(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
        // 点击回到应用主界面
        runCatching {
            val launch = packageManager.getLaunchIntentForPackage(packageName)
            if (launch != null) {
                builder.setContentIntent(
                    android.app.PendingIntent.getActivity(
                        this,
                        0,
                        launch,
                        android.app.PendingIntent.FLAG_UPDATE_CURRENT or
                            android.app.PendingIntent.FLAG_IMMUTABLE,
                    ),
                )
            }
        }
        return builder.build()
    }

    /**
     * 心跳：定期记录存活状态。
     *
     * 这里刻意只做「轻量唤醒 + 日志」，不直接跑生成任务——
     * 生成任务由 ScheduledTaskRunner / ProactiveMessageRunner 各自的轮询负责，
     * 服务只保证进程活着，不重复实现调度逻辑（否则会出现双份轮询互抢）。
     */
    private fun startHeartbeat() {
        serviceScope.launch {
            var tick = 0L
            while (isActive) {
                delay(HEARTBEAT_INTERVAL_MS)
                tick++
                if (tick % 10 == 0L) {
                    Logger.d(TAG, "常驻心跳存活，已运行 $tick 分钟")
                }
            }
        }
    }

    private fun observePolicy() {
        serviceScope.launch {
            val requested = MutableStateFlow(false)
            launch { observeWakeLock(requested, ::acquireWakeLock, ::releaseWakeLock) }
            val policy = KeepAlivePolicyApplier(
                notify = ::enterForeground,
                acquire = { requested.value = true },
                release = { requested.value = false },
            )
            resultOf {
                val settings = GlobalContext.get().get<SettingsRepository>()
                var started = false
                settings.keepAlivePolicyFlow.collect { current ->
                    if (!current.enabled) {
                        state.value = KeepAliveStatus.Stopped
                        shutDown()
                    } else if (!policy.apply(current)) {
                        failStart()
                    } else if (!started) {
                        startHeartbeat()
                        started = true
                    }
                }
            }.onError { _, cause ->
                Logger.w(TAG, "常驻设置读取失败", cause)
                failStart()
            }
        }
    }

    private fun acquireWakeLock() {
        resultOf {
            val power = requireNotNull(getSystemService(PowerManager::class.java))
            val lock = wakeLock ?: power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Muse::KeepAlive").apply {
                setReferenceCounted(false)
                wakeLock = this
            }
            lock.acquire(24 * 60 * 60 * 1000L)
        }.onError { _, cause -> Logger.w(TAG, "获取 WakeLock 失败", cause) }
    }

    private fun releaseWakeLock() {
        resultOf {
            wakeLock?.let { if (it.isHeld) it.release() }
            wakeLock = null
        }.onError { _, cause -> Logger.w(TAG, "释放 WakeLock 失败", cause) }
    }
}

internal enum class KeepAliveStatus { Stopped, Starting, Running, StartFailed, StopFailed }

internal class KeepAlivePolicyApplier(
    private val notify: (String, String) -> Boolean,
    private val acquire: () -> Unit,
    private val release: () -> Unit,
) {
    private var previous = KeepAlivePolicy(enabled = true, wakeLock = false, title = "", text = "")

    fun apply(current: KeepAlivePolicy): Boolean {
        if ((current.title != previous.title || current.text != previous.text) &&
            !notify(current.title, current.text)
        ) {
            return false
        }
        // 文案更新不应重置用户授权的锁超时。
        if (current.wakeLock != previous.wakeLock) {
            if (current.wakeLock) acquire() else release()
        }
        previous = current
        return true
    }
}

// 有限租期避免服务失联后无限持锁，开关保持开启时提前续期。
internal suspend fun observeWakeLock(enabled: Flow<Boolean>, acquire: () -> Unit, release: () -> Unit) {
    enabled.distinctUntilChanged().collectLatest { requested ->
        if (!requested) return@collectLatest
        try {
            while (true) {
                acquire()
                delay(23 * 60 * 60 * 1000L)
            }
        } catch (error: SecurityException) {
            Logger.w("KeepAlive", "获取唤醒锁失败", error)
        } finally {
            release()
        }
    }
}
