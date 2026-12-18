package io.zer0.muse.live

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import io.zer0.common.Logger
import io.zer0.muse.MainActivity
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.util.GlobalCoroutineExceptionHandler
import io.zer0.muse.util.withAppLanguage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.koin.core.context.GlobalContext

internal class LiveCallService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + GlobalCoroutineExceptionHandler)
    private var active: LiveCallController? = null

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val call = LiveCalls.forId(intent?.getStringExtra(EXTRA_CALL))
        val action = intent?.action
        when (action) {
            START -> if (call != null && call.background.value == LiveBackground.STARTING) {
                if (LiveCalls.visible && notificationsAllowed(this)) {
                    promote(call)
                } else {
                    call.backgroundDenied()
                    stopSelf(startId)
                }
            } else if (active == null) stopSelf(startId)
            MUTE, UNMUTE -> if (call != null && call === active && call.background.value == LiveBackground.ACTIVE) {
                call.session.setMuted(action == MUTE)
            } else if (active == null) stopSelf(startId)
            END -> if (call != null && call === active && call.background.value == LiveBackground.ACTIVE) {
                call.hangUp()
            } else if (active == null) stopSelf(startId)
            else -> if (active == null) stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    private fun promote(call: LiveCallController) {
        try {
            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(call, call.session.state.value.muted), type)
            active = call
            call.backgroundStarted()
            scope.launch {
                call.session.state.map { it.muted }.distinctUntilChanged().collect { muted ->
                    try {
                        getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, notification(call, muted))
                    } catch (error: RuntimeException) {
                        Logger.w("MuseLive", "Live notification update failed (${error.javaClass.simpleName})")
                        call.backgroundDenied()
                    }
                }
            }
        } catch (error: RuntimeException) {
            Logger.w("MuseLive", "Live foreground microphone could not start (${error.javaClass.simpleName})")
            call.backgroundDenied()
            stopSelf()
        }
    }

    private fun notification(call: LiveCallController, muted: Boolean): android.app.Notification {
        val text = localized(this)
        val open = Intent(this, MainActivity::class.java)
            .setAction(ACTION_OPEN)
            .setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(EXTRA_CALL, call.id)
            .setData(android.net.Uri.fromParts("mulin-live", call.id, null))
        val content = PendingIntent.getActivity(this, 0, open, PENDING_FLAGS)
        fun action(name: String, request: Int) = PendingIntent.getService(
            this,
            request,
            serviceIntent(this, call.id, name),
            PENDING_FLAGS,
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(text.getString(R.string.live_call_notification_title))
            .setContentText(text.getString(if (muted) R.string.live_muted else R.string.live_call_return))
            .setContentIntent(content)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setStyle(
                NotificationCompat.CallStyle.forOngoingCall(
                    Person.Builder().setName(text.getString(R.string.live_call_notification_title)).build(),
                    action(END, 2),
                ),
            )
            .addAction(
                0,
                text.getString(if (muted) R.string.live_unmute else R.string.live_mute),
                action(if (muted) UNMUTE else MUTE, 1),
            )
            .build()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        active?.hangUp()
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        scope.cancel()
        active?.takeIf { LiveCalls.forId(it.id) === it && it.background.value == LiveBackground.ACTIVE }?.backgroundDenied()
        active = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    companion object {
        const val ACTION_OPEN = "io.zer0.muse.live.OPEN_CALL"
        const val EXTRA_CALL = "live_call_id"
        private const val START = "io.zer0.muse.live.START_BACKGROUND"
        private const val MUTE = "io.zer0.muse.live.MUTE_CALL"
        private const val UNMUTE = "io.zer0.muse.live.UNMUTE_CALL"
        private const val END = "io.zer0.muse.live.END_CALL"
        private const val CHANNEL = "live_voice_call"
        private const val NOTIFICATION_ID = 8417
        private const val PENDING_FLAGS = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

        private fun localized(context: Context): Context {
            val language = GlobalContext.getOrNull()?.get<SettingsRepository>()?.getLanguageSync()
            return if (language == null) context else context.withAppLanguage(language)
        }

        fun notificationsAllowed(context: Context): Boolean {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                return false
            }
            val manager = context.getSystemService(NotificationManager::class.java) ?: return false
            return NotificationManagerCompat.from(context).areNotificationsEnabled() &&
                manager.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
        }

        fun start(context: Context, call: String): Boolean = try {
            val manager = checkNotNull(context.getSystemService(NotificationManager::class.java))
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL,
                    localized(context).getString(R.string.live_call_notification_title),
                    NotificationManager.IMPORTANCE_LOW,
                ),
            )
            if (!notificationsAllowed(context)) {
                false
            } else {
                ContextCompat.startForegroundService(context, serviceIntent(context, call, START)) != null
            }
        } catch (error: RuntimeException) {
            Logger.w("MuseLive", "Live background start was rejected (${error.javaClass.simpleName})")
            false
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, LiveCallService::class.java))
        }

        private fun serviceIntent(context: Context, call: String, action: String): Intent =
            Intent(context, LiveCallService::class.java).setAction(action).putExtra(EXTRA_CALL, call)
                .setData(android.net.Uri.fromParts("mulin-live", call, null))
    }
}
