package io.zer0.muse.tools.system

import io.zer0.common.VerificationPrivacy
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import io.zer0.common.Logger
import io.zer0.muse.accessibility.IAccessibilityProvider
import io.zer0.muse.automation.core.beforeDeviceAutomationAction
import io.zer0.muse.automation.core.checkDeviceAutomationDispatch
import io.zer0.muse.automation.executors.MuseAccessibilityService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/**
 * P3-3: 无障碍服务客户端 — 双路绑定(独立 Provider 优先,应用内服务兜底)。
 *
 * v2.2.1 起无障碍服务支持两种承载方式:
 *  1. **独立 Provider APK**(io.zer0.muse.a11y,签名级 AIDL 桥):
 *     - 无障碍服务组件脱离主应用生命周期,主应用更新/重装不打断授权;
 *     - 通过 bindService 绑定其 [A11yBridgeService] 获取 [IAccessibilityProvider] 代理;
 *  2. **应用内服务**(MuseAccessibilityService,静态实例):
 *     - 旧版授权路径,未安装 Provider 时兜底;已授权用户无感继续使用。
 *
 * 调用路由([withProvider]):Provider 代理可用且已授权 → 走跨进程 AIDL;
 * 否则回落到应用内静态实例。远程写请求失去回包时由工具提示重新读屏。
 *
 * 职责:
 *  1. 检查无障碍服务是否已在系统设置中启用([isEnabled],涵盖两份授权记录)
 *  2. 暴露 UI 操作 API(getPageInfo/click/swipe/setText/screenshot 等)
 *  3. 引导用户前往 [openAccessibilitySettings] 启用服务
 *
 * 调用前提:
 *  - 用户必须在「设置 → 无障碍」中授权启用对应服务(独立 Provider 或应用内服务)
 *  - 未授权或服务未运行时,所有 UI 操作返回安全默认值
 */
class AccessibilityClient(context: Context) {
    private val context = context.applicationContext

    companion object {
        private const val TAG = "AccessibilityClient"
        private const val VOLUME_ABORT_VERSION = 2

        /** 主 App 清单中注册的稳定服务类名,用于匹配系统授权记录。 */
        val SERVICE_CLASS_NAME: String = MuseAccessibilityService::class.java.name

        /** v2.2.1: 无障碍独立 Provider 的包名(发布/安装检测与包可见性共用)。 */
        const val PROVIDER_PACKAGE = "io.zer0.muse.a11y"

        /** v2.2.1: 独立 Provider 的 AIDL 桥接服务组件(签名级权限护栏)。 */
        const val PROVIDER_BRIDGE_CLASS = "io.zer0.muse.a11y.A11yBridgeService"

        /** v2.2.1: 独立 Provider 的无障碍服务组件(用于系统授权记录匹配)。 */
        const val PROVIDER_SERVICE_CLASS = "io.zer0.muse.a11y.A11yProviderAccessibilityService"

        /**
         * 判断系统返回的服务信息是否是目标无障碍服务。
         * 部分 ROM 会把类名返回成相对名或不带包名前缀的短名,这里统一展开。
         */
        internal fun matchesServiceInfo(
            serviceInfo: ServiceInfo?,
            appPackageName: String,
            expectedClassName: String = SERVICE_CLASS_NAME,
        ): Boolean {
            if (serviceInfo == null || serviceInfo.packageName != appPackageName) return false
            return normalizeClassName(appPackageName, serviceInfo.name) ==
                normalizeClassName(appPackageName, expectedClassName)
        }

        /**
         * 兼容读取 Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES 的结果。
         * 使用纯字符串解析,不依赖 OEM 对 AccessibilityManager 列表实现的一致性。
         */
        internal fun containsEnabledService(
            rawValue: String?,
            appPackageName: String,
            expectedClassName: String = SERVICE_CLASS_NAME,
        ): Boolean {
            val expected = normalizeClassName(appPackageName, expectedClassName)
            return rawValue.orEmpty().split(':').any { raw ->
                val value = raw.trim()
                val separator = value.indexOf('/')
                if (separator <= 0 || separator == value.lastIndex) return@any false
                val packageName = value.substring(0, separator)
                val className = normalizeClassName(packageName, value.substring(separator + 1))
                packageName == appPackageName && className == expected
            }
        }

        private fun normalizeClassName(packageName: String, rawClassName: String?): String {
            val className = rawClassName?.trim().orEmpty()
            return when {
                className.isBlank() -> ""
                className.startsWith('.') -> packageName + className
                '.' !in className -> "$packageName.$className"
                else -> className
            }
        }
    }

    // ── 独立 Provider 绑定(v2.2.1) ────────────────────────────────────────────

    private val lock = Any()
    private val handler = Handler(Looper.getMainLooper())

    @Volatile private var connection: ProviderConnection? = null

    @Volatile private var providerProxy: IAccessibilityProvider? = null

    private inner class ProviderConnection(val mayRetry: Boolean) : ServiceConnection {
        var binder: IBinder? = null
        var death: IBinder.DeathRecipient? = null

        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            synchronized(lock) {
                if (connection !== this) return
                if (service == null) {
                    replaceConnection(this, retry = false)
                    return
                }
                unlink()
                val recipient = object : IBinder.DeathRecipient {
                    override fun binderDied() {
                        synchronized(lock) {
                            if (binder === service && death === this) {
                                replaceConnection(this@ProviderConnection, retry = true)
                            }
                        }
                    }
                }
                try {
                    service.linkToDeath(recipient, 0)
                    binder = service
                    death = recipient
                    providerProxy = IAccessibilityProvider.Stub.asInterface(service)
                } catch (e: RemoteException) {
                    Logger.w(TAG, "Provider disconnected during binding", e)
                    replaceConnection(this, retry = true)
                }
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) = replaceConnection(this, retry = true)
        override fun onBindingDied(name: ComponentName?) = replaceConnection(this, retry = true)
        override fun onNullBinding(name: ComponentName?) = replaceConnection(this, retry = false)

        fun unlink() {
            death?.let { recipient ->
                runCatching { binder?.unlinkToDeath(recipient, 0) }
                    .onFailure { Logger.w(TAG, "Provider death listener already released", it) }
            }
            binder = null
            death = null
        }
    }

    fun isProviderInstalled(): Boolean = runCatching {
        @Suppress("DEPRECATION")
        context.packageManager.getPackageInfo(PROVIDER_PACKAGE, 0)
    }.isSuccess

    private fun ensureProviderBound(mayRetry: Boolean = true) {
        synchronized(lock) {
            if (connection != null || !isProviderInstalled()) return
            val candidate = ProviderConnection(mayRetry)
            val intent = Intent().setClassName(PROVIDER_PACKAGE, PROVIDER_BRIDGE_CLASS)
            connection = candidate
            try {
                if (!context.bindService(intent, candidate, Context.BIND_AUTO_CREATE)) {
                    replaceConnection(candidate, retry = false)
                }
            } catch (e: SecurityException) {
                Logger.w(TAG, "Provider binding was rejected", e)
                replaceConnection(candidate, retry = false)
            }
        }
    }

    private fun replaceConnection(expected: ProviderConnection, retry: Boolean) {
        synchronized(lock) {
            if (connection !== expected) return
            connection = null
            providerProxy = null
            expected.unlink()
            try {
                context.unbindService(expected)
            } catch (e: IllegalArgumentException) {
                Logger.w(TAG, "Provider binding already released", e)
            }
            if (retry && expected.mayRetry) {
                handler.post { ensureProviderBound(mayRetry = false) }
            }
        }
    }

    internal enum class ConnectionState { READY, CONNECTING, UNAVAILABLE, DISABLED }

    private fun providerEnabled(): Boolean = isServiceEnabledInSystem(PROVIDER_PACKAGE, PROVIDER_SERVICE_CLASS)

    private suspend fun awaitProvider(): IAccessibilityProvider? {
        ensureProviderBound()
        providerProxy?.let { return it }
        if (connection == null || !providerEnabled()) return null
        return withTimeoutOrNull(1_500L) {
            while (connection != null && providerProxy == null) delay(25)
            providerProxy
        }
    }

    @Suppress("DEPRECATION")
    internal fun providerNeedsAbortUpdate(): Boolean =
        context.packageManager.getPackageInfo(PROVIDER_PACKAGE, 0).versionCode < VOLUME_ABORT_VERSION

    internal sealed interface AbortRegistration {
        data object Disabled : AbortRegistration
        data object Outdated : AbortRegistration
        data object Unavailable : AbortRegistration
        class Active(val handle: AutoCloseable) : AbortRegistration
    }

    internal suspend fun registerVolumeAbort(stop: () -> Boolean): AbortRegistration {
        if (!providerEnabled()) return AbortRegistration.Disabled
        // 旧组件不认识新增事务，不能把一次无异常的空响应当成已经注册。
        if (providerNeedsAbortUpdate()) return AbortRegistration.Outdated
        val remote = enabledRemote(awaitProvider()) ?: return AbortRegistration.Unavailable
        val callback = object : io.zer0.muse.accessibility.IVolumeAbort.Stub() {
            override fun stopIfActive(): Boolean = stop()
        }
        if (!remote.setVolumeAbort(callback, true)) return AbortRegistration.Unavailable
        return AbortRegistration.Active(AutoCloseable { remote.setVolumeAbort(callback, false) })
    }

    internal suspend fun connectionState(): ConnectionState = withContext(Dispatchers.IO) {
        if (enabledRemote(awaitProvider()) != null || MuseAccessibilityService.instance != null) {
            return@withContext ConnectionState.READY
        }
        when {
            connection != null && providerProxy == null && providerEnabled() -> ConnectionState.CONNECTING
            providerEnabled() || isEnabled() -> ConnectionState.UNAVAILABLE
            else -> ConnectionState.DISABLED
        }
    }

    private fun enabledRemote(proxy: IAccessibilityProvider?): IAccessibilityProvider? {
        proxy ?: return null
        return try {
            proxy.takeIf { it.isAccessibilityServiceEnabled }
        } catch (e: RemoteException) {
            invalidateProxy(proxy)
            Logger.w(TAG, "Provider status request failed", e)
            null
        }
    }

    private fun invalidateProxy(proxy: IAccessibilityProvider) = synchronized(lock) {
        if (providerProxy === proxy) connection?.let { replaceConnection(it, retry = true) }
    }

    // ── 状态查询 ──────────────────────────────────────────────────────────────

    /**
     * 无障碍服务是否已在系统设置中启用。
     *
     * 只认**应用内服务**（[SERVICE_CLASS_NAME]）：自动化运行时（AutomationManager/Executor）
     * 实际用的是 `MuseAccessibilityService.instance`，独立 Provider 并未接进执行器。
     * 旧实现把"仅 Provider 已开"也算 granted，导致向导显示绿、自动化却全失败（两个真源打架）。
     * 按产品决策 B：状态只显示运行时真能用的——仅开 Provider 时这里返回 false，
     * 向导据此引导用户去开启应用内无障碍，不再给出误导性的"已授权"。
     */
    fun isEnabled(): Boolean = isServiceEnabledInSystem(context.packageName, SERVICE_CLASS_NAME)

    private fun isServiceEnabledInSystem(packageName: String, className: String): Boolean {
        val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
        val managerResult =
            runCatching {
                am?.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                    ?.any { info ->
                        matchesServiceInfo(info.resolveInfo?.serviceInfo, packageName, className)
                    } == true
            }.onFailure {
                // 部分定制 ROM 对无障碍服务列表访问会抛异常,继续走 Secure 设置回退。
                Logger.w(TAG, "读取系统无障碍服务列表失败: ${it.message}")
            }.getOrDefault(false)
        if (managerResult) return true

        val rawEnabledServices =
            runCatching {
                Settings.Secure.getString(
                    context.contentResolver,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                )
            }.onFailure {
                Logger.w(TAG, "读取已启用无障碍服务设置失败: ${it.message}")
            }.getOrNull()
        return containsEnabledService(rawEnabledServices, packageName, className)
    }

    fun isConnected(): Boolean {
        ensureProviderBound()
        return enabledRemote(providerProxy) != null || MuseAccessibilityService.instance != null
    }

    suspend fun getPageInfo(): String = withProvider("", screenObservation = true) { it.getUiHierarchy() }

    suspend fun click(x: Int, y: Int): Boolean = withProvider(false, mutation = true) { it.performClick(x, y) }

    suspend fun longPress(x: Int, y: Int): Boolean = withProvider(false, mutation = true) { it.performLongPress(x, y) }

    suspend fun globalAction(actionId: Int): Boolean = withProvider(false, mutation = true) { it.execGlobalAction(actionId) }

    suspend fun swipe(startX: Int, startY: Int, endX: Int, endY: Int, duration: Long): Boolean =
        withProvider(false, mutation = true) { it.performSwipe(startX, startY, endX, endY, duration) }

    suspend fun findFocusedNodeId(): String = withProvider("") { it.findFocusedNodeId() }

    suspend fun setText(nodeId: String, text: String): Boolean = withProvider(false, mutation = true) { it.setTextOnNode(nodeId, text) }

    suspend fun screenshot(path: String, format: String = "PNG"): Boolean =
        withProvider(false, screenObservation = true) { it.takeScreenshot(path, format) }

    suspend fun canTakeScreenshot(): Boolean = withProvider(false) { it.canTakeScreenshot() }

    suspend fun currentActivityName(): String = withProvider("") { it.getCurrentActivityName() }

    internal class OperationUnconfirmed(cause: Exception) : IllegalStateException(cause)

    private suspend fun <T> withProvider(
        defaultOnError: T,
        mutation: Boolean = false,
        screenObservation: Boolean = false,
        block: (A11yOps) -> T,
    ): T = withContext(Dispatchers.IO) {
        val proxy = enabledRemote(awaitProvider())
        if (VerificationPrivacy.active) return@withContext defaultOnError
        if (mutation) beforeDeviceAutomationAction()
        if (screenObservation) checkDeviceAutomationDispatch()
        routeAccessibilityRequest(
            mutation = mutation,
            remote = proxy?.let { { block(RemoteOps(it)) } },
            onRemoteFailure = {
                if (it is android.os.DeadObjectException && proxy != null) invalidateProxy(proxy)
                Logger.w(TAG, "Provider request failed: ${it.javaClass.simpleName}")
            },
            local = {
                val service = MuseAccessibilityService.instance
                if (service == null) {
                    defaultOnError
                } else {
                    localAccessibilityResult(defaultOnError) { block(LocalOps(service)) }
                }
            },
        )
    }

    /** 内部操作面 — 屏蔽「独立 Provider(AIDL 代理)」与「应用内服务(静态实例)」差异。 */
    internal interface A11yOps {
        fun isAccessibilityServiceEnabled(): Boolean

        fun getCurrentActivityName(): String

        fun getUiHierarchy(): String

        fun performClick(x: Int, y: Int): Boolean

        fun performLongPress(x: Int, y: Int): Boolean

        fun execGlobalAction(actionId: Int): Boolean

        fun performSwipe(startX: Int, startY: Int, endX: Int, endY: Int, duration: Long): Boolean

        fun findFocusedNodeId(): String

        fun setTextOnNode(nodeId: String, text: String): Boolean

        fun canTakeScreenshot(): Boolean

        fun takeScreenshot(path: String, format: String): Boolean
    }

    /** 应用内服务实现(同进程静态实例)。 */
    private class LocalOps(private val service: MuseAccessibilityService) : A11yOps {
        override fun isAccessibilityServiceEnabled(): Boolean = service.isAccessibilityServiceEnabled()

        override fun getCurrentActivityName(): String = service.getCurrentActivityName()

        override fun getUiHierarchy(): String = service.getUiHierarchy()

        override fun performClick(x: Int, y: Int): Boolean = service.performClick(x, y)

        override fun performLongPress(x: Int, y: Int): Boolean = service.performLongPress(x, y)

        override fun execGlobalAction(actionId: Int): Boolean = service.execGlobalAction(actionId)

        override fun performSwipe(startX: Int, startY: Int, endX: Int, endY: Int, duration: Long): Boolean =
            service.performSwipe(startX, startY, endX, endY, duration)

        override fun findFocusedNodeId(): String = service.findFocusedNodeId()

        override fun setTextOnNode(nodeId: String, text: String): Boolean = service.setTextOnNode(nodeId, text)

        override fun canTakeScreenshot(): Boolean = service.canTakeScreenshot()

        override fun takeScreenshot(path: String, format: String): Boolean = service.takeScreenshot(path, format)
    }

    /** 独立 Provider 实现(跨进程 AIDL;performGlobalAction ←→ execGlobalAction 名称映射)。 */
    private class RemoteOps(private val provider: IAccessibilityProvider) : A11yOps {
        override fun isAccessibilityServiceEnabled(): Boolean = provider.isAccessibilityServiceEnabled

        override fun getCurrentActivityName(): String = provider.currentActivityName

        override fun getUiHierarchy(): String = provider.uiHierarchy

        override fun performClick(x: Int, y: Int): Boolean = provider.performClick(x, y)

        override fun performLongPress(x: Int, y: Int): Boolean = provider.performLongPress(x, y)

        override fun execGlobalAction(actionId: Int): Boolean = provider.performGlobalAction(actionId)

        override fun performSwipe(startX: Int, startY: Int, endX: Int, endY: Int, duration: Long): Boolean =
            provider.performSwipe(startX, startY, endX, endY, duration)

        override fun findFocusedNodeId(): String = provider.findFocusedNodeId()

        override fun setTextOnNode(nodeId: String, text: String): Boolean = provider.setTextOnNode(nodeId, text)

        override fun canTakeScreenshot(): Boolean = provider.canTakeScreenshot()

        override fun takeScreenshot(path: String, format: String): Boolean {
            val target = File(path).absoluteFile
            val temporary = File.createTempFile("muse-screenshot-", ".tmp", target.parentFile)
            try {
                val saved = ParcelFileDescriptor.open(
                    temporary,
                    ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_TRUNCATE,
                ).use { provider.takeScreenshotToFd(it, format) }
                return saved && temporary.renameTo(target)
            } finally {
                if (temporary.exists() && !temporary.delete()) {
                    Logger.w(TAG, "Cannot remove temporary accessibility screenshot")
                }
            }
        }
    }

    /** 打开系统无障碍设置页(引导用户启用服务)。 */
    fun openAccessibilitySettings() {
        val intent =
            android.content.Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        context.startActivity(intent)
    }
}

internal fun <T> routeAccessibilityRequest(
    mutation: Boolean,
    remote: (() -> T)?,
    onRemoteFailure: (Exception) -> Unit,
    local: () -> T,
): T {
    if (remote != null) {
        try {
            return remote()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            onRemoteFailure(e)
            if (mutation) throw AccessibilityClient.OperationUnconfirmed(e)
        }
    }
    return local()
}

internal fun <T> localAccessibilityResult(defaultOnError: T, block: () -> T): T = try {
    block()
} catch (cancelled: kotlinx.coroutines.CancellationException) {
    throw cancelled
} catch (unconfirmed: io.zer0.muse.accessibility.GestureUnconfirmed) {
    throw AccessibilityClient.OperationUnconfirmed(unconfirmed)
} catch (error: Exception) {
    Logger.w("AccessibilityClient", "Local accessibility request failed", error)
    defaultOnError
}
