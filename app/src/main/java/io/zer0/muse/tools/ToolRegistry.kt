package io.zer0.muse.tools

import android.content.Context
import io.zer0.ai.core.ToolDefinition
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.common.VerificationPrivacy
import io.zer0.common.resultOf
import io.zer0.memory.runtime.FactToolException
import io.zer0.memory.runtime.withMemoryExecutionGuard
import io.zer0.muse.R
import io.zer0.muse.automation.core.AutomationAction
import io.zer0.muse.automation.core.AutonomousAccessibilityApproval
import io.zer0.muse.automation.core.DeviceAutomationDispatch
import io.zer0.muse.automation.core.DeviceDispatchBlock
import io.zer0.muse.automation.core.DeviceDispatchDenied
import io.zer0.muse.automation.core.ScreenAutomationAuthorization
import io.zer0.muse.automation.core.checkDeviceAutomationDispatch
import io.zer0.muse.automation.core.isScreenAutomationTool
import io.zer0.muse.workspace.WorkspaceSessionBindingStore
import io.zer0.muse.workspace.WorkspaceToolScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Phase 5-H: 工具注册表(简化版 MCP 框架)。
 *
 * Phase 7 扩展:接入 LLM function calling —
 *  - [listToolsAsToolDefinitions] 生成 OpenAI 兼容的 ToolDefinition 列表
 *  - [executeFromJson] 从 LLM 返回的 arguments JSON 字符串执行工具
 *
 * Phase 8.8 扩展:
 *  - 改为动态注册(mutableMap + [register] API),支持运行时增删工具
 *  - 内置 7 个本地工具(本地工具 7 件套,无 QuickJS):
 *    1. get_current_time — 获取当前时间(支持时区参数)
 *    2. calculator — 简易计算器(四则运算)
 *    3. echo — 回显(测试用)
 *    4. clipboard_read — 读取系统剪贴板
 *    5. clipboard_write — 写入系统剪贴板
 *    6. screen_time — 获取今日屏幕使用时间统计(UsageStatsManager)
 *    7. calendar_today — 获取今日日历事件(CalendarContract)
 *  - 手机端工具(10 个,Android 系统 API):
 *    8. set_alarm — 设置闹钟(AlarmClock,支持每周重复)
 *    9. set_timer — 设置倒计时(AlarmClock)
 *    10. open_app — 打开应用(PackageManager,支持 Deep Link)
 *    11. share_text — 分享文本(ACTION_SEND)
 *    12. get_location — 获取粗略位置(LocationManager,需 ACCESS_COARSE_LOCATION)
 *    13. get_device_info — 获取设备信息(Build/BatteryManager)
 *    14. get_contacts_count — 联系人数量(ContactsContract,需 READ_CONTACTS)
 *    15. get_contacts_list — 联系人列表(增强版,需 READ_CONTACTS)
 *    16. send_sms — 发送短信(SmsManager,需 SEND_SMS)
 *    17. add_contact — 新建联系人(Intent.ACTION_INSERT)
 *  - 系统控制与邮件工具(5 个):
 *    18. open_system_setting — 打开系统设置页(支持 wifi/bluetooth/display 等分类)
 *    19. toggle_wifi — 开关 WiFi(Android 10+ 跳设置页,可读状态)
 *    20. toggle_bluetooth — 开关蓝牙(可读状态/关闭/跳设置页开启)
 *    21. send_email — 发送邮件(ACTION_SENDTO 打开邮件应用)
 *    22. get_battery_info — 获取电池信息(电量/充电状态)
 *  - [listToolsAsToolDefinitions] 支持 [enabledToolIds] 参数按 Assistant 过滤
 *
 * MCP 协议对标:
 *  - tools/list: [listTools] / [listToolsAsToolDefinitions]
 *  - tools/call: [execute] / [executeFromJson]
 *  - 后续扩展:从配置加载外部 MCP server(stdio/sse,Phase 9)
 *
 * @param context 应用 Context(用于需要系统服务的工具:Clipboard/UsageStats/Calendar)
 */
class ToolRegistry(
    private val context: Context,
    private val browserManager: BrowserManager? = null,
    private val screenAutomationEnabled: suspend () -> Boolean = { true },
    private val screenAutomationAuthorization: (suspend () -> ScreenAutomationAuthorization)? = null,
    private val browserRegistry: BrowserManagerRegistry = BrowserManagerRegistry(context),
) {
    private val workspaceBindings by lazy { WorkspaceSessionBindingStore(context.applicationContext) }

    internal suspend fun hasDirectoryBinding(sessionId: String?): Boolean =
        !sessionId.isNullOrBlank() && workspaceBindings.allowedMountIds(sessionId) != null

    data class McpToolOrigin(
        val serverId: String,
        val toolName: String,
        val description: String,
        val requiresFreshApproval: Boolean = false,
    )

    internal fun requiresFreshMcpApproval(name: String): Boolean = registrations[name]?.definition?.mcpOrigin?.requiresFreshApproval == true

    /** 工具定义(UI 展示用,parameters 是参数名 → 描述)。
     *
     * v1.???: 新增 [parameterTypes] 支持为每个参数指定 JSON Schema type,解决
     * execute_javascript 的 timeout_ms 等数字/布尔参数被 LLM 误传为 string 的问题。
     * 未指定时默认 type=string,保持与旧 [parameters] 行为的兼容性。
     */
    data class ToolDef(
        val name: String,
        val description: String,
        val parameters: Map<String, String>, // 参数名 → 描述
        /** 是否必填。 */
        val required: Set<String> = emptySet(),
        /** 工具分类(用于 UI 分组展示):built-in / local / mcp。 */
        val category: String = "built-in",
        /** 参数名 → JSON Schema type(如 integer / boolean),未指定默认 string。 */
        val parameterTypes: Map<String, String> = emptyMap(),
        /** 工具风险等级,用于会话权限体系。无缺省值:每个构造点必须显式声明,漏写即编译失败。 */
        val riskLevel: ToolRiskLevel,
        /** 原始 JSON Schema。MCP 工具使用此字段保留嵌套对象、数组、枚举等完整结构。 */
        val rawParametersJsonSchema: String? = null,
        /** 参数名 → 允许的枚举值集合，序列化时生成标准 JSON Schema `enum`。 */
        val parameterEnums: Map<String, List<String>> = emptyMap(),
        /** 参数名 → 自定义 JSON Schema 属性对象（如 array items / nested object / bounds）。 */
        val parameterSchemas: Map<String, JsonObject> = emptyMap(),
        /** 为 true 时仅保留执行兼容，不暴露给模型 tools schema 或设置清单。 */
        val hiddenFromSchema: Boolean = false,
        val mcpOrigin: McpToolOrigin? = null,
    )

    /**
     * 工具执行函数:参数 map → 结果字符串。
     *
     * v1.134 P0-3: 改为 suspend 函数类型,消除 McpRegistry 的 runBlocking 反模式。
     * 内置工具大多是同步 IO(ContentResolver 查询 / LocationManager 读取等),
     * 加 suspend 关键字不影响内部实现,只是让方法引用类型匹配;
     * MCP 远程调用可直接在协程上下文中执行,超时用 withTimeoutOrNull 替代线程池超时。
     */
    private typealias ToolFn = suspend (Map<String, String>) -> String

    /** 需要宿主会话边界的工具，context 由执行链路注入，模型不能伪造。 */
    typealias ContextToolFn = suspend (Map<String, String>, ToolExecutionContext) -> String

    /** Outcome 版上下文工具：既要结构化返回，也要宿主上下文（如进度回调）。 */
    // 上下文**可空**：ChannelAutoReply / MiniPhone / ScheduledTask / Subagent 等宿主
    // 调用 executeFromJson 时不带上下文。强制要求会让 ui_agent 在那些宿主里直接失败。
    // 需要 scope 语义的工具请用 registerWithContext（那条通道仍然强制要求上下文）。
    typealias OutcomeContextFn = suspend (Map<String, String>, ToolExecutionContext?) -> ToolOutcome

    /** v1.0.53: 结构化结果执行函数(返回 [ToolOutcome])。 */
    private typealias ToolOutcomeFn = suspend (Map<String, String>) -> ToolOutcome

    /** MCP/JSON 工具执行函数,保留数字、布尔、数组和对象参数的原始类型。 */
    internal typealias JsonToolFn = suspend (JsonObject) -> String
    private typealias ScopedJsonToolFn = suspend (JsonObject, ToolExecutionContext?) -> String

    // M-TR2: 改用 ConcurrentHashMap,保证 register/unregister/execute 并发安全
    private val tools = ConcurrentHashMap<String, ToolFn>()
    internal fun memoryReceipts() = MemoryReceipts(context)

    internal var memoryFacts: MemoryFactTools? = null
        private set

    internal fun registerMemoryFacts(useCases: io.zer0.memory.runtime.MemoryUseCases) {
        val actions = MemoryFactTools(useCases)
        memoryFacts = actions
        (MemoryActions.definitions() + DeleteMemoryTool.toolDef()).forEach { definition ->
            registerWithContext(definition) { args, execution -> actions.execute(definition.name, args, execution) }
        }
    }

    private val contextTools = ConcurrentHashMap<String, ContextToolFn>()
    private val outcomeContextTools = ConcurrentHashMap<String, OutcomeContextFn>()

    // v1.0.53: 结构化结果工具通道(优先于 [tools] 查找)
    private val outcomeTools = ConcurrentHashMap<String, ToolOutcomeFn>()
    private val jsonTools = ConcurrentHashMap<String, ScopedJsonToolFn>()
    private val toolDefs = ConcurrentHashMap<String, ToolDef>()

    private class Handlers(
        val context: ContextToolFn?,
        val outcomeContext: OutcomeContextFn?,
        val outcome: ToolOutcomeFn?,
        val plain: ToolFn?,
    )

    /** A full device task must not interleave with another screen/device action from another session. */
    private val deviceInteractionMutex = Mutex()
    private val _revision = MutableStateFlow(0L)

    /**
     * v2.6.2（工具审计）: 注册/注销串行锁。
     *
     * 各 register / unregister 同时改多个 map（tools/contextTools/outcomeTools/jsonTools/toolDefs）
     * 与 _revision；无锁时执行线程可能看到“定义已换、旧 handler 还在”的中间状态，
     * _revision 的非原子递增也可能丢递增。所有写路径共用此锁。
     */
    private val registerLock = Any()

    private fun bumpRevision() {
        _revision.value = _revision.value + 1
    }

    class Registration internal constructor(internal val definition: ToolDef)

    private val registrations = ConcurrentHashMap<String, Registration>()

    private fun installDefinition(def: ToolDef) {
        toolDefs[def.name] = def
        synchronized(visibilityLock) {
            if (registrations.put(def.name, Registration(def)) != null) {
                SessionToolLoadRegistry.unregisterTool(def.name)
            }
        }
        bumpRevision()
    }

    internal data class RegisteredDefinitions(
        val definitions: List<ToolDefinition>,
        val registrations: Map<String, Registration>,
    )

    internal fun captureDefinitions(includeAppUiVisibility: Boolean = false): RegisteredDefinitions = synchronized(registerLock) {
        val definitions = listToolsAsToolDefinitions(includeAppUiVisibility = includeAppUiVisibility)
        RegisteredDefinitions(definitions, registrations.toMap())
    }

    internal fun registrationIsCurrent(name: String, expected: Registration): Boolean = registrations[name] === expected

    @Volatile
    internal var catalogPolicy: (suspend (String?) -> ToolSchemaRules.Criteria)? = null
    // 定义缓存与注册表共用锁，避免在换路由时捕获混合快照。
    private var definitionsRevision = Long.MIN_VALUE
    private var definitionsAll: List<ToolDefinition> = emptyList()
    private var definitionsPublic: List<ToolDefinition> = emptyList()
    private val definitionsByFilter = LinkedHashMap<DefinitionFilter, List<ToolDefinition>>()

    /** 过滤缓存键：名称列表相同但界面工具可见性不同时必须分开缓存。 */
    private data class DefinitionFilter(val enabledToolIds: List<String>, val includeAppUiVisibility: Boolean)

    /** 动态工具注册/注销版本，供工具页和请求组装器订阅刷新。 */
    val revision: StateFlow<Long> = _revision.asStateFlow()

    /**
     * v2.x: 运行环境授权状态提供器(由 AutomationInitializer 注入;null = 未接线,跳过权限预检)。
     */
    @Volatile
    var permissionStatusProvider: (() -> ToolPermissionStatus)? = null
    internal var toolAlertAvailable: ((io.zer0.muse.notification.ToolAlertPriority) -> Boolean)? = null
    internal var catalogChecks: (suspend (Map<String, io.zer0.muse.data.skill.SkillEntity>, Set<String>) -> CatalogChecks)? = null
    internal var catalogPermissions: (() -> Map<ToolRequirements.Channel, Boolean>)? = null

    /**
     * v2.x 工具瘦身阶段4:技能发现通道。
     *
     * 技能在 [ToolCategories] 里没有分类，默认与 OPTIONAL 同口径收窄（见
     * [ToolExposurePolicy.filterToolsForRequest]）；因此 [FindToolsTool] 必须能把
     * 技能也搜出来并装载，否则收窄 = 功能回退。
     *
     * v2.5.9: 从"单个全局提供器"改为**按会话存放**。技能集合随助手/会话绑定变化，
     * 用单一全局字段会在会话交错时互相覆盖，导致 find_tools 检索到别的会话的技能。
     */
    private val searchableSkillsBySession =
        java.util.concurrent.ConcurrentHashMap<String, List<ToolDef>>()

    /** 登记某会话可检索的技能目录（组装层在每轮开始时调用）。 */
    fun setSearchableSkills(sessionId: String?, skills: List<ToolDef>) {
        val key = sessionId?.takeIf { it.isNotBlank() } ?: return
        if (skills.isEmpty()) searchableSkillsBySession.remove(key) else searchableSkillsBySession[key] = skills
    }

    /** 读取某会话可检索的技能目录（无记录时为空）。 */
    fun searchableSkills(sessionId: String?): List<ToolDef> = sessionId?.let { searchableSkillsBySession[it] }.orEmpty()

    /** 清除某会话的技能目录（会话结束时调用，防残留）。 */
    fun clearSearchableSkills(sessionId: String?) {
        val key = sessionId?.takeIf { it.isNotBlank() } ?: return
        searchableSkillsBySession.keys
            .filter { it == key || it.startsWith("$key${TOOL_SCOPE_SEPARATOR}") }
            .forEach { searchableSkillsBySession.remove(it) }
    }

    /**
     * v2.6.1: 按会话登记的“助手工具配置内”本地工具名集。
     *
     * ## 为什么需要它
     *
     * [FindToolsTool] 原来搜的是 [listTools] 全量注册表，与助手白名单（toolIdsJson）
     * 完全脱节。当助手白名单是收窄的子集时，find_tools 能搜到并回“now available
     * from your next call”，但该工具在 ChatStreamCoordinator.resolveToolsAndModel
     * 的白名单过滤阶段就被裁掉（而那里不看 [SessionToolLoadRegistry]），
     * 下一轮调用只会得到 `tool 'X' is not exposed in this turn` —— 一句空头支票。
     * 登记白名单后，find_tools 只装载真正能进 schema 的工具。
     *
     * null（未登记，例如子代理等旧路径）= 不作限制，保持向后兼容。
     */
    private data class Visibility(
        val names: Set<String>,
        val criteria: ToolSchemaRules.Criteria,
        val registrations: Map<String, Registration>,
        val skills: Map<String, io.zer0.muse.data.skill.SkillEntity>,
        val searchableSkills: List<ToolDef>?,
        val sessionSelections: Map<String, Long>,
    )
    private var selectionRevision = 0L
    private val visibleToolsBySession = ConcurrentHashMap<String, Visibility>()
    private val visibilityLock = Any()

    fun setVisibleTools(
        sessionId: String?,
        names: Set<String>,
        criteria: ToolSchemaRules.Criteria = ToolSchemaRules.Criteria(),
        snapshot: ToolRouteSnapshot? = null,
    ) {
        val key = sessionId?.takeIf { it.isNotBlank() } ?: return
        val bindings = snapshot?.registrations ?: registrations.filterKeys { it in names }
        val skills = snapshot?.routes.orEmpty().mapNotNull { (name, route) ->
            (route as? ToolRouteSnapshot.Route.Skill)?.let { name to it.skill }
        }.toMap()
        val searchable = snapshot?.let {
            skills.values.map { skill ->
                ToolDef(skill.id, skill.description, emptyMap(), category = "skill", riskLevel = ToolRiskLevel.NORMAL)
            }
        }
        synchronized(visibilityLock) {
            val previous = visibleToolsBySession[key]
            val retained = when {
                previous == null -> if (snapshot == null && criteria.assistantId == null) names else emptySet()
                previous.criteria.assistantId != criteria.assistantId ||
                    previous.criteria.assistantCreatedAt != criteria.assistantCreatedAt -> emptySet()
                else -> names.filterTo(mutableSetOf()) { name ->
                    name in previous.names && previous.registrations[name] === bindings[name] &&
                        previous.skills[name] == skills[name]
                }
            }
            val selections = names.filter { bindings[it]?.definition?.mcpOrigin != null }.associateWith { name ->
                previous?.sessionSelections?.get(name)?.takeIf { name in retained } ?: ++selectionRevision
            }
            visibleToolsBySession[key] = Visibility(names.toSet(), criteria, bindings, skills, searchable, selections)
            SessionToolLoadRegistry.retain(key, retained)
        }
    }

    fun visibleTools(sessionId: String?): Set<String>? = sessionId?.let { visibleToolsBySession[it]?.names }

    internal fun visibilityCriteria(sessionId: String?): ToolSchemaRules.Criteria? = sessionId?.let { visibleToolsBySession[it]?.criteria }

    internal data class ToolCatalog(
        val definitions: List<ToolDef>,
        val criteria: ToolSchemaRules.Criteria?,
        val loaded: Set<String>,
        val registered: Map<String, ToolDef>,
        val skills: Map<String, io.zer0.muse.data.skill.SkillEntity>,
        val offered: Set<String>?,
        private val load: (Collection<ToolDef>) -> Set<String>,
    ) {
        fun loadMatches(definitions: Collection<ToolDef>): Set<String> = load(definitions)
    }

    internal suspend fun toolCatalog(execution: ToolExecutionContext): ToolCatalog? {
        val key = toolScopeKey(execution.sessionId, execution)
        val visibility = key?.let { visibleToolsBySession[it] }
        val task = !execution.taskId.isNullOrBlank()
        if ((task && visibility == null) || (!task && execution.isSubagentContext)) return null
        if (visibility?.criteria?.assistantId?.let { it != execution.assistantId } == true) return null
        val current = catalogPolicy?.invoke(execution.assistantId)
        if (visibility != null && !sameAssistant(visibility.criteria, current)) return null
        val criteria = visibility?.criteria?.let { saved ->
            saved.copy(deniedToolNames = saved.deniedToolNames + current?.deniedToolNames.orEmpty())
        }
        val names = visibility?.names
        // 执行端以当前助手策略为准，同时保留登记时的会话技能收窄（只收窄，不扩大）。
        val skillCriteria = ToolSchemaRules.applySavedSessionSkills(current ?: ToolSchemaRules.Criteria(), visibility?.criteria)
        val sources = synchronized(registerLock) { registrations.toMap() }
        val skills = (visibility?.searchableSkills ?: searchableSkills(key)).filter { skill ->
            skill.name !in criteria?.deniedToolNames.orEmpty() && (names == null || skill.name in names) &&
                ToolSchemaRules.skillSelected(skill.name, sources.keys, skillCriteria)
        }
        val registered = sources.mapValues { it.value.definition }
        val locals = registered.values.filter { def ->
            val name = def.name
            !def.hiddenFromSchema && name !in criteria?.deniedToolNames.orEmpty() && (visibility == null ||
                (name in visibility.names && visibility.registrations[name] === sources[name])) &&
                (current == null || ToolSchemaRules.localSelected(name, current.copy(allowsAppUiVisibility = true)))
        }
        val definitions = (locals + skills).distinctBy { it.name }
        val liveNames = definitions.mapTo(mutableSetOf()) { it.name }
        val loaded = synchronized(visibilityLock) {
            if (key == null) return@synchronized emptySet()
            if (visibleToolsBySession[key] !== visibility) return null
            SessionToolLoadRegistry.retain(key, liveNames)
            SessionToolLoadRegistry.loadedFor(key)
        }
        val scopedSkills = visibility?.skills.orEmpty().filterKeys { it in liveNames }
        return ToolCatalog(definitions, criteria, loaded, registered, scopedSkills, execution.offeredToolNames) { matches ->
            synchronized(visibilityLock) {
                if (key == null || visibleToolsBySession[key] !== visibility) return@synchronized emptySet()
                val matchingNames = matches.filter { candidate ->
                    candidate.name in liveNames &&
                        if (candidate.category == "skill") (visibility?.searchableSkills ?: searchableSkills(key))
                            .any { it === candidate }
                        else findCatalogTool(candidate.name) === candidate &&
                            registrations[candidate.name] === sources[candidate.name]
                }.map { it.name }
                SessionToolLoadRegistry.markLoaded(key, matchingNames)
                SessionToolLoadRegistry.loadedFor(key).intersect(matchingNames.toSet())
            }
        }
    }

    private fun sameAssistant(previous: ToolSchemaRules.Criteria, current: ToolSchemaRules.Criteria?): Boolean =
        previous.assistantCreatedAt == null || current == null || previous.assistantCreatedAt == current.assistantCreatedAt

    internal suspend fun activeRequestTools(
        snapshot: ToolRouteSnapshot,
        definitions: List<ToolDefinition>,
        execution: ToolExecutionContext?,
    ): List<ToolDefinition> {
        val access = execution?.let { catalogPolicy?.invoke(it.assistantId) }
        val key = toolScopeKey(execution?.sessionId, execution)
        val directoryRestricted = hasDirectoryBinding(execution?.sessionId)
        return synchronized(visibilityLock) {
            val active = definitions.filter {
                currentSnapshotRoute(snapshot, it.name, execution, access) &&
                    WorkspaceToolScope.refusalForBoundDirectory(it.name, directoryRestricted) == null
            }
            val selected = key?.let { visibleToolsBySession[it] }
            if (key != null && selected != null && selected.criteria.assistantId == execution?.assistantId) {
                SessionToolLoadRegistry.retain(key, active.mapTo(mutableSetOf()) { it.name })
                if (access != null) {
                    val stillSelected = selected.sessionSelections.filterKeys { ToolSchemaRules.localSelected(it, access) }
                    if (stillSelected.size != selected.sessionSelections.size) {
                        visibleToolsBySession[key] = selected.copy(sessionSelections = stillSelected)
                    }
                }
            }
            active
        }
    }

    internal suspend fun currentSnapshotRoute(snapshot: ToolRouteSnapshot, name: String, execution: ToolExecutionContext?): Boolean =
        currentSnapshotRoute(snapshot, name, execution, execution?.let { catalogPolicy?.invoke(it.assistantId) })

    private fun currentSnapshotRoute(
        snapshot: ToolRouteSnapshot,
        name: String,
        execution: ToolExecutionContext?,
        access: ToolSchemaRules.Criteria?,
    ): Boolean {
        val route = snapshot.routeFor(name) ?: return false
        val key = toolScopeKey(execution?.sessionId, execution)
        val visible = key?.let { visibleToolsBySession[it] }
        if (visible == null && !execution?.taskId.isNullOrBlank()) return false
        if (visible != null && (name !in visible.names ||
                visible.criteria.assistantId?.let { it != execution?.assistantId } == true ||
                !sameAssistant(visible.criteria, access))) return false
        return when (route) {
            ToolRouteSnapshot.Route.Local -> {
                val registration = snapshot.registrations[name]
                (registration == null || registrationIsCurrent(name, registration)) &&
                    (visible == null || registration == null || visible.registrations[name] === registration) &&
                    (access == null || ToolSchemaRules.localSelected(name, access.copy(allowsAppUiVisibility = true)))
            }
            is ToolRouteSnapshot.Route.Skill -> (visible == null || visible.skills[name] == route.skill) &&
                (access == null || ToolSchemaRules.skillSelected(
                    name,
                    registrations.keys,
                    ToolSchemaRules.applySavedSessionSkills(access, visible?.criteria),
                ))
        }
    }

    fun clearVisibleTools(sessionId: String?) {
        val key = sessionId?.takeIf { it.isNotBlank() } ?: return
        synchronized(visibilityLock) {
            visibleToolsBySession.keys
                .filter { it == key || it.startsWith("$key${TOOL_SCOPE_SEPARATOR}") }
                .forEach { visibleToolsBySession.remove(it) }
            SessionToolLoadRegistry.clear(key)
        }
    }

    internal data class SessionGrant(
        val assistantId: String?,
        val assistantCreatedAt: Long?,
        val registration: Registration,
        val selectionRevision: Long,
    )

    internal fun sessionGrant(sessionId: String, toolName: String): SessionGrant? {
        val visibility = visibleToolsBySession[sessionId] ?: return null
        val registration = visibility.registrations[toolName] ?: return null
        if (toolName !in visibility.names || !registrationIsCurrent(toolName, registration)) return null
        val selection = visibility.sessionSelections[toolName] ?: return null
        return SessionGrant(visibility.criteria.assistantId, visibility.criteria.assistantCreatedAt, registration, selection)
    }

    internal fun requestLoadedTools(snapshot: ToolRouteSnapshot, execution: ToolExecutionContext?): Set<String> {
        val key = toolScopeKey(execution?.sessionId, execution) ?: return emptySet()
        return synchronized(visibilityLock) {
            SessionToolLoadRegistry.loadedFor(key).filterTo(mutableSetOf()) {
                currentSnapshotRoute(snapshot, it, execution, null)
            }
        }
    }

    /**
     * 三档工具计数的统一入口（口径见 [ToolCounts]，规则见 [ToolSchemaRules]）。
     *
     * 启动日志、提示词工具索引、find_tools 头部计数都从这里取数：三个数各自对应
     * 一层真实消费面，不再各写一套筛选实现。
     */
    fun countTools(
        sessionId: String?,
        criteria: ToolSchemaRules.Criteria = ToolSchemaRules.Criteria(),
        enabledSkills: List<io.zer0.muse.data.skill.SkillEntity> = emptyList(),
    ): ToolCounts = ToolCounter.compute(
        ToolCounter.Input(
            localToolDefs = listToolsAsToolDefinitions(),
            registeredTools = listTools(),
            sessionSkillDefs = searchableSkills(sessionId),
            sessionVisibleNames = visibleTools(sessionId),
            enabledSkills = enabledSkills,
            criteria = criteria,
        ),
    )

    // v1.136: 定时提醒、资源库
    // v1.0.17: 快速记录改用 Room(MuseDb.get(context).quickNoteDao()),不再持有 QuickNoteStore

    init {
        // 注册内置 7 件套
        // JS 沙盒:让 AI 能执行 JavaScript 代码(数学计算/数据处理/简单算法)
        // 底层用 WebView 的 V8 引擎,不新增大型依赖
        registerOutcome(CodeExecutionTool.toolDef()) { args ->
            scriptToolOutcome(CodeExecutionTool.executeFromArgs(args, context))
        }

        // P1-C: Node 脚本执行(内置 Node 运行时,完整能力;高风险同 execute_javascript)
        registerOutcomeWithContext(NodeScriptTool.toolDef()) { args, executionContext ->
            scriptToolOutcome(
                NodeScriptTool.execute(
                    context,
                    args,
                    executionContext?.onRemoteExecStarted,
                    executionContext?.sessionId,
                    executionContext?.executionTarget,
                    executionContext?.taskId,
                    executionContext?.resourceScope,
                ),
            )
        }

        BrowserAutomationTool.toolDefs().forEach { def ->
            registerOutcomeWithContext(def) { args, execution ->
                val id = execution?.sessionId?.takeIf { it.isNotBlank() }
                // 无宿主会话的单次任务不能继承其他任务的页面。
                val manager = id?.let(browserRegistry::getForSession) ?: browserManager ?: BrowserManager(context)
                try {
                    ToolOutcome.ok(BrowserAutomationTool.executeFromArgs(
                        def.name, args, manager,
                        observation = kotlinx.coroutines.currentCoroutineContext()[RunningToolReply.AttemptKey],
                    ))
                } finally {
                    if (id == null && browserManager == null) manager.close()
                }
            }
        }
    }

    private fun rejectGenericRegistration(def: ToolDef): Boolean =
        def.name == "mcp_login" || def.mcpOrigin?.requiresFreshApproval == true ||
            def.mcpOrigin != null && def.name in MemoryActions.all

    /**
     * Phase 8.8: 注册工具(动态扩展点,后续 MCP server 加载用)。
     * @param def 工具定义
     * @param fn 执行函数
     */
    fun register(def: ToolDef, fn: ToolFn) {
        if (rejectGenericRegistration(def)) return
        synchronized(registerLock) {
            tools[def.name] = fn
            contextTools.remove(def.name)
            outcomeContextTools.remove(def.name)
            outcomeTools.remove(def.name)
            jsonTools.remove(def.name)
            installDefinition(def)
        }
    }

    /** Outcome + 上下文版注册：结构化返回，同时能拿到宿主上下文（进度回调等）。 */
    fun registerOutcomeWithContext(def: ToolDef, fn: OutcomeContextFn) {
        if (rejectGenericRegistration(def)) return
        synchronized(registerLock) {
            outcomeContextTools[def.name] = fn
            tools.remove(def.name)
            contextTools.remove(def.name)
            outcomeTools.remove(def.name)
            jsonTools.remove(def.name)
            installDefinition(def)
        }
    }

    /** 注册需要宿主会话 scope/space 边界的工具。 */
    fun registerWithContext(def: ToolDef, fn: ContextToolFn) {
        if (rejectGenericRegistration(def)) return
        synchronized(registerLock) {
            contextTools[def.name] = fn
            tools.remove(def.name)
            outcomeContextTools.remove(def.name)
            outcomeTools.remove(def.name)
            jsonTools.remove(def.name)
            installDefinition(def)
        }
    }

    /**
     * v1.0.53: 注册结构化结果工具(返回 [ToolOutcome])。
     * 优先于旧 String 通道;同名的 String 注册会覆盖回旧通道。
     */
    fun registerOutcome(def: ToolDef, fn: ToolOutcomeFn) {
        if (rejectGenericRegistration(def)) return
        synchronized(registerLock) {
            outcomeTools[def.name] = fn
            tools.remove(def.name)
            contextTools.remove(def.name)
            outcomeContextTools.remove(def.name)
            jsonTools.remove(def.name)
            installDefinition(def)
        }
    }

    /**
     * 注册保留原始 JSON 参数的工具。
     *
     * MCP 的 inputSchema 允许 number / boolean / array / object 参数;
     * 普通 [ToolFn] 为兼容内置工具会把参数压成 String,因此 MCP 工具必须走此通道。
     */
    internal fun registerJson(def: ToolDef, fn: JsonToolFn): Boolean = registerScopedJson(def) { args, _ -> fn(args) }

    internal fun registerScopedJson(def: ToolDef, fn: suspend (JsonObject, ToolExecutionContext?) -> String): Boolean =
        def.name != "mcp_login" && installScopedJson(def, fn)

    internal fun registerMcpLogin(def: ToolDef, fn: suspend (JsonObject, ToolExecutionContext?) -> String): Boolean =
        def.name == "mcp_login" && def.category == "mcp" && def.mcpOrigin == null &&
            def.riskLevel == ToolRiskLevel.SAFE && def.rawParametersJsonSchema == null &&
            def.parameters.keys.all { it == "server_id" } && def.required.isEmpty() && installScopedJson(def, fn)

    private fun installScopedJson(def: ToolDef, fn: ScopedJsonToolFn): Boolean {
        synchronized(registerLock) {
            if (def.name in MemoryActions.all) return false
            val previous = toolDefs[def.name]
            if (def.name == "mcp_login" && previous != null) return false
            if (def.mcpOrigin != null && previous != null &&
                (
                    previous.mcpOrigin?.serverId != def.mcpOrigin.serverId ||
                        previous.mcpOrigin?.toolName != def.mcpOrigin.toolName
                    )
            ) {
                return false
            }
            jsonTools[def.name] = fn
            tools.remove(def.name)
            contextTools.remove(def.name)
            outcomeContextTools.remove(def.name)
            outcomeTools.remove(def.name)
            installDefinition(def)
            return true
        }
    }

    internal fun unregisterMcpTools(serverId: String) = synchronized(registerLock) {
        toolDefs.values.filter { it.mcpOrigin?.serverId == serverId }
            .forEach { unregister(it.name) }
    }

    /** 注销工具。 */
    fun unregister(name: String) {
        synchronized(registerLock) {
            tools.remove(name)
            contextTools.remove(name)
            outcomeContextTools.remove(name)
            outcomeTools.remove(name)
            jsonTools.remove(name)
            toolDefs.remove(name)
            synchronized(visibilityLock) {
                registrations.remove(name)
                SessionToolLoadRegistry.unregisterTool(name)
            }
            bumpRevision()
        }
    }

    // v1.0.53: 工具分类注册表校验 — 每个内置工具必须有分类
    // 只检查 category="built-in"(MCP/插件工具豁免);debug 构建缺失时抛异常,release 仅记日志。
    // 注意:不能在 ToolRegistry.init 里跑 —— 那时各 Registrar 还没注册,只能看到本类自带的
    // 少量工具,断言为空(自名单漏登记 20+ 个工具也没人发现)。
    // 由 [ToolRegistrarBootstrapper.init](所有 Registrar 实例化之后)调用。
    fun assertBuiltInCategoryCoverage() {
        val builtInNames = toolDefs.values.filter { it.category == "built-in" }.map { it.name }.toSet()
        val uncovered = ToolCategories.assertCoverage(builtInNames)
        if (uncovered.isNotEmpty()) {
            val msg = "内置工具分类注册表缺失: ${uncovered.joinToString(", ")} (见 ToolCategories.kt)"
            if (io.zer0.muse.BuildConfig.DEBUG) {
                throw IllegalStateException(msg)
            } else {
                Logger.w("ToolRegistry", msg)
            }
        }
    }

    /** 列出所有已注册工具(对标 MCP tools/list；包含仅兼容执行的隐藏别名)。 */
    fun listTools(): List<ToolDef> = toolDefs.values.toList()

    internal fun defaultAssistantToolIds(): List<String> = listTools()
        .filter {
            !it.hiddenFromSchema && it.mcpOrigin == null &&
                (it.category == "built-in" || it.name == "mcp_login" && it.category == "mcp")
        }
        .map { it.name }
        .sorted()

    internal fun appUiApprovalText(change: AppUiVisibilityTool.Change): String? =
        AppUiVisibilityTool.approvalText(context, change)

    internal fun findCatalogTool(name: String): ToolDef? = toolDefs[name]?.takeUnless { it.hiddenFromSchema }

    /**
     * 获取指定工具的风险等级,未注册时返回 null。
     *
     * 供 [ToolPermissionResolver] 结合会话权限模式判断是否需要审批。
     */
    fun getToolRiskLevel(name: String): ToolRiskLevel? = toolDefs[name]?.riskLevel

    /**
     * Phase 8.8: 按工具 id 列表过滤(为 Assistant 绑定工具子集用)。
     * @param enabledToolIds 启用的工具 id 列表;null 或空列表表示全部启用
     */
    fun listTools(enabledToolIds: List<String>? = null): List<ToolDef> {
        val all = toolDefs.values.toList()
        if (enabledToolIds.isNullOrEmpty()) return all
        return all.filter { it.name in enabledToolIds }
    }

    /**
     * Phase 7: 生成 OpenAI 兼容的 ToolDefinition 列表(供 ChatService.streamChat(tools=...) 使用)。
     * Phase 8.8: 支持 [enabledToolIds] 按 Assistant 过滤。
     * 把 [ToolDef.parameters](参数名 → 描述) 转换为 JSON Schema 字符串。
     *
     * ## 为什么带缓存
     *
     * 重建一次全量定义并不便宜：带 `rawParametersJsonSchema` 的工具要被
     * `decodeFromString` 两次（一次校验、一次取值）再 `encodeToString` 回字符串，
     * 其余工具走 `buildJsonObject` 逐参数拼。而这条路径的调用频率远超直觉：
     * 每次工具调用前的能力校验（`ToolRouteExecutionGuard.validateLocal`）、每轮请求
     * 组装（两次）、定时任务、渠道自动回复、提示词里的工具计数都会调它 ——
     * 等于「每调一次工具就付一遍全量 100+ 工具的定义重建代价」。
     *
     * 缓存按注册表版本号失效；过滤结果按工具名称列表和界面工具可见性缓存。
     * 版本号变了才重建，过滤结果另存一份并按数量上限淘汰。
     *
     * @param enabledToolIds 启用的工具 id 列表;null 或空列表表示全部启用
     */
    fun listToolsAsToolDefinitions(
        enabledToolIds: List<String>? = null,
        includeAppUiVisibility: Boolean = false,
    ): List<ToolDefinition> = synchronized(registerLock) {
        val revision = _revision.value
        if (definitionsRevision != revision) {
            definitionsAll = buildToolDefinitions()
            definitionsPublic = definitionsAll.filterNot { it.name == AppUiVisibilityTool.NAME }
            definitionsRevision = revision
            definitionsByFilter.clear()
        }
        val available = if (includeAppUiVisibility) definitionsAll else definitionsPublic
        if (enabledToolIds.isNullOrEmpty()) return@synchronized available

        val filter = DefinitionFilter(enabledToolIds.toList(), includeAppUiVisibility)
        definitionsByFilter.getOrPut(filter) {
            if (definitionsByFilter.size >= MAX_FILTERED_DEFINITIONS) definitionsByFilter.clear()
            available.filter { it.name in filter.enabledToolIds }
        }
    }

    /** 全量重建 [ToolDefinition] 列表（缓存未命中时才走；自动过滤 hiddenFromSchema 兼容别名）。 */
    private fun buildToolDefinitions(): List<ToolDefinition> = listTools()
        .filter { !it.hiddenFromSchema }
        .map { def ->
            val schema =
                def.rawParametersJsonSchema
                    ?.takeIf { raw -> runCatching { AppJson.decodeFromString(JsonObject.serializer(), raw) }.isSuccess }
                    ?.let { raw -> AppJson.decodeFromString(JsonObject.serializer(), raw) }
                    ?: buildJsonObject {
                        put("type", "object")
                        put(
                            "properties",
                            buildJsonObject {
                                def.parameters.forEach { (name, desc) ->
                                    val customSchema = def.parameterSchemas[name]
                                    val enumValues = def.parameterEnums[name]
                                    put(
                                        name,
                                        buildJsonObject {
                                            if (customSchema != null) {
                                                customSchema.forEach { (k, v) -> put(k, v) }
                                                if (!customSchema.containsKey("description")) {
                                                    put("description", desc)
                                                }
                                            } else {
                                                put("type", def.parameterTypes[name] ?: "string")
                                                put("description", desc)
                                            }
                                            if (!enumValues.isNullOrEmpty() && customSchema?.containsKey("enum") != true) {
                                                put(
                                                    "enum",
                                                    kotlinx.serialization.json.JsonArray(enumValues.map { JsonPrimitive(it) }),
                                                )
                                            }
                                        },
                                    )
                                }
                            },
                        )
                        if (def.required.isNotEmpty()) {
                            put(
                                "required",
                                kotlinx.serialization.json.JsonArray(
                                    def.required.map { JsonPrimitive(it) },
                                ),
                            )
                        }
                    }
            ToolDefinition(
                name = def.name,
                description = def.description,
                parametersJsonSchema = AppJson.encodeToString(JsonObject.serializer(), schema),
            )
            // v1.0.4 修复 HTTP 400 "Tool names must be unique":
            // 防御性按 name 去重,即使 ToolRegistry 内部因多 Registrar 注册同名工具也能拦截。
        }.distinctBy { it.name }

    /**
     * 执行工具(对标 MCP tools/call)。
     *
     * v1.134 P0-3: 改为 suspend 函数,与 [ToolFn] 类型对齐。
     * 调用方无须再手动 withContext(Dispatchers.IO) 包裹(但保留也无害)。
     *
     * @param name 工具名
     * @param args 参数 map
     * @return 执行结果字符串;工具不存在或参数错误返回错误信息
     */
    suspend fun execute(name: String, args: Map<String, String>, cancellationToken: () -> Boolean = { false }): ToolOutcome =
        executeInternal(name, args, null, cancellationToken)

    /** 带宿主上下文执行工具；需要隔离边界的工具必须走此入口。 */
    suspend fun execute(
        name: String,
        args: Map<String, String>,
        executionContext: ToolExecutionContext,
        cancellationToken: () -> Boolean = { false },
    ): ToolOutcome = executeInternal(name, args, executionContext, cancellationToken)

    private suspend fun <T> withDeviceInteractionLock(name: String, block: suspend () -> T): T = if (requiresDeviceInteractionLock(name)) {
        deviceInteractionMutex.withLock { block() }
    } else {
        block()
    }

    internal suspend fun isScreenAutomationEnabled(): Boolean = screenAuthorization().enabled

    private suspend fun screenAuthorization(): ScreenAutomationAuthorization =
        screenAutomationAuthorization?.invoke() ?: ScreenAutomationAuthorization(screenAutomationEnabled(), 0L)

    internal suspend fun screenAutomationBlock(name: String): DeviceDispatchBlock? =
        DeviceDispatchBlock.SWITCH_OFF.takeIf { isScreenAutomationTool(name) && !isScreenAutomationEnabled() }

    private suspend fun withDeviceDispatch(
        name: String,
        executionContext: ToolExecutionContext?,
        block: suspend () -> ToolOutcome,
    ): ToolOutcome {
        val generation = VerificationPrivacy.generation
        if (VerificationPrivacy.active) return ToolOutcome.error(VerificationPrivacy.USER_ONLY)
        return withDevicePolicy(name, executionContext) {
            if (generation != VerificationPrivacy.generation) return@withDevicePolicy ToolOutcome.error(VerificationPrivacy.USER_ONLY)
            val result = block()
            if ((generation != VerificationPrivacy.generation && name != "mcp_login") ||
                VerificationPrivacy.sensitive(result.content) || VerificationPrivacy.sensitive(result.progressSummary.orEmpty())
            ) {
                ToolOutcome.error(VerificationPrivacy.USER_ONLY).copy(resultUnconfirmed = true)
            } else {
                result
            }
        }
    }

    private suspend fun withDevicePolicy(
        name: String,
        executionContext: ToolExecutionContext?,
        block: suspend () -> ToolOutcome,
    ): ToolOutcome {
        if (!isScreenAutomationTool(name)) return withDeviceInteractionLock(name, block)
        val admitted = screenAuthorization()
        if (!admitted.enabled) return DeviceDispatchDenied(DeviceDispatchBlock.SWITCH_OFF, 0).outcome()
        return withDeviceInteractionLock(name) {
            val autonomous = executionContext?.autonomousAccessibility
            val dispatch = DeviceAutomationDispatch(
                authorization = ::screenAuthorization,
                admittedRevocation = admitted.revocation,
                authorized = {
                    !VerificationPrivacy.active && executionContext?.mayExecute?.invoke() != false &&
                        autonomous?.isCurrent?.invoke() != false
                },
            )
            try {
                kotlinx.coroutines.withContext(dispatch) {
                    dispatch.check()
                    val result = block()
                    val usedDevice = dispatch.actionsStarted > 0 || AutonomousAccessibilityApproval.actionFor(name) == AutomationAction.READ_SCREEN
                    if (autonomous != null && usedDevice && !result.isError && ToolResultJudge.isSuccess(result.content)) {
                        kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                            resultOf { autonomous.recordSuccess() }.onError { _, error ->
                                Logger.w("ToolRegistry", "Unable to record completed autonomous accessibility action", error)
                            }
                        }
                    }
                    result
                }
            } catch (denied: DeviceDispatchDenied) {
                denied.outcome()
            }
        }
    }

    private suspend fun executeInternal(
        name: String,
        args: Map<String, String>,
        executionContext: ToolExecutionContext?,
        cancellationToken: () -> Boolean,
    ): ToolOutcome = withDeviceDispatch(name, executionContext) {
        if (args.any { (key, value) -> VerificationPrivacy.refuseTool("$key=$value") }) {
            return@withDeviceDispatch ToolOutcome.error(VerificationPrivacy.USER_ONLY)
        }
        if (name !in MemoryActions.all) {
            executeInternalUnlocked(name, args, executionContext, cancellationToken)
        } else if (executionContext == null) {
            ToolOutcome.error("Error: Conversation required.")
        } else {
            dispatchMemory(name, args, executionContext, cancellationToken)
        }
    }

    private suspend fun dispatchMemory(
        name: String,
        args: Map<String, String>,
        execution: ToolExecutionContext,
        cancelled: () -> Boolean,
    ): ToolOutcome {
        val denied = ToolOutcome.error("Error: Memory authorization changed. Verify the outcome before retrying.")
        val generation = VerificationPrivacy.generation
        val original = registrations[name] ?: return denied
        val key = toolScopeKey(execution.sessionId, execution)
        val saved = key?.let { visibleToolsBySession[it] }
        if (execution.isSubagentContext || execution.assistantId.isNullOrBlank() || execution.sessionId.isNullOrBlank()) return denied
        if ((name in MemoryActions.writes || catalogPolicy != null) && execution.mayExecute == null) return denied
        suspend fun current(): Boolean {
            if (cancelled() || generation != VerificationPrivacy.generation || VerificationPrivacy.active) return false
            if (!MemoryActions.canDispatch(name, execution)) return false
            if (!accessPermits(name, execution, saved)) return false
            return registrations[name] === original && key?.let { visibleToolsBySession[it] } === saved
        }
        return try {
            withMemoryExecutionGuard(::current) {
                executeInternalUnlocked(name, args, execution, cancelled)
            }
        } catch (rejected: FactToolException) {
            Logger.w("ToolRegistry", "Memory execution declined: " + rejected.code)
            denied
        }
    }

    private suspend fun accessPermits(name: String, execution: ToolExecutionContext, saved: Visibility?): Boolean {
        val active = catalogPolicy?.invoke(execution.assistantId)
        fun allowed(criteria: ToolSchemaRules.Criteria): Boolean =
            (criteria.assistantId == null || criteria.assistantId == execution.assistantId) &&
                ToolSchemaRules.localSelected(name, criteria)
        val selected = saved == null || (
            name in saved.names && saved.registrations[name] === registrations[name] &&
                sameAssistant(saved.criteria, active) && allowed(saved.criteria)
            )
        return selected && (active == null || allowed(active))
    }

    private suspend fun executeInternalUnlocked(
        name: String,
        args: Map<String, String>,
        executionContext: ToolExecutionContext?,
        cancellationToken: () -> Boolean,
    ): ToolOutcome {
        WorkspaceToolScope.refusal(name, executionContext?.sessionId, workspaceBindings)?.let {
            return ToolOutcome.error(it, mapOf("errorType" to "workspace_directory_scope"))
        }
        synchronized(registerLock) {
            if (registrationMismatch(name, executionContext) ||
                requiresFreshMcpApproval(name) && executionContext?.expectedRouteRegistration == null
            ) {
                return ToolOutcome.error(context.getString(R.string.tools_retry_context_changed))
            }
            jsonTools[name]
        }?.let { fn ->
            return executeJson(name, stringArgsToJson(args), executionContext, fn, cancellationToken)
        }
        // v1.0.53: 内容级安全规则(执行前硬边界,不受审批模式影响)
        // 传参数表而不是拼好的串：路径类规则只该看 path，不能把正文一起拿去过匹配。
        ContentSafetyRules.checkArgs(name, args)?.let { rule ->
            Logger.w("ToolRegistry", "内容安全规则命中: ${rule.ruleId} (tool=$name)")
            return ToolOutcome.error("${rule.reason}(${rule.ruleId})")
        }
        // v1.0.53: 取消令牌(停止生成时置 true,长工具尽快返回)
        if (cancellationToken()) {
            return ToolOutcome.error("工具调用已取消")
        }
        // P1: 工具参数 schema 校验 — 缺失/类型错误在执行前拦截,
        // 返回结构化错误给 LLM,避免上游 400 或工具静默失败。
        val def = toolDefs[name]
        val validation = ToolArgValidator.validate(name, args, def)
        if (!validation.valid) {
            val detail = validation.errors.joinToString("; ")
            Logger.w("ToolRegistry", "工具参数校验失败: $name -> $detail")
            return ToolOutcome.error(
                detail,
                mapOf("errorType" to ToolArgValidator.ERROR_TYPE, "tool" to name, "errors" to validation.errors),
            )
        }
        if (name in MemoryActions.all) {
            MemoryActions.blocked(name, executionContext?.memoryUserText)?.let { return ToolOutcome.error(it) }
            if (args.keys.any { it.lowercase().replace("_", "") in setOf("scope", "owner", "assistantid", "spaceid", "sessionid") }) {
                return ToolOutcome.error("Error: Memory scope is controlled by the host.")
            }
        }
        val validArgs = validation.coercedArgs
        // v2.x: 运行环境权限预检 — 所需通道未就绪时快速失败并给结构化错误,
        // 而不是让工具内部返回"语义上成功、内容是不可用说明"的误导结果。
        val permissionRequirements = ToolCategories.permissionOf(name)
        if (permissionRequirements.isNotEmpty() && !isCompatibilityAccessibilityTool(name)) {
            val status = permissionStatusProvider?.invoke()
            if (status != null && !status.satisfiedAny(permissionRequirements)) {
                return ToolOutcome.error(
                    "工具 $name 需要 ${status.describe(permissionRequirements)} 授权,当前未就绪;" +
                        "请先完成授权(设置→权限配置向导)或改用替代工具。",
                    mapOf(
                        "errorType" to "permission_required",
                        "tool" to name,
                        "required" to permissionRequirements.map { it.name },
                    ),
                )
            }
        }
        checkDeviceAutomationDispatch()
        // 在同一把注册锁下比对定义并捕获处理器，不能在等待权限后再按名字取另一份实现。
        if ((executionContext?.expectedRegistration != null || executionContext?.expectedRouteRegistration != null) &&
            executionContext.mayExecute?.invoke() == false) {
            return ToolOutcome.error(context.getString(R.string.tools_retry_context_changed))
        }
        val handlers = synchronized(registerLock) {
            if (registrationMismatch(name, executionContext)) {
                return ToolOutcome.error(context.getString(R.string.tools_retry_context_changed))
            }
            Handlers(contextTools[name], outcomeContextTools[name], outcomeTools[name], tools[name])
        }
        handlers.context?.let { fn ->
            val executionContext =
                executionContext
                    ?: return ToolOutcome.error("工具 $name 需要会话执行上下文")
            var sanitizedErr: String? = null
            val okText = resultOf { observeRunningTool(name) { fn(validArgs, executionContext) } }
                .onError { msg, t ->
                    if (t is DeviceDispatchDenied) throw t
                    Logger.w("ToolRegistry", "工具 $name 执行异常: $msg")
                    sanitizedErr = sanitizeToolException(t, msg)
                }
                .getOrNull()
            return okText?.let {
                if (name in MemoryActions.all && it.startsWith("Error:")) ToolOutcome.error(it) else ToolOutcome.ok(it)
            } ?: sanitizedOutcome(sanitizedErr)
        }
        // Outcome + 上下文通道（ui_agent 这类需要进度的长任务）
        handlers.outcomeContext?.let { fn ->
            var sanitizedErr: String? = null
            val out = resultOf {
                // Browser calls report from their own post-consent boundary.
                if (name.startsWith("browser_")) fn(validArgs, executionContext)
                else observeRunningTool(name) { fn(validArgs, executionContext) }
            }
                .onError { msg, t ->
                    if (t is DeviceDispatchDenied) throw t
                    Logger.w("ToolRegistry", "工具 $name 执行异常: $msg")
                    sanitizedErr = sanitizeToolException(t, msg)
                }
                .getOrNull()
            return out ?: sanitizedOutcome(sanitizedErr)
        }
        // v1.0.53: 优先结构化通道
        handlers.outcome?.let { fn ->
            var sanitizedErr: String? = null
            val out = resultOf { observeRunningTool(name) { fn(validArgs) } }
                .onError { msg, t ->
                    if (t is DeviceDispatchDenied) throw t
                    Logger.w("ToolRegistry", "工具 $name 执行异常: $msg")
                    sanitizedErr = sanitizeToolException(t, msg)
                }
                .getOrNull()
            return out ?: sanitizedOutcome(sanitizedErr)
        }
        val fn =
            handlers.plain
                ?: return ToolOutcome.error(context.getString(R.string.tool_not_found, name, tools.keys.joinToString(", ")))
        // M-TR1: 改用 resultOf{}(正确重抛 CancellationException)
        var sanitizedErr: String? = null
        val okText = resultOf { observeRunningTool(name) { fn(validArgs) } }
            .onError { msg, t ->
                if (t is DeviceDispatchDenied) throw t
                Logger.w("ToolRegistry", "工具 $name 执行异常: $msg")
                sanitizedErr = sanitizeToolException(t, msg)
            }
            .getOrNull()
        return okText?.let { ToolOutcome.ok(it) } ?: sanitizedOutcome(sanitizedErr)
    }

    /**
     * Phase 7: 从 LLM 返回的 arguments JSON 字符串执行工具。
     * @param name 工具名
     * @param argumentsJson LLM 返回的参数 JSON 字符串(如 {"expression":"1+2*3"})
     * @return 执行结果字符串
     */
    suspend fun executeFromJson(name: String, argumentsJson: String): String = executeFromJsonInternal(name, argumentsJson, null)

    suspend fun executeFromJson(name: String, argumentsJson: String, executionContext: ToolExecutionContext): String =
        executeFromJsonInternal(name, argumentsJson, executionContext)

    private suspend fun executeFromJsonInternal(name: String, argumentsJson: String, executionContext: ToolExecutionContext?): String {
        if (ToolDataPrivacy.rejectsArguments(name, argumentsJson)) return "Error: Invalid or protected arguments."
        // M-TR1: 改用 resultOf{}(正确重抛 CancellationException)
        val strictObject = name in setOf("show_card", "update_card_data", "render_data", WorkspaceDocumentTool.NAME)
        val obj =
            resultOf {
                if (strictObject) {
                    kotlinx.serialization.json.Json.decodeFromString(JsonObject.serializer(), argumentsJson)
                } else {
                    parseArgumentsLenient(argumentsJson)
                }
            }.onError { _, _ ->
                Logger.w("ToolRegistry", "Invalid tool arguments")
            }.getOrNull() ?: return if (strictObject) {
                "Error: 参数必须是单个完整 JSON 对象。"
            } else context.getString(
                R.string.tool_param_parse_failed,
                ToolDataPrivacy.safeArgumentsForPreview(name, argumentsJson),
            )

        // v1.0.53: execute 返回 ToolOutcome,取 content 保持 String 语义。
        // 空字符串不能继续向上游传播,否则工具卡片只能显示“执行中”而没有终态。
        val coroutine = kotlinx.coroutines.currentCoroutineContext()
        val actionReceipt = coroutine[ToolResultSemantics.Capture]?.takeIf { it.toolName == name }
        val receipt = actionReceipt
            ?: ToolResultSemantics.Capture(name)
        val outcome = kotlinx.coroutines.withContext(receipt) { executeObject(name, obj, executionContext) }
        kotlinx.coroutines.currentCoroutineContext()[ToolProgressCapture]?.takeIf { it.toolName == name }?.let {
            it.summary = outcome.progressSummary
        }
        val definition = executionContext?.expectedRouteRegistration?.definition
            ?: executionContext?.expectedRegistration ?: toolDefs[name]
        val localCompletion = definition?.mcpOrigin == null
        val wireReceipt = when {
            receipt.provider != null -> receipt.provider
            !localCompletion && actionReceipt != null -> ToolResultSemantics.Verdict.UNKNOWN
            outcome.content.isBlank() && localCompletion ->
                ToolResultSemantics.localReceipt(outcome.details)
            TaskActionPolicy.requiresTrustedReceipt(name, definition) ->
                ToolResultSemantics.postExecution(outcome.content, structured = true)
            else -> ToolResultSemantics.Verdict.IGNORED
        }
        val trustedReceipt = wireReceipt == ToolResultSemantics.Verdict.CONFIRMED
        val notDispatched = wireReceipt == ToolResultSemantics.Verdict.NOT_DISPATCHED
        val untrusted = outcome.resultUnconfirmed ||
            !notDispatched && !outcome.isError && (wireReceipt == ToolResultSemantics.Verdict.UNKNOWN ||
                !localCompletion && (actionReceipt != null || receipt.provider != null) && !trustedReceipt ||
                outcome.content.isBlank() && TaskActionPolicy.requiresTrustedReceipt(name, definition) &&
                !trustedReceipt)
        receipt.outcome = when {
            untrusted -> ToolResultSemantics.Verdict.UNKNOWN
            notDispatched -> ToolResultSemantics.Verdict.NOT_DISPATCHED
            outcome.isError -> ToolResultSemantics.Verdict.UNKNOWN
            else -> ToolResultSemantics.Verdict.CONFIRMED
        }
        val content = when {
            untrusted -> TaskActionPolicy.UNVERIFIED
            outcome.content.isBlank() -> context.getString(R.string.tool_exec_empty_result, name)
            else -> outcome.content
        }
        return if (!untrusted && outcome.isError && !content.startsWith("Error:", ignoreCase = true)) {
            "Error: $content"
        } else {
            content
        }
    }

    internal suspend fun executeObject(name: String, arguments: JsonObject, executionContext: ToolExecutionContext?): ToolOutcome {
        synchronized(registerLock) {
            if (registrationMismatch(name, executionContext) ||
                requiresFreshMcpApproval(name) && executionContext?.expectedRouteRegistration == null
            ) {
                return ToolOutcome.error(context.getString(R.string.tools_retry_context_changed))
            }
            jsonTools[name]
        }?.let { fn ->
            WorkspaceToolScope.refusal(name, executionContext?.sessionId, workspaceBindings)?.let {
                return ToolOutcome.error(it, mapOf("errorType" to "workspace_directory_scope"))
            }
            return withDeviceDispatch(name, executionContext) {
                executeJson(name, arguments, executionContext, fn)
            }
        }
        return executeInternal(name, arguments.mapValues { (_, value) -> jsonArgValue(value) }, executionContext) { false }
    }

    private fun registrationMismatch(name: String, execution: ToolExecutionContext?): Boolean =
        execution?.expectedRegistration?.let { it !== toolDefs[name] } == true ||
            execution?.expectedRouteRegistration?.let { it !== registrations[name] } == true

    private suspend fun loginAllowed(args: JsonObject, execution: ToolExecutionContext?): Boolean {
        if (execution == null || execution.isSubagentContext || execution.mayExecute?.invoke() != true) return false
        if (!io.zer0.muse.mcp.McpLoginPolicy.validLoginArguments(args)) return false
        val saved = toolScopeKey(execution.sessionId, execution)?.let { visibleToolsBySession[it] }
        if (!accessPermits("mcp_login", execution, saved)) return false
        val active = catalogPolicy?.invoke(execution.assistantId) ?: saved?.criteria
        val id = (args["server_id"] as? JsonPrimitive)?.content
        return active != null && active.assistantId == execution.assistantId && (id == null || id in active.mcpServerIds)
    }

    private suspend fun executeJson(
        name: String,
        rawArgs: JsonObject,
        executionContext: ToolExecutionContext?,
        fn: ScopedJsonToolFn,
        cancellationToken: () -> Boolean = { false },
    ): ToolOutcome {
        if (ToolDataPrivacy.rejectsArguments(name, rawArgs.toString())) return ToolOutcome.error("Invalid or protected MCP arguments.")
        if (name == "mcp_login" && !loginAllowed(rawArgs, executionContext)) {
            return ToolOutcome.error("MCP login is unavailable in this turn.")
        }
        val stringArgs = rawArgs.entries.associate { (k, v) -> k to jsonArgValue(v) }
        ContentSafetyRules.checkArgs(name, stringArgs)?.let { rule ->
            Logger.w("ToolRegistry", "内容安全规则命中: ${rule.ruleId} (tool=$name)")
            return ToolOutcome.error("${rule.reason}(${rule.ruleId})")
        }
        if (cancellationToken()) return ToolOutcome.error("工具调用已取消")
        // v2.6.2（工具审计）: JSON/MCP 通道补上环境权限预检 —— 旧实现只在普通路径做，
        // 同一工具走 execute(Map) 与 executeFromJson() 会得到不同权限结果，
        // JSON 注册工具可绕过通道就绪检查。
        val permissionRequirements = ToolCategories.permissionOf(name)
        if (permissionRequirements.isNotEmpty() && !isCompatibilityAccessibilityTool(name)) {
            val status = permissionStatusProvider?.invoke()
            if (status != null && !status.satisfiedAny(permissionRequirements)) {
                return ToolOutcome.error(
                    "工具 $name 需要 ${status.describe(permissionRequirements)} 授权,当前未就绪;" +
                        "请先完成授权(设置→权限配置向导)或改用替代工具。",
                    mapOf(
                        "errorType" to "permission_required",
                        "tool" to name,
                        "required" to permissionRequirements.map { it.name },
                    ),
                )
            }
        }
        val def = toolDefs[name]
        val validation = ToolArgValidator.validate(name, stringArgs, def)
        if (!validation.valid) {
            val detail = validation.errors.joinToString("; ")
            Logger.w("ToolRegistry", "工具参数校验失败: $name -> $detail")
            return ToolOutcome.error(
                detail,
                mapOf("errorType" to ToolArgValidator.ERROR_TYPE, "tool" to name, "errors" to validation.errors),
            )
        }
        checkDeviceAutomationDispatch()
        if ((executionContext?.expectedRegistration != null || executionContext?.expectedRouteRegistration != null) &&
            executionContext.mayExecute?.invoke() == false
        ) {
            return ToolOutcome.error(context.getString(R.string.tools_retry_context_changed))
        }
        if (synchronized(registerLock) { registrationMismatch(name, executionContext) }) {
            return ToolOutcome.error(context.getString(R.string.tools_retry_context_changed))
        }
        return invokeJsonHandler(name, rawArgs, executionContext, fn)
    }

    private suspend fun invokeJsonHandler(
        name: String,
        rawArgs: JsonObject,
        executionContext: ToolExecutionContext?,
        fn: ScopedJsonToolFn,
    ): ToolOutcome {
        if (requiresFreshMcpApproval(name) && !McpCallApproval.consume(name, rawArgs, executionContext)) {
            return ToolOutcome.error("Fresh approval required for this MCP call.")
        }
        return try {
            val result = observeRunningTool(name) { fn(rawArgs, executionContext) }
            if (name.startsWith("mcp_") && io.zer0.muse.mcp.McpLoginPolicy.sensitiveResult(result)) {
                ToolOutcome.error(VerificationPrivacy.USER_ONLY).copy(resultUnconfirmed = true)
            } else {
                ToolOutcome.ok(result)
            }
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (denied: DeviceDispatchDenied) {
            throw denied
        } catch (e: Exception) {
            Logger.w("ToolRegistry", "JSON tool invocation failed: " + e.javaClass.simpleName)
            if (name.startsWith("mcp_")) return sanitizedOutcome(null)
            sanitizedOutcome(sanitizeToolException(e, e.message))
        }
    }

    private fun sanitizedOutcome(detail: String?): ToolOutcome {
        val prefix = context.getString(R.string.tool_exec_exception)
        val message = if (detail.isNullOrBlank()) prefix else "$prefix ($detail)"
        return ToolOutcome.error(message).copy(resultUnconfirmed = true)
    }

    private val privatePath = Regex("""/(?:data/user/\d+|storage/emulated/\d+)/[^\s,;)]+""")
    private val whitespace = Regex("""\s+""")

    private fun sanitizeToolException(throwable: Throwable?, rawMessage: String?): String {
        val type = throwable?.javaClass?.simpleName?.takeIf { it.isNotBlank() } ?: "Error"
        val cleaned = (throwable?.message ?: rawMessage).orEmpty()
            .replace(privatePath, "<path>")
            .replace(whitespace, " ")
            .trim()
        val redacted = ToolDataPrivacy.redactText(cleaned)
        return if (redacted.isBlank()) {
            type
        } else {
            "$type: ${redacted.take(200)}"
        }
    }

    private fun stringArgsToJson(args: Map<String, String>): JsonObject = buildJsonObject {
        args.forEach { (key, value) -> put(key, JsonPrimitive(value)) }
    }

    /**
     * 把工具参数的一个 JSON 值转成透传给工具的字符串，保留其原始语义。
     *
     * - 字符串基元用 [JsonPrimitive.content] 取**去转义后**的文本
     *   （`"{\"a\":1}"` → `{"a":1}`，模型常把嵌套对象按 string schema 传成转义 JSON）；
     * - 对象/数组保留 [JsonElement.toString] 的合法 JSON 文本。
     *
     * 旧实现用 `toString().trim('"')`：对字符串只剥最外层引号，内层 `\"` 转义无法还原，
     * 导致嵌套对象参数解析失败（如 render_data 报「data 必须是 JSON 对象」）。
     */
    internal fun jsonArgValue(element: JsonElement): String = (element as? JsonPrimitive)?.content ?: element.toString()

    /**
     * v1.x: 容错解析工具参数 JSON。
     *
     * 模型(尤其深度思考模式下经中转站的推理模型)可能输出畸形参数:
     *  - 拼接多个 JSON 对象,如 `{}{\"selector\": \"h1\"}` 或 `{\"selector\": \"h1\"}{}`
     *  - 前后多余空白
     *
     * 策略:先标准解析;失败后按最外层花括号配对拆分所有片段,逐个解析并合并
     * (后者覆盖同名键),任一片段解析成功即返回。
     */
    internal fun parseArgumentsLenient(json: String): JsonObject = parseToolArguments(json)

    // ── 内置工具实现 ──────────────────────────────────────────────────────────

    /** Phase 8.8: 读取系统剪贴板文本。 */

    // ── v1.136: 资源库工具 ───────────────────────────────────────────────────

    // ── v1.136: 网络/编码/TTS 工具 ──────────────────────────────────────────

    /** Ping 指定的域名或 IP。 */

    /** TTS 朗读实现(挂起直到初始化完成并加入队列)。 */

    companion object {
        private fun isCompatibilityAccessibilityTool(name: String): Boolean = name.startsWith("ui_") && name != "ui_agent"

        /** 见 [listToolsAsToolDefinitions]：过滤结果缓存上限。 */
        private const val MAX_FILTERED_DEFINITIONS = 8

        /**
         * Tools that observe or mutate the shared foreground device UI. They are serialized across
         * sessions so screenshot -> decision -> action loops and durable workflows cannot interleave.
         */
        internal fun requiresDeviceInteractionLock(name: String): Boolean =
            name in DEVICE_INTERACTION_TOOL_NAMES || isScreenAutomationTool(name)

        internal val DEVICE_INTERACTION_TOOL_NAMES = setOf(
            "ui_agent", "automation_workflow", "device_shell",
            "screen_read", "screen_current_app", "screen_back", "screen_home", "screen_tap", "screen_tap_text",
            "screen_swipe", "screen_pinch", "screen_swipe_path", "screen_input",
            "screen_open_notifications", "screen_wait",
            "virtual_screen", "virtual_screen_input",
            "ui_get_page_info", "ui_click", "ui_long_press", "ui_swipe", "ui_set_text", "ui_screenshot",
            "ui_back", "ui_home", "ui_global_action", "ui_get_current_app",
            "input_inject", "am_start", "network_toggle", "settings_put",
            "app_launch", "app_settings", "app_force_stop", "app_clear_data", "app_uninstall",
            "open_app", "open_system_setting", "share_text", "send_sms", "send_email", "add_contact",
            "set_alarm", "set_timer", "toggle_wifi", "toggle_bluetooth", "open_url", "make_phone_call", "open_maps",
        )

        // v1.95: 所有内置 tool id 列表(与 init 块注册的工具一一对应)
        // 供 AssistantRepository.ensureDefaultExists 静态读取,无需 ToolRegistry 实例
        val BUILT_IN_TOOL_IDS: List<String> =
            listOf(
                "get_weather", "get_current_time", "calculator", "echo", "clipboard_read", "clipboard_write",
                "screen_time", "calendar_today", "add_calendar_event",
                "set_alarm", "set_timer", "open_app", "share_text", "get_location",
                "get_device_info", "get_contacts_count", "get_contacts_list",
                "send_sms", "add_contact",
                "open_system_setting", "toggle_wifi", "toggle_bluetooth", "send_email",
                "get_battery_info", "get_recent_notifications",
                "open_url", "list_installed_apps", "get_network_info",
                // v1.136: 新增系统/设备/编码工具
                "get_storage_info", "get_memory_info", "get_display_info", "get_cpu_info", "get_sensors_list",
                "get_brightness", "set_brightness", "get_volume", "set_volume", "toggle_flashlight", "vibrate",
                "get_foreground_app", "get_wifi_info", "get_bluetooth_devices", "make_phone_call", "open_maps",
                "url_encode", "url_decode", "base64_encode", "base64_decode", "hash_text", "generate_uuid", "random_number",
                // v1.136: 定时提醒与资源库工具
                "schedule_reminder", "cancel_reminder", "list_reminders",
                "resource_add", "resource_list", "resource_search", "resource_get", "resource_delete",
                // v1.136: 快速记录工具(quick_note_search 已下线,不再暴露)
                "quick_note_add", "quick_note_list", "quick_note_get",
                "quick_note_update", "quick_note_delete", "quick_note_pin",
                // v1.136: 网络/编码/TTS 工具
                "ping_host", "dns_lookup", "get_public_ip", "json_pretty", "generate_password", "speak_text",
                // v1.135: 媒体生成工具(ChatViewModel 注册,此处登记用于默认助手启用)
                "generate_image", "generate_video", "generate_qr_code",
                // v2.x: 助手发语音消息(MediaGenToolsRegistrar 注册,与生图同一条媒体投递链路)
                "send_voice",
                "list_cloned_voices",
                // v1.95: 表情包库工具(SkillExecutor 实现,此处登记便于统一识别)
                "list_stickers", "send_sticker",
                // 补充内置工具
                "pin_memory", "unpin_memory", "save_memory", "delete_memory",
                "memory_config_get", "memory_config_set",
                "recall_experience", "record_experience",
                "todo_write", "show_card", "render_data", "notify", "current_status", NativeChatDestination.TOOL_NAME,
                // v2.x: token 消耗与上下文占用自查（AgentToolsRegistrar 注册）
                "get_token_usage",
                // v2.0: 卡片数据绑定(AgentToolsRegistrar 注册)
                "update_card_data",
                "subagent_task",
                // JS 沙盒工具(WebView evaluateJavascript,CodeExecutionTool 实现)
                "execute_javascript",
                // P1-C: Node 脚本执行(内置 Node 运行时)
                "execute_node_script",
                // P2-6: 浏览器自动化工具(BrowserAutomationTool 实现,headless WebView)
                "browser_navigate", "browser_click", "browser_type",
                "browser_extract", "browser_scroll_bottom", "browser_get_html",
                "browser_snapshot",
                // v1.0.92: 消息渠道工具(外部 IM 发送,ChannelToolsRegistrar 注册)
                "send_channel_message", "relay_channel_message", "channel_list",
                // v2.0: OAuth 连接器工具(ConnectorToolsRegistrar 注册)
                "connector_list", "call_connector",
                // P2-7: 工作区文件管理工具(WorkspaceToolsRegistrar 注册)
                "workspace_list", "workspace_read", "workspace_write",
                WorkspaceDocumentTool.NAME,
                "workspace_edit", "workspace_delete", "workspace_mkdir", "workspace_move",
                "workspace_copy", "workspace_mounts",
                "workspace_grep",
                // v1.0.17: 定时任务工具(助手可创建/管理定时任务)
                "scheduled_task_create", "scheduled_task_list", "scheduled_task_update",
                "scheduled_task_delete", "scheduled_task_execute", "scheduled_task_get_history",
                // v1.0.17: 翻译工具(与 SkillExecutor translate skill 对齐,统一走 ToolRegistry)
                "translate",
                // MCP 管理工具(McpRegistry 注册,助手可直接创建/绑定/删除 MCP 服务器)。
                // 其中 configure/remove 属「TRUSTED 也强制审批」集合且为 HIGH 风险,
                // ASK/STRICT 下会弹审批卡;URL 另有出口 SSRF 校验。
                "mcp_mgmt_list", "mcp_mgmt_configure", "mcp_mgmt_remove",
                "mcp_mgmt_bind_assistant", "mcp_mgmt_reconnect",
                // 文件/链接/文档(已注册但此前未进白名单,默认助手不可达)
                "read_file", "create_download", "parse_link", "parse_pdf",
                // v2.6.7 fix (AUDIT F4): 本批新增工具未登记到内置白名单，
                // 导致默认助手的 toolIdsJson 里没有它们，在 resolveToolsAndModel
                // 阶段就被过滤掉，find_tools 也绕不过。
                "read_user_file",
                "remember_preference",
                // 记忆检索 / 子 agent / 主动消息愿望(同上)
                "search_memory", "search_conversation", "subagent_run", "subagent_close", "proactive_message_wish",
                // v2.x: 工具库按需检索(分层收窄的补全通道)
                "find_tools",
                // v2.x: 插件市场自管(检索/安装/卸载/启停 — 已注册工具,补进白名单让默认助手可达)
                "plugin_market_search", "plugin_market_install",
                "plugin_market_uninstall", "plugin_market_set_enabled",
                // v2.x 自动化一期:设备命令行通道(Shizuku/Root 分层执行)
                "device_shell",
                // v2.x 终端一期:应用沙盒终端命令
                "terminal_exec",
                // v2.2.1: Termux 通道(完整 Linux 环境命令,高风险)
                "termux_exec",
                // v2.2.1: GUI Agent 环(视觉驱动的多步屏幕操作,高风险)
                "ui_agent",
                // v2.6.2: 应用控制工具集（AppControlTools 注册，此前漏登记 → 默认助手不可达）
                "app_list", "app_launch", "app_settings",
                "app_force_stop", "app_clear_data", "app_uninstall",
                // v2.6.2: 知识库管理 + 会话管理（KnowledgeManageTools / SessionManageTools）
                "knowledge_list_docs", "knowledge_delete_doc", "knowledge_create_kb", "knowledge_delete_kb",
                "knowledge_read_doc",
                "session_list", "session_read", "session_rename", "session_move_folder", "session_archive", "session_delete",
                // v2.6.2: 技能管理 + 助手自管理（SkillManageTools / AssistantManageTools）
                "skill_manage_list", "skill_manage_toggle", "skill_manage_delete",
                "assistant_manage_list", "assistant_manage_create", "assistant_manage_update_persona", "assistant_manage_delete",
                // v2.0: Root-level system tools
                "settings_get", "settings_put", "am_start", "list_packages", "logcat_tail", "input_inject",
                // v2.x 扩展运行时(P0):内置 Node 沙盒自检(只读,验证入口)
                "runtime_selfcheck", "platform_selfcheck",
                // v2.7 扩展运行时(Python):Python 脚本执行。
                // 此前漏登记，默认助手的 toolIdsJson 白名单里没有它，
                // 在 resolveToolsAndModel 阶段就被过滤掉，模型完全看不到这个工具,
                // 只能去 shell/Node 里找解释器（用户实测反复空转）。
                "execute_python_script",
            ).plus(MemoryActions.names).plus("mcp_login").plus("note_thought").distinct()

        /** parseDateTime 尝试的所有格式(线程安全列表,内部 SimpleDateFormat 通过 ThreadLocal 隔离)。 */
        private val PARSE_FORMATS_PATTERNS =
            listOf(
                "yyyy-MM-dd HH:mm",
                "yyyy-MM-dd HH:mm:ss",
                "yyyy-MM-dd'T'HH:mm:ss",
                "yyyy-MM-dd",
            )
        private val PARSE_FORMATS_TL =
            ThreadLocal.withInitial {
                PARSE_FORMATS_PATTERNS.map { SimpleDateFormat(it, Locale.getDefault()) }
            }
    }
}

internal fun parseToolArguments(json: String): JsonObject {
    // 1. 标准解析
    runCatching { AppJson.decodeFromString(JsonObject.serializer(), json) }
        .getOrNull()?.let { return it }
    // 2. 容错:按最外层 {} 配对拆分
    val fragments = mutableListOf<String>()
    var depth = 0
    var start = -1
    for (i in json.indices) {
        when (json[i]) {
            '{' -> {
                if (depth == 0) start = i
                depth++
            }
            '}' -> {
                if (depth > 0) {
                    depth--
                    if (depth == 0 && start >= 0) {
                        fragments += json.substring(start, i + 1)
                        start = -1
                    }
                }
            }
        }
    }
    if (fragments.size > 1) {
        val merged =
            buildJsonObject {
                fragments.forEach { frag ->
                    runCatching { AppJson.decodeFromString(JsonObject.serializer(), frag) }
                        .getOrNull()?.forEach { (k, v) -> put(k, v) }
                }
            }
        if (merged.isNotEmpty()) return merged
    }
    // 3. 兜底:把原始内容当作字符串参数(key = 首个声明参数或 "value")
    return buildJsonObject {
        put("value", JsonPrimitive(json.trim()))
    }
}
