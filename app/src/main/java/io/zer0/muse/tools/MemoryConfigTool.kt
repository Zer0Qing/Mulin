package io.zer0.muse.tools

import android.content.Context
import io.zer0.common.ProcessWriteGate
import io.zer0.memory.ticker.MemoryConfig
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import kotlinx.coroutines.flow.first

/**
 * 记忆系统参数工具。
 *
 * 此前助手能读写记忆**内容**（save_memory / search_memory / pin_memory），
 * 却改不了记忆**怎么工作**——token 预算、遗忘速度、编译阈值这些只能在设置页手拖。
 *
 * 这两个工具补上配置侧：一个看现状，一个改参数。改完的配置仍要过
 * [MemoryConfig.validate]，非法组合会被拒绝并返回原因，不会写进 DataStore。
 */
object MemoryConfigTool {

    const val NAME_GET = "memory_config_get"
    const val NAME_SET = "memory_config_set"

    private var registeredContext: Context? = null
    private var registeredSettings: SettingsRepository? = null

    fun getDef() = ToolRegistry.ToolDef(
        name = NAME_GET,
        description =
        "读取记忆系统的当前参数(token 预算 / 遗忘速度 / 编译阈值等)及其含义。" +
            "想调整记忆行为前先调它看现状,不要凭猜测改。",
        parameters = emptyMap(),
        required = emptySet(),
        category = "built-in",
        riskLevel = ToolRiskLevel.SAFE,
    )

    fun setDef() = ToolRegistry.ToolDef(
        name = NAME_SET,
        description =
        "调整记忆系统参数。只改传入的字段,其余保持不变;改完会校验合法性,非法则整体拒绝。" +
            "常用场景:记忆老是忘事→调小 decay_per_day 或调大 hit_bonus;" +
            "记忆内容太长挤占上下文→调小 token_budget;" +
            "只想记住重要的事→调大 compile_threshold。",
        parameters =
        mapOf(
            "token_budget" to "memory.md 注入 system prompt 的 token 预算,正整数,默认 2500。",
            "decay_per_day" to "衰减系数 λ(每天),越大忘得越快。0.01≈19天归零 / 0.02=默认 / 0.04≈10天。",
            "hit_bonus" to "每次被命中的加分,默认 5。调大让常被提起的记忆更难消失。",
            "base_importance" to "新记忆的初始分,须 > 0,默认 10。",
            "compile_threshold" to "低于此分不进 memory.md,默认 4.5。调大只保留重要记忆。",
            "forget_speed" to "遗忘倍率,1.0 正常,2.0 忘得快一倍,默认 1.0。",
            "conversation_recall" to
                "true/false。是否允许记忆管线回读会话完整原文(而非只看当前窗口)。",
        ),
        required = emptySet(),
        category = "built-in",
        riskLevel = ToolRiskLevel.NORMAL,
    )

    /**
     * 统一注册入口：执行时带上上下文与请求来源，审批预览可据此读取当前值并登记提案。
     */
    internal fun register(registry: ToolRegistry, context: Context, settings: SettingsRepository) {
        registeredContext = context.applicationContext ?: context
        registeredSettings = settings
        registry.registerWithContext(getDef()) { _, _ ->
            get(settings)
        }
        registry.registerOutcomeWithContext(setDef()) { args, execution ->
            val result = set(context, args, settings, execution)
            if (result.startsWith("Error:")) ToolOutcome.error(result) else ToolOutcome.ok(result)
        }
    }

    internal fun isWrite(name: String): Boolean = name == NAME_SET

    suspend fun get(settings: SettingsRepository): String {
        val c = settings.memoryConfigFlow.first()
        return buildString {
            appendLine("当前记忆参数:")
            appendLine("token_budget = ${c.tokenBudget}  (memory.md 注入预算,默认 2500)")
            appendLine("decay_per_day = ${c.decayPerDay}  (衰减系数,默认 0.02;越大忘得越快)")
            appendLine("hit_bonus = ${c.hitBonus}  (命中加分,默认 5)")
            appendLine("base_importance = ${c.baseImportance}  (新记忆初始分,默认 10)")
            appendLine("compile_threshold = ${c.compileThreshold}  (入 memory.md 的最低分,默认 4.5)")
            appendLine("forget_speed = ${c.forgetSpeed}  (遗忘倍率,默认 1.0)")
            append("conversation_recall = ${c.conversationRecallEnabled}  (是否回读会话原文)")
        }
    }

    /**
     * 生成只读审批摘要：读取当前值，只列出本次真正修改的字段与当前值 → 目标值。
     *
     * 参数非法或组合不合法时直接拒绝；与当前一致时不产生提案。确认前不写入设置。
     */
    internal suspend fun prepareApproval(
        context: Context,
        args: Map<String, String>,
        settings: SettingsRepository,
        toolCallId: String?,
        execution: ToolExecutionContext?,
    ): SettingsProposalOutcome = settings.withExclusiveLocalWrites {
        val generation = ProcessWriteGate.generation
        val version = SettingsResourceVersion.Preferences(settings.memoryConfigVersions())
        val current = settings.memoryConfigFlow.first()
        when (val plan = planMemoryConfig(args, current)) {
            is MemoryConfigPlan.Invalid -> SettingsProposalOutcome.Denied(plan.reason)
            MemoryConfigPlan.NoChange -> SettingsProposalOutcome.NoChange
            is MemoryConfigPlan.Change -> {
                val changes = MemorySettingField.entries.mapNotNull { field ->
                    val after = plan.requested[field.key] ?: return@mapNotNull null
                    val before = field.raw(current)
                    SettingChange(
                        field = field.key,
                        label = context.getString(field.labelRes),
                        before = before,
                        after = after,
                        beforeDisplay = displayMemoryValue(context, field, before),
                        afterDisplay = displayMemoryValue(context, field, after),
                    )
                }
                val proposal = SettingsChangeProposal(
                    toolName = NAME_SET,
                    subject = context.getString(R.string.hana_setting_memory_subject),
                    scope = context.getString(R.string.hana_setting_memory_scope),
                    changes = changes,
                    requested = plan.requested,
                )
                val approval = settingsChangeProposalLedger.put(toolCallId, execution, proposal, version, generation)
                    ?: return@withExclusiveLocalWrites SettingsProposalOutcome.Denied(
                        context.getString(R.string.hana_setting_confirmation_required),
                    )
                val summary = buildString {
                    append(context.getString(R.string.hana_setting_memory_summary))
                    proposal.changed.forEach { change ->
                        append('\n')
                        append(
                            context.getString(
                                R.string.hana_setting_change_line,
                                change.label,
                                change.beforeDisplay,
                                change.afterDisplay,
                            ),
                        )
                    }
                }
                SettingsProposalOutcome.Proposal(proposal, summary, approval)
            }
        }
    }

    /**
     * 供审批编排在生成预览时调用，复用 [register] 时提供的上下文与设置仓库。
     */
    internal suspend fun registeredApprovalPreview(
        args: Map<String, String>,
        toolCallId: String?,
        execution: ToolExecutionContext?,
    ): SettingsProposalOutcome {
        val context = registeredContext
        val settings = registeredSettings
        if (context == null || settings == null) {
            return SettingsProposalOutcome.Denied("记忆参数设置尚未就绪。")
        }
        return prepareApproval(context, args, settings, toolCallId, execution)
    }

    /** 列出相对 [current] 发生变化的行。 */
    private fun diff(current: MemoryConfig, next: MemoryConfig): List<String> = buildList {
        if (next.tokenBudget != current.tokenBudget) {
            add("- token_budget: ${current.tokenBudget} → ${next.tokenBudget}")
        }
        if (next.decayPerDay != current.decayPerDay) {
            add("- decay_per_day: ${current.decayPerDay} → ${next.decayPerDay}")
        }
        if (next.hitBonus != current.hitBonus) {
            add("- hit_bonus: ${current.hitBonus} → ${next.hitBonus}")
        }
        if (next.baseImportance != current.baseImportance) {
            add("- base_importance: ${current.baseImportance} → ${next.baseImportance}")
        }
        if (next.compileThreshold != current.compileThreshold) {
            add("- compile_threshold: ${current.compileThreshold} → ${next.compileThreshold}")
        }
        if (next.forgetSpeed != current.forgetSpeed) {
            add("- forget_speed: ${current.forgetSpeed} → ${next.forgetSpeed}")
        }
        if (next.conversationRecallEnabled != current.conversationRecallEnabled) {
            add(
                "- conversation_recall: ${current.conversationRecallEnabled} → " +
                    "${next.conversationRecallEnabled}",
            )
        }
    }

    /** 本机直接调用已由调用方处理授权，仍需基于最新配置应用字段更新。 */
    suspend fun set(args: Map<String, String>, settings: SettingsRepository): String =
        settings.withExclusiveLocalWrites {
            val current = settings.memoryConfigFlow.first()
            when (val plan = planMemoryConfig(args, current)) {
                is MemoryConfigPlan.Invalid -> "Error: ${plan.reason}"
                MemoryConfigPlan.NoChange -> NO_CHANGE
                is MemoryConfigPlan.Change -> {
                    settings.saveMemoryConfig(plan.next)
                    updatedMessage(current, plan.next)
                }
            }
        }

    suspend fun set(
        context: Context,
        args: Map<String, String>,
        settings: SettingsRepository,
        execution: ToolExecutionContext?,
    ): String = settings.withExclusiveLocalWrites {
        if (execution == null) {
            return@withExclusiveLocalWrites errorMessage(context, R.string.hana_setting_confirmation_required)
        }
        val claim = settingsChangeProposalLedger.take(NAME_SET, execution)
        val current = settings.memoryConfigFlow.first()
        val plan = planMemoryConfig(args, current)
        if (plan is MemoryConfigPlan.Invalid) return@withExclusiveLocalWrites "Error: ${plan.reason}"
        if (plan is MemoryConfigPlan.NoChange) return@withExclusiveLocalWrites NO_CHANGE
        check(plan is MemoryConfigPlan.Change)
        if (claim == null) {
            return@withExclusiveLocalWrites errorMessage(context, R.string.hana_setting_confirmation_required)
        }
        if (claim.proposal.requested != plan.requested) {
            return@withExclusiveLocalWrites errorMessage(context, R.string.hana_setting_args_changed)
        }
        val version = SettingsResourceVersion.Preferences(settings.memoryConfigVersions())
        val currentValues = MemorySettingField.entries.associate { it.key to it.raw(current) }
        if (claim.version != version || claim.proposal.recheck(currentValues) != SettingsChangeCheck.Apply) {
            return@withExclusiveLocalWrites errorMessage(context, R.string.hana_setting_stale)
        }
        if (execution.mayExecute?.invoke() == false || !claim.isCurrent()) {
            return@withExclusiveLocalWrites errorMessage(context, R.string.hana_setting_confirmation_required)
        }
        settings.saveMemoryConfig(plan.next)
        updatedMessage(current, plan.next)
    }

    private const val NO_CHANGE = "OK: 参数与当前一致,无需改动。"

    private fun errorMessage(context: Context, resId: Int): String = "Error: ${context.getString(resId)}"

    private fun updatedMessage(current: MemoryConfig, next: MemoryConfig): String = buildString {
        appendLine("OK: 记忆参数已更新。")
        diff(current, next).forEach { appendLine(it) }
        append("参数在下一轮记忆编译时生效。")
    }
}

/** 记忆参数的受控白名单；只允许已有工具暴露的七个字段。 */
internal enum class MemorySettingField(val key: String, val labelRes: Int) {
    TOKEN_BUDGET("token_budget", R.string.hana_setting_memory_token_budget),
    DECAY_PER_DAY("decay_per_day", R.string.hana_setting_memory_decay_per_day),
    HIT_BONUS("hit_bonus", R.string.hana_setting_memory_hit_bonus),
    BASE_IMPORTANCE("base_importance", R.string.hana_setting_memory_base_importance),
    COMPILE_THRESHOLD("compile_threshold", R.string.hana_setting_memory_compile_threshold),
    FORGET_SPEED("forget_speed", R.string.hana_setting_memory_forget_speed),
    CONVERSATION_RECALL("conversation_recall", R.string.hana_setting_memory_conversation_recall);

    fun raw(config: MemoryConfig): String = when (this) {
        TOKEN_BUDGET -> config.tokenBudget.toString()
        DECAY_PER_DAY -> config.decayPerDay.toString()
        HIT_BONUS -> config.hitBonus.toString()
        BASE_IMPORTANCE -> config.baseImportance.toString()
        COMPILE_THRESHOLD -> config.compileThreshold.toString()
        FORGET_SPEED -> config.forgetSpeed.toString()
        CONVERSATION_RECALL -> config.conversationRecallEnabled.toString()
    }

    companion object {
        val keys: Set<String> get() = entries.mapTo(mutableSetOf()) { it.key }

    }
}

internal data class MemorySettingChange(
    val field: MemorySettingField,
    val before: String,
    val after: String,
)

internal sealed interface MemoryConfigPlan {
    data class Invalid(val reason: String) : MemoryConfigPlan

    data object NoChange : MemoryConfigPlan

    data class Change(
        val next: MemoryConfig,
        val requested: Map<String, String>,
        val changed: List<MemorySettingChange>,
    ) : MemoryConfigPlan
}

/**
 * 把请求参数叠加到当前配置上，只接受白名单字段。
 *
 * 返回发生变化的具体字段，供审批摘要展示当前值与目标值；未请求的字段保持当前值。
 */
internal fun planMemoryConfig(args: Map<String, String>, current: MemoryConfig): MemoryConfigPlan {
    val errors = mutableListOf<String>()
    val allowed = MemorySettingField.keys
    if (!allowed.containsAll(args.keys)) errors.add("包含不支持的记忆设置项")
    val tokenBudget = readArg(args, "token_budget", errors) { it.toIntOrNull() }
    val decayPerDay = readArg(args, "decay_per_day", errors) { it.toFiniteFloat() }
    val hitBonus = readArg(args, "hit_bonus", errors) { it.toFiniteFloat() }
    val baseImportance = readArg(args, "base_importance", errors) { it.toFiniteFloat() }
    val compileThreshold = readArg(args, "compile_threshold", errors) { it.toFiniteFloat() }
    val forgetSpeed = readArg(args, "forget_speed", errors) { it.toFiniteFloat() }
    val conversationRecall = readArg(args, "conversation_recall", errors) { it.toBooleanStrictOrNull() }
    if (errors.isNotEmpty()) return MemoryConfigPlan.Invalid(errors.joinToString("; "))

    val next = current.copy(
        tokenBudget = tokenBudget ?: current.tokenBudget,
        conversationRecallEnabled = conversationRecall ?: current.conversationRecallEnabled,
        decayPerDay = decayPerDay ?: current.decayPerDay,
        hitBonus = hitBonus ?: current.hitBonus,
        baseImportance = baseImportance ?: current.baseImportance,
        compileThreshold = compileThreshold ?: current.compileThreshold,
        forgetSpeed = forgetSpeed ?: current.forgetSpeed,
    )
    MemoryConfig.validate(next)?.let { invalid ->
        return MemoryConfigPlan.Invalid("参数组合不合法,未保存 —— $invalid")
    }
    val requested = buildMap<String, String> {
        if (tokenBudget != null) put("token_budget", tokenBudget.toString())
        if (decayPerDay != null) put("decay_per_day", decayPerDay.toString())
        if (hitBonus != null) put("hit_bonus", hitBonus.toString())
        if (baseImportance != null) put("base_importance", baseImportance.toString())
        if (compileThreshold != null) put("compile_threshold", compileThreshold.toString())
        if (forgetSpeed != null) put("forget_speed", forgetSpeed.toString())
        if (conversationRecall != null) put("conversation_recall", conversationRecall.toString())
    }
    val changed = MemorySettingField.entries.mapNotNull { field ->
        val before = field.raw(current)
        val after = field.raw(next)
        if (before == after) null else MemorySettingChange(field, before, after)
    }
    return if (changed.isEmpty()) {
        MemoryConfigPlan.NoChange
    } else {
        MemoryConfigPlan.Change(next = next, requested = requested, changed = changed)
    }
}

private inline fun <T> readArg(
    args: Map<String, String>,
    key: String,
    errors: MutableList<String>,
    parse: (String) -> T?,
): T? {
    val raw = args[key]?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val parsed = parse(raw)
    if (parsed == null) errors.add("$key 取值无法解析")
    return parsed
}

private fun String.toFiniteFloat(): Float? = toFloatOrNull()?.takeIf { it.isFinite() }

private fun displayMemoryValue(context: Context, field: MemorySettingField, raw: String): String = when (field) {
    MemorySettingField.CONVERSATION_RECALL ->
        context.getString(if (raw == "true") R.string.hana_setting_state_on else R.string.hana_setting_state_off)
    MemorySettingField.TOKEN_BUDGET,
    MemorySettingField.DECAY_PER_DAY,
    MemorySettingField.HIT_BONUS,
    MemorySettingField.BASE_IMPORTANCE,
    MemorySettingField.COMPILE_THRESHOLD,
    MemorySettingField.FORGET_SPEED -> raw
}
