package io.zer0.muse.live

import android.app.Activity
import android.app.KeyguardManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Base64
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.core.graphics.createBitmap
import io.zer0.common.Logger
import io.zer0.muse.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt

internal enum class LiveShareMode { ONCE, CONTINUOUS }
internal data class LiveShareState(
    val owner: String,
    val mode: LiveShareMode,
    val request: Long = 0L,
    val ready: Boolean = false,
    val failed: Boolean = false,
    val active: Boolean = false,
)

internal class LiveScreenFrames(private val clock: () -> Long) {
    private data class Frame(val jpeg: String, val time: Long)
    private var latest: Frame? = null
    private var nextRequest = 0L
    private val current = MutableStateFlow<LiveShareState?>(null)
    val state = current.asStateFlow()

    @Synchronized
    fun start(owner: String, mode: LiveShareMode): Long {
        latest = null
        val request = ++nextRequest
        current.value = LiveShareState(owner, mode, request)
        return request
    }

    @Synchronized
    fun started(owner: String, request: Long? = null) {
        val value = current.value ?: return
        if (value.owner == owner && (request == null || value.request == request)) current.value = value.copy(active = true)
    }

    @Synchronized
    fun continuing(owner: String): Boolean =
        current.value?.let { it.owner == owner && it.mode == LiveShareMode.CONTINUOUS && it.active && !it.failed } == true

    @Synchronized
    fun canCollect(owner: String, request: Long? = null): Boolean = current.value?.let {
        it.owner == owner && (request == null || it.request == request) && !it.failed &&
            (it.mode == LiveShareMode.CONTINUOUS || !it.ready)
    } == true

    @Synchronized
    fun offer(owner: String, jpeg: String, request: Long? = null) {
        val value = current.value ?: return
        if (!canCollect(owner, request)) return
        latest = Frame(jpeg, clock())
        current.value = value.copy(ready = true)
    }

    @Synchronized
    fun take(owner: String): String? {
        val value = current.value ?: return null
        if (value.owner != owner || value.failed) return null
        val frame = latest ?: return null
        if (value.mode == LiveShareMode.ONCE) clear(owner)
        return frame.jpeg.takeIf { clock() - frame.time in 0..FRAME_MAX_AGE_MS }
    }

    /** 屏幕变化、锁屏或用户停止时丢弃尚未取走的画面，避免解锁后仍交付旧帧。 */
    @Synchronized
    fun discardPending(owner: String, request: Long? = null) {
        val value = current.value ?: return
        if (value.owner != owner || (request != null && value.request != request)) return
        latest = null
    }

    @Synchronized
    fun clear(owner: String, failed: Boolean = false, request: Long? = null) {
        val value = current.value ?: return
        if (value.owner != owner || request != null && value.request != request) return
        latest = null
        current.value = if (failed) value.copy(ready = false, failed = true, active = false) else null
    }

    private companion object {
        const val FRAME_MAX_AGE_MS = 2_500L
    }
}

internal class LiveProjectionService : Service() {
    private val main = Handler(android.os.Looper.getMainLooper())
    private var worker: HandlerThread? = null
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var owner: String? = null
    private var request = 0L
    private var startId = 0
    private var callback: MediaProjection.Callback? = null
    private var capturedWidth = 0
    private var capturedHeight = 0

    private val screenOffReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != Intent.ACTION_SCREEN_OFF) return
            val current = owner ?: return
            frames.clear(current, request = request)
            stopSelf()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val requested = intent?.getStringExtra(EXTRA_OWNER)
        val request = intent?.getLongExtra(EXTRA_REQUEST, 0L) ?: 0L
        if (intent?.action == ACTION_STOP) {
            if (requested != null && requested == owner && request == this.request) {
                frames.clear(requested, request = request)
                stopSelf()
            } else if (owner == null) stopSelf(startId)
            return START_NOT_STICKY
        }
        val consent = intent?.let { IntentCompat.getParcelableExtra(it, EXTRA_RESULT, Intent::class.java) }
        if (requested == null || consent == null || !frames.canCollect(requested, request)) {
            // A cancelled request can still have started the foreground service.
            if (owner == null) stopSelf(startId)
            return START_NOT_STICKY
        }
        release()
        owner = requested
        this.request = request
        this.startId = startId
        try {
            check(liveScreenUnlocked(this))
            startNotification(requested, request)
            ContextCompat.registerReceiver(
                this,
                screenOffReceiver,
                android.content.IntentFilter(Intent.ACTION_SCREEN_OFF),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            val manager = checkNotNull(getSystemService(MediaProjectionManager::class.java))
            val active = checkNotNull(manager.getMediaProjection(Activity.RESULT_OK, consent))
            projection = active
            val permissions = object : MediaProjection.Callback() {
                override fun onStop() {
                    if (owner == requested && this@LiveProjectionService.request == request) {
                        frames.clear(requested, request = request)
                        stopSelf()
                    }
                }

                override fun onCapturedContentResize(width: Int, height: Int) {
                    if (owner == requested && this@LiveProjectionService.request == request &&
                        (width != capturedWidth || height != capturedHeight)
                    ) {
                        frames.discardPending(requested, request)
                        try {
                            resize(requested, width, height)
                        } catch (error: Exception) {
                            failed(requested, error)
                        }
                    }
                }
            }
            callback = permissions
            active.registerCallback(permissions, main)
            worker = HandlerThread("MuseLiveProjection").apply { start() }
            val metrics = resources.displayMetrics
            capturedWidth = metrics.widthPixels
            capturedHeight = metrics.heightPixels
            val sink = newReader(requested, capturedWidth, capturedHeight)
            reader = sink
            display = active.createVirtualDisplay(
                "Mulin Live", sink.width, sink.height, metrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, sink.surface, null, null,
            )
            check(display != null)
            frames.started(requested, request)
            val thisRequest = this.startId
            main.postDelayed({
                val value = frames.state.value
                if (owner == requested && this.startId == thisRequest && value?.owner == requested && !value.ready) {
                    failed(requested, IllegalStateException("screen capture timed out"))
                }
            }, 8_000L)
        } catch (error: Exception) {
            failed(requested, error)
        }
        return START_NOT_STICKY
    }

    private fun resize(requested: String, width: Int, height: Int) {
        val active = display ?: return
        val replacement = newReader(requested, width, height)
        try {
            active.setSurface(null)
            active.resize(replacement.width, replacement.height, resources.displayMetrics.densityDpi)
            active.setSurface(replacement.surface)
        } catch (error: Exception) {
            replacement.close()
            throw error
        }
        reader?.close()
        reader = replacement
        capturedWidth = width
        capturedHeight = height
    }

    private fun newReader(requested: String, sourceWidth: Int, sourceHeight: Int): ImageReader {
        val scale = minOf(1f, MAX_EDGE.toFloat() / maxOf(sourceWidth, sourceHeight).coerceAtLeast(1))
        val width = (sourceWidth * scale).roundToInt().coerceAtLeast(1)
        val height = (sourceHeight * scale).roundToInt().coerceAtLeast(1)
        val handler = Handler(checkNotNull(worker).looper)
        val requestId = startId
        val captureRequest = request
        var lastFrame = Long.MIN_VALUE
        return ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2).apply {
            setOnImageAvailableListener({ source ->
                try {
                    source.acquireLatestImage()?.use { image ->
                        val now = SystemClock.elapsedRealtime()
                        if (!frames.canCollect(requested, captureRequest) ||
                            (lastFrame != Long.MIN_VALUE && now - lastFrame < 650)
                        ) {
                            return@use
                        }
                        if (!liveScreenUnlocked(this@LiveProjectionService)) {
                            frames.discardPending(requested, captureRequest)
                            return@use
                        }
                        lastFrame = now
                        val plane = image.planes.first()
                        val stride = plane.rowStride / plane.pixelStride
                        val bitmap = createBitmap(stride, image.height)
                        try {
                            bitmap.copyPixelsFromBuffer(plane.buffer)
                            val visible = Bitmap.createBitmap(bitmap, 0, 0, image.width, image.height)
                            try {
                                val encoded = ByteArrayOutputStream()
                                if (visible.compress(Bitmap.CompressFormat.JPEG, 72, encoded) && encoded.size() <= MAX_JPEG) {
                                    frames.offer(requested, Base64.encodeToString(encoded.toByteArray(), Base64.NO_WRAP), captureRequest)
                                }
                            } finally {
                                if (visible !== bitmap) visible.recycle()
                            }
                        } finally {
                            bitmap.recycle()
                        }
                    }
                } catch (error: Exception) {
                    main.post { if (owner == requested && startId == requestId && reader === source) failed(requested, error) }
                }
            }, handler)
        }
    }

    private fun failed(requested: String, error: Exception) {
        Logger.w("MuseLive", "Live screen capture failed (${error.javaClass.simpleName})")
        frames.clear(requested, failed = true, request = request)
        stopSelf()
    }

    private fun startNotification(requested: String, request: Long) {
        val title = getString(R.string.live_sharing)
        val device = android.os.Build.MODEL.orEmpty().ifBlank { "Android" }
        getSystemService(NotificationManager::class.java)?.createNotificationChannel(
            NotificationChannel(CHANNEL, title, NotificationManager.IMPORTANCE_LOW),
        )
        val stop = Intent(this, LiveProjectionService::class.java).setAction(ACTION_STOP)
            .putExtra(EXTRA_OWNER, requested).putExtra(EXTRA_REQUEST, request)
            .setData(android.net.Uri.fromParts("mulin-screen", "$requested-$request", null))
        val stopPending = PendingIntent.getService(
            this,
            requested.hashCode(),
            stop,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle(title)
            .setContentText(getString(R.string.live_sharing_device, device))
            .setOngoing(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, getString(R.string.live_share_stop), stopPending)
            .build()
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION else 0
        ServiceCompat.startForeground(this, NOTIFICATION, notification, type)
    }

    private fun release() {
        runCatching { unregisterReceiver(screenOffReceiver) }
        display?.release()
        display = null
        reader?.close()
        reader = null
        val active = projection
        val registered = callback
        if (active != null && registered != null) active.unregisterCallback(registered)
        callback = null
        projection = null
        active?.stop()
        worker?.quitSafely()
        worker = null
    }

    override fun onDestroy() {
        val prior = owner
        owner = null
        if (prior != null && frames.state.value?.failed != true) frames.clear(prior, request = request)
        release()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "muse_live_screen_share"
        private const val NOTIFICATION = 0x4d4c01
        private const val MAX_EDGE = 896
        private const val MAX_JPEG = 160_000
        private const val ACTION_START = "io.zer0.muse.live.START_SCREEN"
        private const val ACTION_STOP = "io.zer0.muse.live.STOP_SCREEN"
        private const val EXTRA_OWNER = "owner"
        private const val EXTRA_REQUEST = "request"
        private const val EXTRA_RESULT = "consent"
        val frames = LiveScreenFrames(SystemClock::elapsedRealtime)

        fun start(context: Context, owner: String, mode: LiveShareMode, result: Intent) {
            val request = frames.start(owner, mode)
            val intent = Intent(context, LiveProjectionService::class.java)
                .setAction(ACTION_START).putExtra(EXTRA_OWNER, owner).putExtra(EXTRA_REQUEST, request).putExtra(EXTRA_RESULT, result)
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (error: Exception) {
                frames.clear(owner, failed = true, request = request)
                Logger.w("MuseLive", "Could not start Live screen sharing (${error.javaClass.simpleName})")
            }
        }

        fun stop(context: Context, owner: String) {
            val state = frames.state.value ?: return
            if (state.owner != owner) return
            frames.clear(owner)
            context.stopService(Intent(context, LiveProjectionService::class.java))
        }

        fun frameForTurn(context: Context, owner: String): String? {
            if (!liveScreenUnlocked(context)) {
                frames.discardPending(owner)
                return null
            }
            val state = frames.state.value
            if (state?.owner != owner) return null
            val frame = frames.take(owner)
            if (state.mode == LiveShareMode.ONCE && state.ready) {
                context.stopService(Intent(context, LiveProjectionService::class.java))
            }
            return frame
        }
    }
}

internal fun liveScreenUnlocked(context: Context): Boolean = context.getSystemService(PowerManager::class.java)?.isInteractive == true &&
    context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == false
