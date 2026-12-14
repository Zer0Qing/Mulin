package io.zer0.muse.ui.agentbot

import io.zer0.muse.data.agentbot.AgentTurnIdentity
import io.zer0.muse.data.agentbot.BotLiveIntentText

internal enum class BotPlanChatCommand {
    HIDE, SHOW, VIEW, STOP, PAUSE, START;

    companion object {
        private const val polite = """(?:请|請)?(?:帮我|幫我|给我|給我)?\s*"""
        private const val plan = """(?:上面)?(?:当前|當前|这个|這個|该|該)?(?:计划|計畫|計劃)"""
        private const val surface = """$plan(?:栏|欄|卡片|卡)?"""
        private const val tail = """(?:掉|一下|吧)?"""
        private val commands = mapOf(
            HIDE to Regex("""$polite(?:(?:关闭|關閉|关掉|關掉|收起|隐藏|隱藏)$surface|把$surface(?:关掉|關掉|关闭|關閉|收起|隐藏|隱藏))$tail|(?:please )?(?:hide|close|collapse)(?: the)? plan(?: bar| card)?"""),
            SHOW to Regex("""$polite(?:(?:打开|打開|显示|顯示|展开|展開)$surface|把$surface(?:打开|打開|显示|顯示|展开|展開))$tail|(?:please )?(?:open|show|expand)(?: the)? plan(?: bar| card)?"""),
            VIEW to Regex("""$polite(?:查看|看看|看一下)$plan$tail|(?:please )?(?:view|inspect)(?: the| current| the current)? plan"""),
            STOP to Regex("""$polite(?:(?:停止|取消|终止|終止)$plan|把$plan(?:停止|取消|终止|終止))$tail|(?:please )?(?:stop|cancel)(?: this| the| the current)? plan"""),
            PAUSE to Regex("""$polite(?:(?:暂停|暫停)$plan|把$plan(?:暂停|暫停))$tail|(?:please )?pause(?: this| the| the current)? plan"""),
            START to Regex("""$polite(?:启动|啟動|开始|開始|继续|繼續|恢复|恢復)(?:执行|執行)?$plan$tail|(?:please )?(?:start|resume)(?: this| the| the current)? plan"""),
        )

        private val planBarTarget = Regex("""(?:计划|計畫|計劃)(?:栏|欄)|\bplan bar\b""")

        fun targetsPlanBar(text: String): Boolean =
            BotLiveIntentText.clauses(text).singleOrNull()?.text?.lowercase()?.let(planBarTarget::containsMatchIn) == true

        fun parse(text: String): BotPlanChatCommand? {
            val clause = BotLiveIntentText.clauses(text).singleOrNull() ?: return null
            if (!clause.isDirect || clause.containsProtectedText) return null
            return commands.entries.firstOrNull { (_, pattern) -> pattern.matches(clause.text.lowercase()) }?.key
        }
    }
}

internal data class BotPlanChatRequest(
    val command: BotPlanChatCommand,
    val source: AgentTurnIdentity,
    val generation: Long,
    val screenGeneration: Long,
    val spaceId: String,
    val selection: String?,
    val quotedMessageId: String?,
    val targetsPlanBar: Boolean = false,
)
