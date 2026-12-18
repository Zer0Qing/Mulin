package io.zer0.muse.runtime

import android.content.Context
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.muse.data.AtomicFileStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * 运行时安全启动的持久化层（`filesDir/runtime/recovery/state.json`）。
 *
 * 独立于 Koin / DataStore：启动早期或 Koin 尚未就绪时，入口也能只靠文件判断
 * 是否处于临时安全模式或退避窗口。原子写入，损坏文件先隔离再回到默认状态。
 */
internal class RuntimeRecoveryStore(rootDir: File) {

    private val directory = rootDir
    private val stateFile = File(directory, STATE_FILE)

    @Synchronized
    fun load(): RuntimeRecoveryState {
        if (!stateFile.isFile) return RuntimeRecoveryState()
        return runCatching { AppJson.decodeFromString<RuntimeRecoveryState>(stateFile.readText()) }
            .onFailure { error ->
                Logger.w(TAG, "启动恢复状态解析失败，隔离损坏文件并回到默认状态", error)
                runCatching { AtomicFileStore.quarantine(stateFile, "recovery-state-corrupt") }
                    .onFailure { quarantineError -> Logger.w(TAG, "启动恢复状态文件隔离失败", quarantineError) }
            }
            .getOrDefault(RuntimeRecoveryState())
    }

    @Synchronized
    fun update(transform: (RuntimeRecoveryState) -> RuntimeRecoveryState): RuntimeRecoveryState {
        val next = transform(load())
        save(next)
        return next
    }

    @Synchronized
    fun save(state: RuntimeRecoveryState) {
        directory.mkdirs()
        AtomicFileStore.writeText(stateFile, AppJson.encodeToString(state))
    }

    companion object {
        const val STATE_FILE = "state.json"
        private const val TAG = "RuntimeRecoveryStore"
    }
}

/**
 * 运行时安全启动与启动诊断的入口。
 *
 * - 临时安全模式：持久化在 `runtime/recovery/state.json`；真实启动/执行入口
 *   （MCP 连接、插件激活/执行、插件服务宿主）查询 [isExtensionStartBlocked] /
 *   [isSafeModeActive] 后隔离第三方扩展与外部 MCP，聊天链路不受影响。
 * - 失败分类与有限退避：连续失败写入 [RuntimeRecoveryPolicy.backoffMs] 计算出的
 *   自动重试时间；达到阈值后自动进入安全模式，避免每次冷启动都重复撞坏扩展。
 * - 退出安全模式只由用户触发（[exitSafeModeByUser]），退出后做一次试运行。
 * - 最近成功清单（[LastKnownGoodManifest]）只在真实最小工具调用成功时写入，
 *   不含 URL、命令、headers、环境变量或令牌。
 * - 启动耗时与首工具耗时按进程记录（相对进程启动的毫秒数）。
 */
object RuntimeRecovery {

    private const val TAG = "RuntimeRecovery"
    private const val RECOVERY_DIR = "runtime/recovery"

    /** 安全模式隔离提示；插件执行入口返回给调用方。 */
    const val SAFE_MODE_MESSAGE =
        "临时安全模式已开启：第三方插件与外部 MCP 已隔离，聊天仍可使用。可在「设置 → 离线资源 → 管理运行环境」中恢复。"

    private val stores = ConcurrentHashMap<String, RuntimeRecoveryStore>()
    private val startupEntryMarked = ConcurrentHashMap.newKeySet<String>()
    private val runtimeReadyMarked = ConcurrentHashMap.newKeySet<String>()
    private val firstToolMarked = ConcurrentHashMap.newKeySet<String>()

    private data class SafeModeCache(val path: String, val modified: Long, val length: Long, val active: Boolean)

    @Volatile
    private var safeModeCache: SafeModeCache? = null

    /** 试运行的就绪探测；默认走真实运行环境检查，测试可替换。 */
    @Volatile
    internal var trialReadyProbe: ((Context) -> Boolean)? = null

    internal fun store(context: Context): RuntimeRecoveryStore {
        val root = File(context.applicationContext.filesDir, RECOVERY_DIR)
        return stores.getOrPut(root.absolutePath) { RuntimeRecoveryStore(root) }
    }

    fun snapshot(context: Context): RuntimeRecoveryState =
        runCatching { store(context).load() }.getOrDefault(RuntimeRecoveryState())

    /** 是否处于临时安全模式（只读文件，不依赖 Koin；带 mtime/长度缓存，写入后失效）。 */
    fun isSafeModeActive(context: Context): Boolean = runCatching {
        val file = File(File(context.applicationContext.filesDir, RECOVERY_DIR), RuntimeRecoveryStore.STATE_FILE)
        val modified = file.lastModified()
        val length = file.length()
        val cached = safeModeCache
        if (cached != null && cached.path == file.absolutePath && cached.modified == modified && cached.length == length) {
            cached.active
        } else {
            val active = store(context).load().safeMode.active
            safeModeCache = SafeModeCache(file.absolutePath, modified, length, active)
            active
        }
    }.getOrDefault(false)

    /**
     * 自动扩展启动是否应被跳过：
     *  - 安全模式开启：隔离第三方插件与外部 MCP；
     *  - 刚失败过且仍在有限退避窗口内：跳过本轮自动重试（用户显式重连不受限）。
     */
    fun isExtensionStartBlocked(context: Context, nowMs: Long = System.currentTimeMillis()): Boolean {
        val state = runCatching { store(context).load() }.getOrNull() ?: return false
        if (state.safeMode.active) return true
        return state.consecutiveFailures > 0 && nowMs < state.nextAutoRetryAtMs
    }

    /** 采集当前配置清单（只取非敏感字段）。 */
    fun captureCurrentManifest(context: Context): LastKnownGoodManifest {
        val runtimeStore = runCatching { RuntimeStore(context) }.getOrNull()
        val generation = runtimeStore?.let { runCatching { it.installedGeneration(RuntimeId.UBUNTU_NODE) }.getOrNull() }
        val runtimeReady = runtimeStore?.let {
            runCatching { it.state(RuntimeId.UBUNTU_NODE) is RuntimeState.Ready }.getOrDefault(false)
        } ?: false
        val koin = org.koin.core.context.GlobalContext.getOrNull()
        val plugins = runCatching {
            koin?.getOrNull<io.zer0.muse.data.plugin.PluginManager>()?.list().orEmpty().map { plugin ->
                PluginFingerprint(
                    id = plugin.id,
                    version = plugin.version,
                    contentSha256 = plugin.contentSha256,
                    kind = plugin.kind,
                    enabled = plugin.enabled,
                )
            }
        }.getOrDefault(emptyList())
        val mcpServers = runCatching {
            koin?.getOrNull<io.zer0.muse.mcp.McpRegistry>()?.servers?.value.orEmpty().map { server ->
                McpFingerprint(
                    id = server.id,
                    name = server.name,
                    transport = server.transportType.name,
                    enabled = server.enabled,
                    identitySha256 = McpIdentity.fingerprint(server.transportType.name, server.url, server.command),
                )
            }
        }.getOrDefault(emptyList())
        return LastKnownGoodManifest(
            recordedAtMs = 0L,
            runtimeRevision = generation?.revision.orEmpty(),
            runtimeDirectoryRevision = generation?.directoryRevision.orEmpty(),
            runtimeReady = runtimeReady,
            plugins = plugins,
            mcpServers = mcpServers,
        )
    }

    fun configDiff(context: Context, state: RuntimeRecoveryState = snapshot(context)): ConfigDiff =
        RuntimeRecoveryDiff.compute(state.lastGood, captureCurrentManifest(context))

    /** 记录一次启动失败：累计连续失败、写入有限退避，达到阈值时自动进入临时安全模式。 */
    suspend fun recordStartupFailure(
        context: Context,
        stage: StartupStage,
        kind: StartupFailureKind,
        detail: String,
        nowMs: Long = System.currentTimeMillis(),
    ) = withContext(Dispatchers.IO) {
        runCatching {
            val safeDetail = RuntimeRecoveryPolicy.sanitizeDetail(detail)
            val manifest = captureCurrentManifest(context)
            var autoEntered = false
            var failures = 0
            store(context).update { state ->
                if (state.safeMode.active) return@update state
                failures = (state.consecutiveFailures + 1).coerceAtMost(999)
                val record = StartupFailureRecord(stage, kind, safeDetail, nowMs)
                val nextRetryAt = nowMs + RuntimeRecoveryPolicy.backoffMs(failures)
                if (RuntimeRecoveryPolicy.shouldEnterSafeMode(failures)) {
                    autoEntered = true
                    state.copy(
                        consecutiveFailures = failures,
                        nextAutoRetryAtMs = nextRetryAt,
                        lastFailure = record,
                        safeMode = SafeModeRecord(
                            active = true,
                            enteredAtMs = nowMs,
                            reason = "${kind.name}: $safeDetail".trim(),
                            trigger = RuntimeRecoveryPolicy.TRIGGER_AUTO,
                            isolatedPluginIds = manifest.enabledPluginIds(),
                            isolatedMcpIds = manifest.enabledMcpIds(),
                        ),
                    )
                } else {
                    state.copy(
                        consecutiveFailures = failures,
                        nextAutoRetryAtMs = nextRetryAt,
                        lastFailure = record,
                    )
                }
            }
            if (autoEntered) {
                safeModeCache = null
                Logger.w(TAG, "连续启动失败 $failures 次，已自动进入临时安全模式（阶段=$stage 类型=$kind）")
            } else if (failures > 0) {
                Logger.w(TAG, "记录启动失败：阶段=$stage 类型=$kind 连续=$failures")
            }
        }.onFailure { error -> Logger.w(TAG, "记录启动失败状态时出错: ${error.javaClass.simpleName}") }
    }

    /**
     * 记录一次实际成功的最小工具调用：清零连续失败/退避、刷新最近成功清单，并记录首工具耗时。
     * 只在工具真的产出成功结果后调用。
     */
    suspend fun recordMinimalToolSuccess(
        context: Context,
        toolName: String,
        nowMs: Long = System.currentTimeMillis(),
    ) = withContext(Dispatchers.IO) {
        runCatching {
            val existing = store(context).load()
            val processStart = processStartUptimeMs()
            val elapsed = elapsedSinceProcessStartMs()
            val key = recoveryKey(context)
            val shouldMarkFirstTool = elapsed > 0L && firstToolMarked.add(key)
            val needReset = existing.consecutiveFailures != 0 || existing.nextAutoRetryAtMs != 0L || existing.pendingManualReview.isNotEmpty()
            val processChanged = processStart > 0L && existing.diagnostics.processStartedAtUptimeMs != processStart
            val setFirst = shouldMarkFirstTool && existing.diagnostics.firstToolElapsedMs <= 0L
            // 快速路径：没有需要改变的状态时不读插件/MCP 清单，也不写盘。
            if (!needReset && !processChanged && !setFirst && existing.lastGood != null) return@runCatching
            val manifest = captureCurrentManifest(context)
            val peakRssKb = readPeakRssKb() ?: existing.diagnostics.peakRssKb
            store(context).update { state ->
                val sameGood = state.lastGood?.let { sameManifestIgnoringTime(it, manifest) } == true
                val needResetNow = state.consecutiveFailures != 0 || state.nextAutoRetryAtMs != 0L || state.pendingManualReview.isNotEmpty()
                val processChangedNow = processStart > 0L && state.diagnostics.processStartedAtUptimeMs != processStart
                val baseDiag = if (processChangedNow) {
                    StartupDiagnostics(processStartedAtUptimeMs = processStart)
                } else {
                    state.diagnostics
                }
                val setFirstNow = shouldMarkFirstTool && baseDiag.firstToolElapsedMs <= 0L
                if (sameGood && !needResetNow && !processChangedNow && !setFirstNow && baseDiag.peakRssKb == peakRssKb) {
                    return@update state
                }
                val diag = baseDiag.copy(
                    firstToolElapsedMs = if (setFirstNow) elapsed else baseDiag.firstToolElapsedMs,
                    firstToolName = if (setFirstNow) toolName else baseDiag.firstToolName,
                    peakRssKb = peakRssKb,
                    lastUpdatedAtMs = nowMs,
                )
                state.copy(
                    consecutiveFailures = 0,
                    nextAutoRetryAtMs = 0L,
                    pendingManualReview = emptyList(),
                    lastGood = if (sameGood) state.lastGood else manifest.copy(recordedAtMs = nowMs),
                    diagnostics = diag,
                )
            }
        }.onFailure { error -> Logger.w(TAG, "记录最小工具调用成功时出错 (${error.javaClass.simpleName})") }
    }

    /** 记录启动入口首次被观察到的时刻（相对进程启动）。每个进程只写一次。 */
    suspend fun markStartupEntry(context: Context) = withContext(Dispatchers.IO) {
        val elapsed = elapsedSinceProcessStartMs()
        val processStart = processStartUptimeMs()
        if (elapsed <= 0L || processStart <= 0L) return@withContext
        if (!startupEntryMarked.add(recoveryKey(context))) return@withContext
        runCatching {
            store(context).update { state ->
                val base = if (state.diagnostics.processStartedAtUptimeMs != processStart) {
                    StartupDiagnostics(processStartedAtUptimeMs = processStart)
                } else {
                    state.diagnostics
                }
                state.copy(
                    diagnostics = base.copy(
                        startupEntryElapsedMs = elapsed,
                        lastUpdatedAtMs = System.currentTimeMillis(),
                    ),
                )
            }
        }.onFailure { error -> Logger.w(TAG, "记录启动入口耗时失败: ${error.javaClass.simpleName}") }
    }

    /** 记录运行环境首次就绪的时刻（相对进程启动）。每个进程只写一次。 */
    suspend fun markRuntimeReady(context: Context) = withContext(Dispatchers.IO) {
        val elapsed = elapsedSinceProcessStartMs()
        val processStart = processStartUptimeMs()
        if (elapsed <= 0L || processStart <= 0L) return@withContext
        if (!runtimeReadyMarked.add(recoveryKey(context))) return@withContext
        runCatching {
            store(context).update { state ->
                val base = if (state.diagnostics.processStartedAtUptimeMs != processStart) {
                    StartupDiagnostics(processStartedAtUptimeMs = processStart)
                } else {
                    state.diagnostics
                }
                state.copy(
                    diagnostics = base.copy(
                        runtimeReadyElapsedMs = elapsed,
                        lastUpdatedAtMs = System.currentTimeMillis(),
                    ),
                )
            }
        }.onFailure { error -> Logger.w(TAG, "记录运行环境就绪耗时失败: ${error.javaClass.simpleName}") }
    }

    /** 用户显式开启临时安全模式：持久化并立即隔离第三方插件与外部 MCP。 */
    suspend fun enterSafeModeByUser(context: Context, reason: String = "用户手动开启"): RuntimeRecoveryState =
        withContext(Dispatchers.IO) {
            val manifest = captureCurrentManifest(context)
            val updated = store(context).update { state ->
                if (state.safeMode.active) return@update state
                state.copy(
                    safeMode = SafeModeRecord(
                        active = true,
                        enteredAtMs = System.currentTimeMillis(),
                        reason = RuntimeRecoveryPolicy.sanitizeDetail(reason),
                        trigger = RuntimeRecoveryPolicy.TRIGGER_USER,
                        isolatedPluginIds = manifest.enabledPluginIds(),
                        isolatedMcpIds = manifest.enabledMcpIds(),
                    ),
                )
            }
            Logger.i(TAG, "临时安全模式已开启（触发=${updated.safeMode.trigger}）")
            safeModeCache = null
            updated
        }

    data class TrialResult(
        val ok: Boolean,
        val detail: String = "",
        val runtimeReady: Boolean = false,
        val resumedPlugins: Boolean = false,
    )

    data class ExitResult(val trial: TrialResult)

    /**
     * 用户显式退出临时安全模式：清除标志与退避计数，然后做一次试运行。
     * 试运行未通过时按运行环境失败记录一次（进入退避，不静默回到安全模式）。
     */
    suspend fun exitSafeModeByUser(context: Context): ExitResult = withContext(Dispatchers.IO) {
        if (!isSafeModeActive(context)) {
            return@withContext ExitResult(TrialResult(ok = true, detail = "未处于临时安全模式"))
        }
        store(context).update { state ->
            state.copy(
                safeMode = state.safeMode.copy(active = false),
                consecutiveFailures = 0,
                nextAutoRetryAtMs = 0L,
            )
        }
        safeModeCache = null
        val trial = runRecoveryTrial(context)
        if (!trial.ok) {
            recordStartupFailure(
                context = context,
                stage = StartupStage.RUNTIME,
                kind = RuntimeRecoveryPolicy.classify(StartupStage.RUNTIME, detail = trial.detail),
                detail = trial.detail,
            )
        }
        Logger.i(TAG, "临时安全模式已退出，试运行=${if (trial.ok) "通过" else "未通过"} ${trial.detail}")
        ExitResult(trial)
    }

    data class RestoreResult(
        val hadBaseline: Boolean,
        val pluginsUpdated: Int = 0,
        val mcpUpdated: Int = 0,
        val runtimeRolledBack: Boolean = false,
        val trial: TrialResult,
        val notes: List<String> = emptyList(),
        /** 身份变化或无法确认同一身份，需用户手动审查后自行启用（如 "plugin:id" / "mcp:id"）。 */
        val manualReview: List<String> = emptyList(),
    )

    /**
     * 用户显式触发「恢复最近成功配置」：
     *  - 插件与 MCP 的开关按最近成功清单恢复（不写回任何 URL/令牌/环境变量）；
     *  - 运行环境版本不一致且清单版本正好是现有回滚目标时，沿用 [rollback] 的现有回滚；
     *  - 清除安全模式标志与退避计数，并做一次试运行。
     */
    suspend fun restoreLastKnownGoodByUser(
        context: Context,
        rollback: suspend () -> Result<Unit>,
    ): RestoreResult = withContext(Dispatchers.IO) {
        val state = snapshot(context)
        val good = state.lastGood
            ?: return@withContext RestoreResult(
                hadBaseline = false,
                trial = TrialResult(ok = true, detail = "无最近成功清单"),
                notes = listOf("无最近成功清单"),
            )
        val koin = org.koin.core.context.GlobalContext.getOrNull()
        val notes = mutableListOf<String>()

        var pluginsUpdated = 0
        val manualReview = mutableListOf<String>()
        runCatching {
            val manager = koin?.getOrNull<io.zer0.muse.data.plugin.PluginManager>()
            val current = manager?.list().orEmpty().associateBy { it.id }
            good.plugins.forEach { entry ->
                if (!entry.enabled) return@forEach
                val installed = current[entry.id] ?: return@forEach
                if (installed.enabled) return@forEach
                // 用户已撤权的插件不自动重新启用。
                if (installed.userDisabled) {
                    val changed = entry.contentSha256.isBlank() ||
                        installed.contentSha256 != entry.contentSha256 || installed.version != entry.version
                    if (changed) {
                        manualReview += "plugin:${entry.id}"
                        notes += "插件 ${entry.id} 已撤权且身份变化，需手动审查后再启用"
                    }
                    return@forEach
                }
                // 身份必须完全一致（版本、内容哈希）；缺失哈希或已升级/替换的一律不自动启用。
                val identityConfirmed = RuntimeRecoveryPolicy.pluginIdentityConfirmed(
                    expectedVersion = entry.version,
                    expectedSha = entry.contentSha256,
                    actualVersion = installed.version,
                    actualSha = installed.contentSha256,
                )
                if (!identityConfirmed) {
                    manualReview += "plugin:${entry.id}"
                    notes += "插件 ${entry.id} 身份变化或无法确认，未自动启用，请手动审查"
                    return@forEach
                }
                val result = manager?.setEnabled(entry.id, true)
                    ?: return@forEach
                if (result.isSuccess) pluginsUpdated++ else notes += "插件 ${entry.id} 开关恢复失败"
            }
        }.onFailure { error -> Logger.w(TAG, "恢复插件开关失败: ${error.javaClass.simpleName}") }

        var mcpUpdated = 0
        runCatching {
            val registry = koin?.getOrNull<io.zer0.muse.mcp.McpRegistry>()
            val current = registry?.servers?.value.orEmpty().associateBy { it.id }
            good.mcpServers.forEach { entry ->
                if (!entry.enabled) return@forEach
                val server = current[entry.id] ?: return@forEach
                // 安全模式不翻转开关；当前为停用即用户撤权（或安全模式期间手动停用），不自动重新启用。
                val identityConfirmed = RuntimeRecoveryPolicy.mcpIdentityConfirmed(
                    expectedTransport = entry.transport,
                    expectedIdentitySha = entry.identitySha256,
                    actualTransport = server.transportType.name,
                    actualIdentitySha = McpIdentity.fingerprint(server.transportType.name, server.url, server.command),
                )
                if (!server.enabled) {
                    if (!identityConfirmed) {
                        manualReview += "mcp:${entry.id}"
                        notes += "MCP ${entry.id} 身份变化或无法确认，需手动审查后再启用"
                    }
                    return@forEach
                }
                // 当前仍启用但连接身份已变化：同样列入手动审查，不代为确认。
                if (!identityConfirmed) {
                    manualReview += "mcp:${entry.id}"
                    notes += "MCP ${entry.id} 身份变化或无法确认，请手动审查"
                }
            }
        }.onFailure { error -> Logger.w(TAG, "恢复 MCP 开关失败: ${error.javaClass.simpleName}") }

        var runtimeRolledBack = false
        val runtimeStore = runCatching { RuntimeStore(context) }.getOrNull()
        val currentState = runCatching { runtimeStore?.state(RuntimeId.UBUNTU_NODE) }.getOrNull()
        val currentRevision = (currentState as? RuntimeState.Ready)?.revision
        val needsRollback = good.runtimeRevision.isNotBlank() &&
            (currentState !is RuntimeState.Ready || currentRevision != good.runtimeRevision)
        if (needsRollback && runtimeStore != null) {
            val previous = runCatching { runtimeStore.previousRevision(RuntimeId.UBUNTU_NODE) }.getOrNull()
            if (previous != null && previous == good.runtimeRevision) {
                runtimeRolledBack = rollback().isSuccess
                if (!runtimeRolledBack) notes += "沿用现有回滚未成功"
            } else {
                notes += "运行环境版本与清单不一致，但没有对应的上一版本可回滚"
            }
        }

        store(context).update { latest ->
            latest.copy(
                safeMode = latest.safeMode.copy(active = false),
                consecutiveFailures = 0,
                nextAutoRetryAtMs = 0L,
                pendingManualReview = manualReview,
            )
        }
        safeModeCache = null
        val trial = runRecoveryTrial(context)
        if (!trial.ok) {
            recordStartupFailure(
                context = context,
                stage = StartupStage.RUNTIME,
                kind = RuntimeRecoveryPolicy.classify(StartupStage.RUNTIME, detail = trial.detail),
                detail = trial.detail,
            )
        }
        Logger.i(
            TAG,
            "已按最近成功清单恢复：插件更新 $pluginsUpdated、MCP 更新 $mcpUpdated、回滚=$runtimeRolledBack、试运行=${trial.ok}",
        )
        RestoreResult(
            hadBaseline = true,
            pluginsUpdated = pluginsUpdated,
            mcpUpdated = mcpUpdated,
            runtimeRolledBack = runtimeRolledBack,
            trial = trial,
            notes = notes,
            manualReview = manualReview,
        )
    }

    /** 恢复扩展启动（重新派发插件激活、重连 MCP）并检查运行环境是否就绪。 */
    suspend fun runRecoveryTrial(context: Context): TrialResult = withContext(Dispatchers.IO) {
        val koin = org.koin.core.context.GlobalContext.getOrNull()
        var resumedPlugins = false
        runCatching {
            val bridge = koin?.getOrNull<io.zer0.muse.data.plugin.PluginActivationBridge>()
            if (bridge != null) {
                bridge.resumeAfterSafeMode()
                resumedPlugins = true
            }
        }.onFailure { error -> Logger.w(TAG, "恢复插件激活失败: ${error.javaClass.simpleName}") }
        runCatching {
            koin?.getOrNull<io.zer0.muse.mcp.McpRegistry>()?.resumeAfterSafeMode()
        }.onFailure { error -> Logger.w(TAG, "恢复 MCP 连接失败: ${error.javaClass.simpleName}") }

        val ready = trialReadyProbe?.invoke(context)
            ?: runCatching { MuseRuntime.isReady(context) }.getOrDefault(false)
        if (ready) {
            markRuntimeReady(context)
            recordMinimalToolSuccess(context, "recovery_trial")
            TrialResult(ok = true, detail = "试运行通过", runtimeReady = true, resumedPlugins = resumedPlugins)
        } else {
            val runtimeState = runCatching { RuntimeStore(context).state(RuntimeId.UBUNTU_NODE) }.getOrNull()
            val detail = when (runtimeState) {
                is RuntimeState.Broken -> "运行环境损坏：${RuntimeRecoveryPolicy.sanitizeDetail(runtimeState.reason)}"
                RuntimeState.NotInstalled -> "运行环境未就绪（未安装）"
                is RuntimeState.Ready -> "运行环境未就绪：${runtimeState.revision}"
                null -> "无法读取运行环境状态"
            }
            TrialResult(ok = false, detail = detail, runtimeReady = false, resumedPlugins = resumedPlugins)
        }
    }

    /** 仅测试可重置进程内一次性标记与试运行探针。 */
    internal fun resetProcessMarkersForTest() {
        startupEntryMarked.clear()
        runtimeReadyMarked.clear()
        firstToolMarked.clear()
        safeModeCache = null
        trialReadyProbe = null
        stores.clear()
    }

    /** 读取进程峰值 RSS（/proc/self/status 的 VmHWM，kB）；读不到返回 null（显式未知）。 */
    internal fun readPeakRssKb(statusFile: File = File("/proc/self/status")): Long? = runCatching {
        if (!statusFile.isFile) return@runCatching null
        statusFile.useLines { lines ->
            lines.firstOrNull { it.startsWith("VmHWM:") }
                ?.trim()
                ?.removePrefix("VmHWM:")
                ?.trim()
                ?.substringBefore(' ')
                ?.toLongOrNull()
        }
    }.getOrNull()

    private fun recoveryKey(context: Context): String =
        context.applicationContext.filesDir.absolutePath

    private fun sameManifestIgnoringTime(a: LastKnownGoodManifest, b: LastKnownGoodManifest): Boolean =
        a.copy(recordedAtMs = 0L) == b.copy(recordedAtMs = 0L)

    private fun processStartUptimeMs(): Long =
        runCatching { android.os.Process.getStartUptimeMillis() }.getOrDefault(0L)

    private fun uptimeMs(): Long =
        runCatching { android.os.SystemClock.uptimeMillis() }.getOrDefault(0L)

    internal fun elapsedSinceProcessStartMs(): Long {
        val start = processStartUptimeMs()
        val now = uptimeMs()
        return if (start > 0L && now >= start) now - start else -1L
    }
}
