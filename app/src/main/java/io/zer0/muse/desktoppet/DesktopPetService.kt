package io.zer0.muse.desktoppet

import android.app.AppOpsManager
import android.app.ForegroundServiceStartNotAllowedException
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.Display
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.util.GlobalCoroutineExceptionHandler
import io.zer0.muse.util.withAppLanguage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.koin.core.context.GlobalContext

class DesktopPetService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + GlobalCoroutineExceptionHandler)
    private val handler = Handler(Looper.getMainLooper())
    private val settings by lazy { DesktopPetSettings.get(this) }
    private val appSettings by lazy { GlobalContext.getOrNull()?.getOrNull<SettingsRepository>() }
    private val appOps by lazy { getSystemService(AppOpsManager::class.java) }
    private val displays by lazy { getSystemService(DisplayManager::class.java) }
    private val keyguard by lazy { getSystemService(KeyguardManager::class.java) }
    private val power by lazy { getSystemService(PowerManager::class.java) }
    private var window: DesktopPetWindow? = null
    private var foreground = false
    private var screenOn = false
    private var language = ""
    private var fontSizeScale = "medium"
    private var builtInAssistantName: String? = null

    private val permissionListener = AppOpsManager.OnOpChangedListener { _, _ -> handler.post(::refresh) }
    private val screenListener = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            screenOn = intent.action != Intent.ACTION_SCREEN_OFF
            refresh()
        }
    }
    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY) refresh()
        }
    }

    override fun onCreate() {
        super.onCreate()
        language = appSettings?.getLanguageSync().orEmpty()
        screenOn = power.isInteractive
        appOps.startWatchingMode(AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW, packageName, permissionListener)
        displays.registerDisplayListener(displayListener, handler)
        ContextCompat.registerReceiver(
            this,
            screenListener,
            IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        scope.launch {
            var nameRes = settings.state.value.appearance.nameRes
            settings.state.collect { state ->
                val nextNameRes = state.appearance.nameRes
                refresh()
                if (foreground && nameRes != nextNameRes) {
                    getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification())
                }
                nameRes = nextNameRes
            }
        }
        scope.launch {
            val repository = GlobalContext.getOrNull()?.getOrNull<AssistantRepository>()
            repository?.observeById(AssistantRepository.BUILT_IN_ASSISTANT_ID)?.collect { assistant ->
                builtInAssistantName = assistant?.petChatName()
                refresh()
            }
        }
        scope.launch {
            appSettings?.fontSizeScaleFlow?.collect { current ->
                if (current != fontSizeScale) {
                    fontSizeScale = current
                    refresh()
                }
            }
        }
        scope.launch {
            appSettings?.languageFlow?.collect { current ->
                if (current != language) {
                    language = current
                    refresh()
                    if (foreground) getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification())
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP || !settings.state.value.enabled || !Settings.canDrawOverlays(this)) {
            disableAndStop()
            return START_NOT_STICKY
        }
        if (!foreground) {
            try {
                val notice = notification()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    startForeground(NOTIFICATION_ID, notice, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
                } else {
                    startForeground(NOTIFICATION_ID, notice)
                }
                foreground = true
                serviceState.value = StartState.RUNNING
            } catch (exception: RuntimeException) {
                val restoring = intent == null || intent.action == ACTION_RESTORE
                if (restoring && temporarilyDenied(exception) && Settings.canDrawOverlays(this)) {
                    Logger.w("DesktopPet", "System deferred desktop pet restore", exception)
                    serviceState.value = StartState.DEFERRED
                    stopSelf(startId)
                } else {
                    onWindowFailure(exception)
                }
                return START_NOT_STICKY
            }
        }
        refresh()
        return if (foreground) START_STICKY else START_NOT_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        refresh()
    }

    private fun refresh() {
        if (!foreground) return
        if (!settings.state.value.enabled || !Settings.canDrawOverlays(this)) {
            disableAndStop()
            return
        }
        if (!screenOn || keyguard.isKeyguardLocked) {
            window?.close()
            return
        }
        try {
            val activeWindow = window ?: openWindow().also { window = it }
            activeWindow.show(settings.state.value, withAppLanguage(language), fontSizeScale, builtInAssistantName)
        } catch (exception: RuntimeException) {
            onWindowFailure(exception)
        }
    }

    private fun openWindow(): DesktopPetWindow {
        val context = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val display = checkNotNull(displays.getDisplay(Display.DEFAULT_DISPLAY))
            createDisplayContext(display).createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
        } else {
            this
        }
        return DesktopPetWindow(
            context,
            context.getSystemService(WindowManager::class.java),
            onShortcut = ::dispatchPetAction,
            onPlacement = { position -> settings.update { it.copy(placement = position) } },
            onFailure = ::onWindowFailure,
        )
    }

    private fun dispatchPetAction(shortcut: PetAction) {
        val state = settings.state.value
        if (!Settings.canDrawOverlays(this) || !screenOn || keyguard.isKeyguardLocked || !state.enabled) {
            refresh()
            return
        }
        if (shortcut in state.shortcuts) launchPetAction(shortcut, state.target, withAppLanguage(language))
    }

    private fun onWindowFailure(exception: RuntimeException) {
        Logger.w("DesktopPet", "Could not display the desktop pet", exception)
        disableAndStop(StartState.FAILED)
    }

    private fun disableAndStop(nextState: StartState = StartState.IDLE) {
        releaseWindow()
        settings.update { it.copy(enabled = false) }
        serviceState.value = nextState
        stopSelf()
    }

    private fun releaseWindow() {
        window?.close()
        window = null
        if (foreground) stopForeground(STOP_FOREGROUND_REMOVE)
        if (foreground) serviceState.value = StartState.IDLE
        foreground = false
    }

    private fun notification(): Notification {
        val strings = withAppLanguage(language)
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, strings.getString(R.string.desktop_pet_title), NotificationManager.IMPORTANCE_LOW),
        )
        val stop = PendingIntent.getService(
            this,
            NOTIFICATION_ID,
            Intent(this, DesktopPetService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.mulin_icon_morning_dew_monochrome)
            .setContentTitle(strings.getString(R.string.desktop_pet_title))
            .setContentText(
                strings.getString(R.string.desktop_pet_notification, strings.getString(settings.state.value.appearance.nameRes)),
            )
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .addAction(0, strings.getString(R.string.desktop_pet_turn_off), stop)
            .build()
    }

    override fun onDestroy() {
        scope.cancel()
        handler.removeCallbacksAndMessages(null)
        appOps.stopWatchingMode(permissionListener)
        displays.unregisterDisplayListener(displayListener)
        unregisterReceiver(screenListener)
        releaseWindow()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?) = null

    internal enum class StartState { IDLE, STARTING, RUNNING, DEFERRED, FAILED }

    companion object {
        private const val CHANNEL = "desktop_pet"
        private const val NOTIFICATION_ID = 2702
        private const val ACTION_STOP = "io.zer0.muse.action.STOP_DESKTOP_PET"
        private const val ACTION_RESTORE = "io.zer0.muse.action.RESTORE_DESKTOP_PET"
        private val serviceState = MutableStateFlow(StartState.IDLE)
        internal val startState = serviceState.asStateFlow()

        internal fun enable(context: Context): Boolean {
            if (!Settings.canDrawOverlays(context)) return false
            DesktopPetSettings.get(context).update { it.copy(enabled = true) }
            return requestStart(context, restoring = false)
        }

        internal fun restoreIfEnabled(context: Context) {
            if (!DesktopPetSettings.get(context).state.value.enabled) return
            if (Settings.canDrawOverlays(context)) requestStart(context, restoring = true) else disable(context)
        }

        private fun requestStart(context: Context, restoring: Boolean): Boolean {
            when (val current = serviceState.value) {
                StartState.STARTING, StartState.RUNNING -> return true
                StartState.IDLE, StartState.DEFERRED, StartState.FAILED -> {
                    if (!serviceState.compareAndSet(current, StartState.STARTING)) return true
                }
            }
            val intent = Intent(context, DesktopPetService::class.java)
            if (restoring) intent.action = ACTION_RESTORE
            try {
                if (context.startForegroundService(intent) != null) return true
            } catch (exception: RuntimeException) {
                Logger.w("DesktopPet", "Could not start the desktop pet service", exception)
                if (restoring && temporarilyDenied(exception) && Settings.canDrawOverlays(context)) {
                    serviceState.compareAndSet(StartState.STARTING, StartState.DEFERRED)
                    return false
                }
            }
            if (serviceState.compareAndSet(StartState.STARTING, StartState.FAILED)) {
                DesktopPetSettings.get(context).update { it.copy(enabled = false) }
            }
            return false
        }

        private fun temporarilyDenied(error: RuntimeException): Boolean =
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && error is ForegroundServiceStartNotAllowedException

        internal fun disable(context: Context) {
            DesktopPetSettings.get(context).update { it.copy(enabled = false) }
            serviceState.value = StartState.IDLE
            context.stopService(Intent(context, DesktopPetService::class.java))
        }
    }
}
