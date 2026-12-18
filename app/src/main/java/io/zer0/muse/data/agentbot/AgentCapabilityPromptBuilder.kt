package io.zer0.muse.data.agentbot

import io.zer0.muse.automation.capability.DeviceCapabilityProfile
import io.zer0.muse.computenode.CloudComputerSummary
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantRepository.Companion.BUILT_IN_ASSISTANT_NAME
import io.zer0.muse.transformer.PromptTemplateLoader
import io.zer0.muse.transformer.SystemPromptAssembler
import io.zer0.muse.transformer.moodFormatFallback
import kotlinx.coroutines.flow.first
import java.util.Locale

/**
 * 构建 Agent 前台大脑的系统提示词。
 *
 * 将「角色人设 + 本机真实电脑能力 + 当前活跃后台任务 + 协同工具契约 + 可选 Mood 规范」合为一份
 * 简洁、事实准确的上下文，避免模型盲目承诺设备不具备的能力。
 */
class AgentCapabilityPromptBuilder(
    private val runtimeReadyProvider: () -> Boolean = { false },
    private val deviceProfileProvider: (() -> DeviceCapabilityProfile?)? = null,
    private val activeChannelsProvider: (() -> List<String>)? = null,
    private val squadRosterProvider: (suspend () -> List<SquadMemberSummary>)? = null,
    private val cloudComputersProvider: (suspend () -> List<CloudComputerSummary>)? = null,
    private val promptLoader: PromptTemplateLoader? = null,
    private val settingsRepository: SettingsRepository? = null,
) {

    data class SquadMemberSummary(
        val id: String,
        val name: String,
        val roleHint: String,
    )

    data class ActiveMissionSummary(
        val taskId: String,
        val goal: String,
        val status: String,
        val runId: String = "",
        val attempt: Int? = null,
    )

    suspend fun build(assistantName: String, assistantSystemPrompt: String, activeMissions: List<ActiveMissionSummary>): String {
        val (staticPart, dynamicPart) = buildSplit(assistantName, assistantSystemPrompt, activeMissions)
        return listOf(staticPart, dynamicPart).filter { it.isNotBlank() }.joinToString("\n\n").trim()
    }

    /**
     * 拆分静态/动态系统提示，保留跨轮前缀缓存：
     * - first: 静态角色人设（渲染 `{{char}}` / `{{user_name}}`）+ 行动规则 + 静态本机环境 + Mood 规范；
     * - second: 动态遥测（云端电脑 CPU/内存心跳 + 活跃后台任务清单）。
     */
    suspend fun buildSplit(
        assistantName: String,
        assistantSystemPrompt: String,
        activeMissions: List<ActiveMissionSummary>,
        includeGoalDraftProtocol: Boolean = false,
    ): Pair<String, String> {
        val displayChar = assistantName.ifBlank { BUILT_IN_ASSISTANT_NAME }
        val displayUser = runCatching {
            settingsRepository?.getUserProfile()?.userNickName?.trim()?.takeIf { it.isNotEmpty() }
        }.getOrNull() ?: "用户"
        val renderedPrompt = assistantSystemPrompt.trim()
            .replace("{{char}}", displayChar)
            .replace("{{user_name}}", displayUser)

        val profile = runCatching { deviceProfileProvider?.invoke() }.getOrNull()
        val runtimeReady = runCatching { runtimeReadyProvider() }.getOrDefault(false)
        val channels = runCatching { activeChannelsProvider?.invoke().orEmpty() }.getOrDefault(emptyList())
        val squad = runCatching { squadRosterProvider?.invoke().orEmpty() }.getOrDefault(emptyList())
        val chatPrefs = runCatching { settingsRepository?.getChatPreferences() }.getOrNull()
        val forceMood = runCatching { settingsRepository?.experimentsFlow?.first()?.forceMoodBlock == true }
            .getOrDefault(false)
        val includeMood = forceMood || (chatPrefs?.agentShowMood == true)

        val staticPart = buildString {
            if (renderedPrompt.isNotBlank()) {
                appendLine(renderedPrompt)
                appendLine()
            } else {
                appendLine("你是个人智能体「$displayChar」。回复直接、简洁、诚实，不用客服套话。")
                appendLine()
            }

            appendLine("## 行动规则")
            appendLine("- 轻量问答直接流式回复，不建后台任务。")
            appendLine("- 介绍产品时使用 Mulin（沐聆），自我介绍使用当前的助手名称。")
            appendLine("- 问 Mulin（沐聆，旧称 Muse）的产品、功能、入口及权限时，提取关键词调用 `knowledge_search(internal_only=true)`。按查到的资料回答。")
            appendLine(
                "- 只调用当前请求 `tools` 列表里真实存在的工具；用户知识库默认不自动注入，" +
                    "问及个人文档/笔记时主动用 `knowledge_search` / `knowledge_list_docs` / " +
                    "`knowledge_read_doc`。",
            )
            appendLine(
                "- 单步查询或轻量动作可在前台调工具完成。需长链路执行、脚本或写文件时，调用 `launch_mission`（前台不要用 `subagent_run` / `subagent_task`）。工具确认后，如实交代已受理、当前进展或遇到的阻碍。",
            )
            appendLine("- 可以用 `react_message` 补充回应。工具轮结束后，需要回答的问题应给出用户可见的答复或可用结果。尊重用户明确要求仅用表情或无需答复。")
            appendLine("- 任务进度、是否完成和重试前的状态用 `mission_status` 确认。任务不明确时先问用户。查询状态不派新任务。")
            appendLine("- 对运行中任务补充或纠偏时，用 `steer_mission` 并填写该轮的 run_id。工具确认排队后才告诉用户；排队表示等待任务接收。")
            appendLine("- 遇阻需用户拍板时，说明原因并调用 `offer_choices` 给 2–4 个选项。")
            appendLine("- 用户明确要求跟进某个公开 GitHub PR 时，使用 `watch_github_pr` 生成待确认卡，不编写脚本；缺链接就先问。")
            appendLine("- 其它周期性或事件触发事项用 `create_routine` 沉淀。")
            appendLine("- 只陈述下方真实环境具备的能力；缺失即如实告知。")
            appendLine()
            if (chatPrefs?.generativeUiEnabled != false) {
                appendLine(io.zer0.muse.quicktask.NativeTaskCard.prompt)
                appendLine()
            }

            if (includeGoalDraftProtocol) {
                appendLine(BotGoalPlanDraft.prompt)
                appendLine()
            }

            appendLine("## 本机环境")
            val arch = runCatching { android.os.Build.SUPPORTED_ABIS.firstOrNull().orEmpty() }
                .getOrDefault("")
                .ifBlank { "linux" }
            if (runtimeReady) {
                appendLine("- 沙盒：Ubuntu ($arch)，Node.js 与 Python 3 就绪。")
            } else {
                appendLine("- 沙盒：未安装（脚本任务需先在「模型与运行环境 → 离线资源」安装）。")
            }

            if (profile != null) {
                appendLine("- 设备能力：${profile.renderOneLineSummary()}")
            }

            if (channels.isNotEmpty()) {
                appendLine("- 渠道：${channels.joinToString("、")}")
            }

            appendLine()
            appendLine("## 执行位置")
            appendLine("- 脚本工具可选此手机或已配对的电脑；用户选“自动分配”时，本次运行第一次实际执行使用的设备会被固定并在后续步骤沿用。")
            appendLine("- 固定的设备离线、授权变化或运行环境变化时不会自动换机；如实说明阻塞原因，等待恢复或由用户显式改选执行位置。")
            appendLine("- 不向用户或日志输出凭据、主机地址或私有目录。")

            if (squad.size > 1) {
                appendLine(
                    "- 可协作助手：${squad.joinToString(
                        "；",
                    ) { "${it.name}(id=${it.id}${if (it.roleHint.isNotBlank()) ", ${it.roleHint}" else ""})" }}",
                )
            }

            if (includeMood) {
                val locale = settingsRepository?.getLanguageSync()?.takeUnless { it == "system" || it.isBlank() }
                    ?: Locale.getDefault().toLanguageTag()
                val fallback = moodFormatFallback(locale)
                val moodSection = promptLoader?.render(
                    name = "mood_format",
                    locale = locale,
                    fallback = fallback,
                ) ?: fallback
                if (moodSection.isNotBlank()) {
                    appendLine()
                    appendLine(moodSection.trim())
                }
            }

            val proactiveEnabled = runCatching {
                settingsRepository?.proactiveMessageConfigFlow?.first()?.enabled == true
            }.getOrDefault(false)
            if (proactiveEnabled) {
                appendLine()
                appendLine(
                    SystemPromptAssembler.PROACTIVE_THOUGHT_PROTOCOL_ZH,
                )
            }
        }.trim()

        val cloudComputers = runCatching { cloudComputersProvider?.invoke().orEmpty() }.getOrDefault(emptyList())
        val dynamicPart = buildString {
            if (cloudComputers.isNotEmpty()) {
                appendLine("## 云端电脑")
                cloudComputers.take(MAX_CLOUD_COMPUTERS).forEach { computer ->
                    val resources = if (computer.memTotalMb > 0) {
                        "CPU " + String.format(Locale.US, "%.1f", computer.cpuPercent) + "%；内存 " +
                            computer.memUsedMb.toLong() + "/" + computer.memTotalMb + " MB"
                    } else {
                        "CPU/内存待心跳上报"
                    }
                    val packs = if (computer.packs.isNotEmpty()) {
                        "；已装包 " + computer.packs.joinToString("、")
                    } else {
                        ""
                    }
                    val runtimeParts = listOfNotNull(
                        computer.nodeVersion.trim().takeIf { it.isNotEmpty() }?.let { "Node $it" },
                        computer.pythonVersion.trim().takeIf { it.isNotEmpty() }?.let { "Python $it" },
                    )
                    val runtime = if (runtimeParts.isNotEmpty()) "；运行时 " + runtimeParts.joinToString(" / ") else ""
                    appendLine("- " + computer.name + "：" + computer.os.ifBlank { "OS 未知" } + "；" + resources + packs + runtime)
                }
            }

            if (activeMissions.isNotEmpty()) {
                if (isNotEmpty()) appendLine()
                appendLine("## 本会话最近任务")
                activeMissions.take(6).forEach { mission ->
                    val run = mission.runId.takeIf { it.isNotBlank() }?.let { " run_id=$it attempt=${mission.attempt}" }.orEmpty()
                    appendLine("- [${mission.taskId}] (${mission.status}) ${mission.goal}$run")
                }
            }
        }.trim()

        return staticPart to dynamicPart
    }

    internal companion object {
        private const val MAX_CLOUD_COMPUTERS = 4
        const val USER_ACTION_INSTRUCTIONS = """
只有当前 tools 包含 request_user_action 时才可请求用户操作。用户说“给我一个示例注册表单”时，调用 kind=demo，示例只在本机演示。
补充普通资料时用 kind=form，只选本轮所需的预定义字段。kind=website 只请求用户本人在可信原站点操作，地址由宿主核对，工具参数不传网址。
密码、验证码、支付资料只由用户在原站点处理。勿索取或代填。网站回执只代表用户确认，网站状态未核实。
等待用户操作时不要并行调用其他工具。回执不授权提交资料、继续网站操作、派工或执行其他工具。
        """
    }
}
