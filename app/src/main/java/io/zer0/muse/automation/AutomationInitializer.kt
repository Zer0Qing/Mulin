package io.zer0.muse.automation

import android.content.Context
import io.zer0.common.Logger
import io.zer0.muse.automation.core.AutomationManager
import io.zer0.muse.automation.localadb.LocalWirelessDebugging
import io.zer0.muse.automation.localadb.registerLocalAdbUiTool
import io.zer0.muse.automation.tools.AutomationTools
import io.zer0.muse.terminal.TermuxChannel
import io.zer0.muse.tools.ToolPermissionStatus
import io.zer0.muse.tools.ToolRegistry
import io.zer0.muse.tools.system.ShizukuAuthorizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * UI 自动化模块初始化入口。
 *
 * 主 App 在 [android.app.Application.onCreate] 中调用 [initialize] 完成:
 * 1. 创建 [AutomationManager] 单例
 * 2. 注册 [AutomationTools] 到 [ToolRegistry],让 AI 可以调用
 * 3. 异步刷新三层权限状态
 *
 * 使用方式:
 * ```
 * class MuseApp : Application() {
 *     override fun onCreate() {
 *         super.onCreate()
 *         AutomationInitializer.initialize(this, toolRegistry)
 *     }
 * }
 * ```
 */
object AutomationInitializer {
    private const val TAG = "AutomationInit"

    /** 交接台账过期扫描周期；5 分钟 TTL 下 30 秒粒度足够，又不会频繁唤醒。 */
    private const val HANDOFF_PRUNE_INTERVAL_MS = 30_000L

    /**
     * P3-2: 模块级作用域（替代 GlobalScope）。
     *
     * SupervisorJob 保证单个子任务失败不影响其他；
     * 仍随进程存活，但可取消、可测试，不再使用无约束的 GlobalScope。
     */
    private val appScope = kotlinx.coroutines.CoroutineScope(
        // 必须带处理器：没有它，子任务里的异常会走线程默认处理器，
        // 在测试环境里会被下一个 runTest 判成"测试开始前就有未捕获异常"（那族 flake 的形态）。
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO +
            io.zer0.muse.util.GlobalCoroutineExceptionHandler,
    )

    private val _state = kotlinx.coroutines.flow.MutableStateFlow<AutomationInitializationState>(AutomationInitializationState.NotStarted)
    internal val state: kotlinx.coroutines.flow.StateFlow<AutomationInitializationState> = _state

    internal var localWirelessDebugging: LocalWirelessDebugging? = null
        private set

    val manager: AutomationManager
        get() = managerOrNull ?: error("Automation module is not ready")

    val managerOrNull: AutomationManager?
        get() = (_state.value as? AutomationInitializationState.Ready)?.manager

    val isInitialized: Boolean get() = managerOrNull != null

    fun initialize(context: Context, toolRegistry: ToolRegistry) = synchronized(this) {
        if (managerOrNull != null) return@synchronized
        _state.value = AutomationInitializationState.Connecting
        try {
            val manager = assemble(context, toolRegistry)
            _state.value = AutomationInitializationState.Ready(manager)
        } catch (error: Exception) {
            _state.value = AutomationInitializationState.Failed
            throw error
        } catch (error: LinkageError) {
            _state.value = AutomationInitializationState.Failed
            throw error
        }
    }

    private fun assemble(context: Context, toolRegistry: ToolRegistry): AutomationManager {
        val appContext = context.applicationContext
        // 交接台账在进程启动时先接上磁盘：后面即使虚拟屏初始化失败，也不会把
        // 上一次进程留下的过期记录继续当成可接手项。
        io.zer0.muse.automation.vdisplay.VirtualDisplayHandoffRegistry.attach(appContext)
        // 与主 Shell 路由共用同一 ShizukuAuthorizer，避免“状态检查”和“实际执行”各走一套。
        val authorizer =
            runCatching {
                org.koin.java.KoinJavaComponent.get<ShizukuAuthorizer>(ShizukuAuthorizer::class.java)
            }.getOrElse { ShizukuAuthorizer(appContext) }
        // 权限体系重设计: 统一协调层（单一事实源 + 事件驱动）。Koin 缺失时退回管理器自探测。
        val coordinator =
            runCatching {
                org.koin.java.KoinJavaComponent.get<io.zer0.muse.permission.PermissionCoordinator>(
                    io.zer0.muse.permission.PermissionCoordinator::class.java,
                )
            }.getOrNull()
        val mgr =
            AutomationManager(
                context = appContext,
                shizukuAuthorizer = authorizer,
                coordinator = coordinator,
            )
        // v2.x: 工具权限分层 — 注入运行环境授权状态提供器(find_tools 状态展示 + 执行前预检)
        toolRegistry.permissionStatusProvider = {
            // v2.7: 用实时快照（每次预检重新探测无障碍）—— 无障碍服务异步连接，
            // 缓存快照会停在启动时的 false，导致工具误判“未授权”。
            val state = mgr.liveSnapshot()
            ToolPermissionStatus(
                accessibility = state.accessibilityEnabled,
                shellTier = state.shellEnabled || state.rootEnabled,
                termux = TermuxChannel.get(appContext).availability() is TermuxChannel.Availability.Ready,
            )
        }

        // 注册 UI 自动化工具集
        val workflowJournal = runCatching {
            org.koin.java.KoinJavaComponent.get<io.zer0.muse.tools.WorkflowJournal>(
                io.zer0.muse.tools.WorkflowJournal::class.java,
            )
        }.getOrNull()
        val virtualDisplayManager = runCatching {
            io.zer0.muse.automation.vdisplay.VirtualDisplayServerManager(appContext, mgr)
        }.onFailure { Logger.w(TAG, "VirtualDisplay manager init failed: ${it.message}") }
            .getOrNull()
        val virtualDisplayClient = virtualDisplayManager?.let { manager ->
            io.zer0.muse.automation.vdisplay.VirtualDisplayClient(appContext, manager)
        }
        if (virtualDisplayClient != null && virtualDisplayManager != null) {
            io.zer0.muse.automation.vdisplay.VirtualDisplayHandoffRegistry
                .generationToRestore(System.currentTimeMillis())
                ?.let(virtualDisplayManager::restoreHandoffGeneration)
            appScope.launch {
                while (isActive) {
                    io.zer0.muse.automation.vdisplay.VirtualDisplayHandoffJanitor.retryReleases(
                        now = System.currentTimeMillis(),
                        destroy = { entry -> virtualDisplayClient.destroyHandoff(entry) },
                    )
                    delay(HANDOFF_PRUNE_INTERVAL_MS)
                }
            }
        }
        // 把"截图 / 注入点击 / 销毁"三个动作暴露给界面（预览与触摸接管用）。
        // 只暴露动作、不暴露整条构造链：界面不需要知道虚拟屏服务是怎么起来的。
        if (virtualDisplayClient != null && virtualDisplayManager != null) {
            suspend fun execValidatedInput(displayId: Int, action: String, args: Map<String, String>): Boolean {
                val canControl = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    virtualDisplayClient.canControl(displayId)
                }
                if (!canControl) return false
                val command = io.zer0.muse.automation.vdisplay.VirtualDisplayInputCommand.build(
                    displayId,
                    action,
                    args,
                ) ?: return false
                // 注入命令同样过白名单校验：界面触发的输入不因为"是用户点的"就少一道闸。
                val check = io.zer0.muse.automation.core.DeviceCommandPolicy.validate(command.shellCommand)
                return if (check is io.zer0.muse.automation.core.DeviceCommandPolicy.Check.Invalid) {
                    false
                } else {
                    virtualDisplayManager.exec(command.shellCommand).exitCode == 0
                }
            }
            io.zer0.muse.automation.AutomationRuntime.install(
                screenshot = { displayId ->
                    virtualDisplayClient.capture(displayId) as?
                        io.zer0.muse.automation.vdisplay.VirtualDisplayClient.ScreenshotResult.Success
                },
                tap = { displayId, x, y ->
                    execValidatedInput(displayId, "tap", mapOf("x" to x.toString(), "y" to y.toString()))
                },
                destroy = { displayId -> virtualDisplayClient.destroy(displayId) },
                // "交回主屏"：launchApp 本来就作用在默认显示屏上
                launchOnMain = { packageName -> mgr.launchApp(packageName) },
                swipe = { displayId, x1, y1, x2, y2 ->
                    execValidatedInput(
                        displayId,
                        "swipe",
                        mapOf(
                            "x1" to x1.toString(),
                            "y1" to y1.toString(),
                            "x2" to x2.toString(),
                            "y2" to y2.toString(),
                        ),
                    )
                },
                keyEvent = { displayId, key ->
                    execValidatedInput(displayId, "key", mapOf("key" to key))
                },
                inputText = { displayId, text ->
                    if (io.zer0.muse.automation.vdisplay.VirtualDisplayInputCommand.textRejectionReason(text) != null) {
                        false
                    } else {
                        execValidatedInput(displayId, "text", mapOf("text" to text))
                    }
                },
            )
        }
        val nodeScriptExecutor: suspend (
            String,
            Long,
            String?,
        ) -> io.zer0.muse.tools.script.SkillEngineResult = { code, timeoutMs, sessionId ->
            io.zer0.muse.tools.NodeScriptTool.evaluate(appContext, code, timeoutMs, sessionId)
        }
        val tools = AutomationTools(
            mgr,
            workflowJournal,
            virtualDisplayClient,
            virtualDisplayManager,
            nodeScriptExecutor,
            recognizeScreenText = org.koin.core.context.GlobalContext.getOrNull()
                ?.getOrNull<io.zer0.muse.doc.OcrManager>()
                ?.let { ocr -> ocr::recognizePng },
            workflowRecovery = org.koin.core.context.GlobalContext.getOrNull()
                ?.getOrNull<io.zer0.muse.automation.tools.DeviceWorkflowRecovery>()
                ?: workflowJournal?.let { io.zer0.muse.automation.tools.DeviceWorkflowRecovery(it) },
        )
        tools.register(toolRegistry)
        if (LocalWirelessDebugging.supported) {
            try {
                val localDebugging = LocalWirelessDebugging(appContext, appScope)
                registerLocalAdbUiTool(toolRegistry, localDebugging)
                localWirelessDebugging = localDebugging
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: LinkageError) {
                Logger.w(TAG, "本机无线调试工具加载失败", error)
            } catch (error: Exception) {
                Logger.w(TAG, "本机无线调试工具注册失败", error)
            }
        }

        // 注册 Root 级别工具(分层执行:Shizuku 优先、Root 兜底,注册本身无副作用)
        try {
            io.zer0.muse.tools.RootToolsRegistrar(toolRegistry, mgr, appContext)
        } catch (e: Exception) {
            Logger.w(TAG, "RootToolsRegistrar failed: ${e.message}")
        }

        // v2.2.1: GUI Agent 环工具(视觉驱动多步操作;VisionBridge 由 Koin 提供,缺失则跳过注册)
        try {
            val visionBridge =
                org.koin.java.KoinJavaComponent.get<io.zer0.muse.vision.VisionBridge>(
                    io.zer0.muse.vision.VisionBridge::class.java,
                )
            io.zer0.muse.automation.agent.UiAgentTool(
                io.zer0.muse.automation.agent.UiAgentRunner(mgr, visionBridge, virtualDisplayClient, virtualDisplayManager),
            ).register(toolRegistry)
        } catch (e: Exception) {
            Logger.w(TAG, "UiAgent tool registration failed: ${e.message}")
        }

        // v2.2.1: 虚拟屏工具(后台隐藏屏;Shizuku 或 Root 通道,注册本身无副作用)
        if (virtualDisplayManager != null && virtualDisplayClient != null) {
            try {
                io.zer0.muse.automation.vdisplay.VirtualDisplayTool(
                    appContext,
                    virtualDisplayClient,
                    virtualDisplayManager,
                    mgr,
                ).register(toolRegistry)
            } catch (e: Exception) {
                Logger.w(TAG, "VirtualDisplay tool registration failed: ${e.message}")
            }
        }

        // v2.x Agent 化: 应用控制工具集(app_list/launch/settings/force_stop/clear_data/uninstall)。
        // "列出/启动/打开设置页"只需应用自身权限(无自动化授权也能用),破坏性动作统一走
        // execTiered(Shizuku 优先、Root 兜底);缺通道时如实回报需要哪一项能力。
        try {
            io.zer0.muse.automation.appcontrol.AppControlTools(
                context = appContext,
                controller = io.zer0.muse.automation.appcontrol.AndroidAppController(appContext, mgr),
            ).register(toolRegistry)
        } catch (e: Exception) {
            Logger.w(TAG, "AppControl tools registration failed: ${e.message}")
        }

        org.koin.core.context.GlobalContext.getOrNull()
            ?.getOrNull<io.zer0.muse.hook.HookRegistry>()
            ?.register(
                io.zer0.muse.automation.capability.DeviceCapabilityHook(
                    automationManager = mgr,
                    virtualDisplayProbe = {
                        val permissions = mgr.permissionState.value
                        virtualDisplayManager != null && (permissions.shellEnabled || permissions.rootEnabled)
                    },
                    nodeRuntimeProbe = { io.zer0.muse.runtime.MuseRuntime.isReady(appContext) },
                    automationEnabledProbe = toolRegistry::isScreenAutomationEnabled,
                ),
            )

        if (coordinator != null) {
            coordinator.start { mgr.refreshPermissions() }
        } else {
            io.zer0.muse.accessibility.MuseAccessibilityService.addConnectionListener {
                appScope.launch { mgr.refreshPermissions() }
            }
            appScope.launch { tools.initialize() }
        }

        Logger.i(TAG, "UI automation module initialized (3-tier: a11y/shell/root)")
        return mgr
    }
}

internal sealed interface AutomationInitializationState {
    data object NotStarted : AutomationInitializationState
    data object Connecting : AutomationInitializationState
    data object Failed : AutomationInitializationState
    data class Ready(val manager: AutomationManager) : AutomationInitializationState
}
