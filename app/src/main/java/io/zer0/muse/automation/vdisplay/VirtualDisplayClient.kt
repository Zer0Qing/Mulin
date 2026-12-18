package io.zer0.muse.automation.vdisplay

import android.content.Context
import io.zer0.common.Logger
import io.zer0.muse.automation.core.DeviceDispatchDenied
import io.zer0.muse.automation.core.beforeDeviceAutomationAction
import io.zer0.muse.automation.core.checkDeviceAutomationDispatch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * v2.2.1 虚拟屏:面向调用方(工具/Agent)的便捷客户端。
 *
 * 负责:ensure 服务端+虚拟屏、单帧截图、在虚拟屏里打开应用、销毁。
 * 输入注入不在本类(用 `input -d <displayId>` 走既有 shell 执行器)。
 */
class VirtualDisplayClient(
    private val context: Context,
    private val manager: VirtualDisplayServerManager,
) {
    data class DisplayHandle(val displayId: Int, val width: Int, val height: Int, val dpi: Int = DEFAULT_DPI)

    /**
     * 一帧截图的结果。
     *
     * 旧接口把「屏没了」「还没新帧」「服务不可用」都压成 null，模型只能得到一句
     * “虚拟屏未创建或服务端未就绪”，无法判断该重建屏、等应用刷新还是检查权限。
     */
    sealed interface ScreenshotResult {
        data class Success(
            val bytes: ByteArray,
            val fromCache: Boolean,
            val ageMs: Long,
            val timestampNanos: Long = 0L,
            val physicalWidth: Int = 0,
            val physicalHeight: Int = 0,
            val logicalWidth: Int = 0,
            val logicalHeight: Int = 0,
            val encodedWidth: Int = 0,
            val encodedHeight: Int = 0,
        ) : ScreenshotResult
        data object DisplayGone : ScreenshotResult
        data object NoFreshFrame : ScreenshotResult
        data object ServiceUnavailable : ScreenshotResult
    }

    private val dedicatedGenerations = ConcurrentHashMap<Int, String>()

    @Volatile
    private var compatibilityWidth: Int = DEFAULT_WIDTH

    @Volatile
    private var compatibilityHeight: Int = DEFAULT_HEIGHT

    @Volatile
    private var compatibilityDpi: Int = DEFAULT_DPI

    /**
     * 虚拟屏通道是否可用（"ready(Shizuku)" / "ready(Root)" / 不可用原因）。
     *
     * 给「权限状态」类工具用：模型在选 virtual_* 之前就能知道能不能用，
     * 而不是先试一次、失败再换方案（每次失败都烧一轮）。
     */
    suspend fun availability(): String = manager.channelState()

    /** 确保服务端 + 虚拟屏就绪(同尺寸复用);失败携带可读原因。 */
    suspend fun ensureDisplay(width: Int = DEFAULT_WIDTH, height: Int = DEFAULT_HEIGHT, dpi: Int = DEFAULT_DPI): Result<DisplayHandle> =
        withContext(Dispatchers.IO) {
            val started =
                try {
                    manager.ensureStarted()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (denied: DeviceDispatchDenied) {
                    throw denied
                } catch (error: Exception) {
                    return@withContext Result.failure(error)
                }
            val proxy = started.getOrElse { return@withContext Result.failure(it) }
            beforeDeviceAutomationAction()
            val id =
                try {
                    proxy.ensureDisplay(width, height, dpi)
                } catch (e: Exception) {
                    -1
                }
            if (id < 0) {
                return@withContext Result.failure(
                    IllegalStateException("虚拟屏创建失败(详见 /data/local/tmp/muse-vd-server.log)"),
                )
            }
            compatibilityWidth = width
            compatibilityHeight = height
            compatibilityDpi = dpi
            manager.lastDisplayId = id
            Result.success(DisplayHandle(id, width, height, dpi))
        }

    /** Recreate or reuse the process-wide compatibility display after a service restart. */
    suspend fun ensureCompatibilityDisplay(): Result<DisplayHandle> =
        ensureDisplay(compatibilityWidth, compatibilityHeight, compatibilityDpi)

    /** 创建本次调用独占的虚拟屏，不复用 `ensureDisplay` 的兼容屏；调用方负责 finally 销毁。 */
    suspend fun createDisplay(width: Int = DEFAULT_WIDTH, height: Int = DEFAULT_HEIGHT, dpi: Int = DEFAULT_DPI): Result<DisplayHandle> =
        withContext(Dispatchers.IO) {
            val proxy = manager.ensureStarted().getOrElse { return@withContext Result.failure(it) }
            val generation = manager.currentGeneration(proxy)
            beforeDeviceAutomationAction()
            val id = try {
                // Once the remote side effect starts, do not let cancellation hide the allocated displayId.
                withContext(NonCancellable) { proxy.createDisplay(width, height, dpi) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                -1
            }
            if (id < 0) {
                return@withContext Result.failure(
                    IllegalStateException("独立虚拟屏创建失败(服务端容量已满或详见 /data/local/tmp/muse-vd-server.log)"),
                )
            }
            try {
                currentCoroutineContext().ensureActive()
            } catch (cancelled: CancellationException) {
                withContext(NonCancellable) { runCatching { proxy.destroyDisplay(id) } }
                throw cancelled
            }
            if (generation != null) dedicatedGenerations[id] = generation
            Result.success(DisplayHandle(id, width, height, dpi))
        }

    /** 帧年龄无法确认时返回失败，由上层暂停输入。 */
    suspend fun capture(displayId: Int = manager.lastDisplayId): ScreenshotResult = withContext(Dispatchers.IO) {
        val id = if (displayId >= 0) displayId else manager.lastDisplayId
        if (id < 0) return@withContext ScreenshotResult.DisplayGone
        val handoff = VirtualDisplayHandoffRegistry.entry(id)
        val proxy = if (handoff == null) {
            manager.ensureStarted().getOrNull()
        } else {
            if (handoff.pendingRelease || handoff.isExpired(System.currentTimeMillis())) {
                return@withContext ScreenshotResult.DisplayGone
            }
            matchingHandoffService(handoff)
        } ?: return@withContext ScreenshotResult.ServiceUnavailable
        checkDeviceAutomationDispatch()
        try {
            val frame = proxy.requestScreenshotFrame(id)
                ?: return@withContext ScreenshotResult.NoFreshFrame
            val ageNanos = System.nanoTime() - frame.timestampNanos
            val age = TimeUnit.NANOSECONDS.toMillis(ageNanos)
            if ((frame.jpeg == null || frame.jpeg.isEmpty()) || frame.timestampNanos <= 0L ||
                ageNanos < 0L || age > MAX_CACHE_AGE_MS ||
                minOf(
                    frame.physicalWidth, frame.physicalHeight, frame.logicalWidth, frame.logicalHeight,
                    frame.encodedWidth, frame.encodedHeight,
                ) <= 0
            ) {
                ScreenshotResult.NoFreshFrame
            } else {
                ScreenshotResult.Success(
                    frame.jpeg, frame.fromCache, age, frame.timestampNanos,
                    frame.physicalWidth, frame.physicalHeight, frame.logicalWidth, frame.logicalHeight,
                    frame.encodedWidth, frame.encodedHeight,
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            when {
                error.message?.contains("display not found", ignoreCase = true) == true -> {
                    clearCachedDisplayIf(id)
                    if (handoff != null && VirtualDisplayHandoffRegistry.entry(id) == handoff) {
                        VirtualDisplayHandoffRegistry.release(id)?.let(VirtualDisplayHandoffRegistry::confirmReleased)
                    }
                    ScreenshotResult.DisplayGone
                }
                error.message?.contains("no fresh frame", ignoreCase = true) == true -> ScreenshotResult.NoFreshFrame
                else -> {
                    Logger.w(TAG, "读取虚拟屏画面失败: displayId=$id", error)
                    ScreenshotResult.ServiceUnavailable
                }
            }
        }
    }

    /** 预览兼容屏丢失后可单次重建；专用屏留给持有者处理。 */
    suspend fun screenshot(displayId: Int = manager.lastDisplayId): ByteArray? {
        val compatibilityRequest = displayId >= 0 && displayId == manager.lastDisplayId
        val frame = capture(displayId)
        if (frame is ScreenshotResult.Success) return frame.bytes
        if (!compatibilityRequest || frame != ScreenshotResult.DisplayGone) return null
        val refreshed = ensureCompatibilityDisplay().getOrNull() ?: return null
        return (capture(refreshed.displayId) as? ScreenshotResult.Success)?.bytes
    }

    /** 在虚拟屏里打开应用:兼容屏失效时自动刷新一次 display。 */
    suspend fun openApp(packageName: String, displayId: Int = manager.lastDisplayId): Boolean = withContext(Dispatchers.IO) {
        if (!PACKAGE_REGEX.matches(packageName) || displayId < 0) return@withContext false
        val compatibilityRequest = displayId == manager.lastDisplayId
        val proxy = manager.existingLiveProxy()
        if (proxy != null) {
            beforeDeviceAutomationAction()
            try {
                return@withContext proxy.launchApp(packageName, displayId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                Logger.w(TAG, "启动虚拟屏应用失败: displayId=$displayId", e)
                clearCachedDisplayIf(displayId)
                if (!compatibilityRequest || e.message?.contains("display not found") != true) {
                    return@withContext false
                }
            }
        }

        if (compatibilityRequest) {
            val refreshed = ensureCompatibilityDisplay().getOrNull() ?: return@withContext false
            val refreshedProxy = manager.ensureStarted().getOrNull()
            if (refreshedProxy != null) {
                beforeDeviceAutomationAction()
                try {
                    return@withContext refreshedProxy.launchApp(packageName, refreshed.displayId)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    clearCachedDisplayIf(refreshed.displayId)
                    return@withContext false
                }
            }
        }
        false
    }

    internal suspend fun offerHandoff(displayId: Int, packageName: String): Boolean = withContext(Dispatchers.IO) {
        val generation = dedicatedGenerations[displayId] ?: return@withContext false
        val live = manager.liveService()?.takeIf { it.generation == generation } ?: return@withContext false
        val ttl = VirtualDisplayHandoffRegistry.DEFAULT_TTL_MS
        try {
            if (!live.proxy.keepForHandoff(displayId, ttl)) return@withContext false
            VirtualDisplayHandoffRegistry.offer(displayId, packageName, System.currentTimeMillis(), ttl, generation)
            dedicatedGenerations.remove(displayId, generation)
            true
        } catch (e: Exception) {
            Logger.w(TAG, "虚拟屏交接失败: displayId=$displayId", e)
            false
        }
    }

    internal fun canControl(displayId: Int): Boolean {
        val handoff = VirtualDisplayHandoffRegistry.entry(displayId)
            ?: return manager.existingLiveProxy() != null
        return !handoff.pendingRelease && !handoff.isExpired(System.currentTimeMillis()) &&
            matchingHandoffService(handoff) != null
    }

    private fun matchingHandoffService(entry: VirtualDisplayHandoffRegistry.Handoff) =
        manager.liveService()?.takeIf { it.generation == entry.generation }?.proxy

    internal suspend fun destroyHandoff(entry: VirtualDisplayHandoffRegistry.Handoff): Boolean = withContext(Dispatchers.IO) {
        if (VirtualDisplayHandoffRegistry.entry(entry.displayId) != entry) return@withContext false
        if (manager.isKnownDead(entry.generation)) return@withContext true
        val proxy = matchingHandoffService(entry) ?: return@withContext false
        destroyRemote(proxy, entry.displayId)
    }

    suspend fun destroy(displayId: Int = manager.lastDisplayId): Boolean = withContext(Dispatchers.IO) {
        val handoff = VirtualDisplayHandoffRegistry.entry(displayId)
        if (handoff != null) {
            val pending = if (handoff.pendingRelease) {
                handoff
            } else {
                VirtualDisplayHandoffRegistry.release(displayId)
                    ?: return@withContext false
            }
            val released = destroyHandoff(pending)
            if (released) VirtualDisplayHandoffRegistry.confirmReleased(pending)
            return@withContext released
        }
        val proxy = manager.existingLiveProxy() ?: run {
            clearCachedDisplayIf(displayId)
            return@withContext false
        }
        val generation = dedicatedGenerations[displayId]
        if (generation != null && manager.currentGeneration(proxy) != generation) return@withContext false
        val released = destroyRemote(proxy, displayId)
        if (released && generation != null) dedicatedGenerations.remove(displayId, generation)
        released
    }

    private fun destroyRemote(proxy: io.zer0.muse.vdproto.IVirtualDisplayService, displayId: Int): Boolean {
        return try {
            proxy.destroyDisplay(displayId)
            clearCachedDisplayIf(displayId)
            true
        } catch (e: Exception) {
            Logger.w(TAG, "虚拟屏释放待重试: displayId=$displayId", e)
            false
        }
    }

    private fun clearCachedDisplayIf(displayId: Int) {
        if (displayId >= 0 && displayId == manager.lastDisplayId) {
            manager.lastDisplayId = -1
        }
    }

    companion object {
        private const val TAG = "VirtualDisplayClient"
        private const val DEFAULT_WIDTH = 720
        private const val DEFAULT_HEIGHT = 1280
        private const val DEFAULT_DPI = 320

        /** 与服务端 MAX_CACHED_FRAME_AGE_MS 同口径；客户端再校验一次，防止旧服务端无限回缓存。 */
        private const val MAX_CACHE_AGE_MS = 3_000L

        private val PACKAGE_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9_.]*$")
    }
}
