package io.zer0.muse.ui.common.chat

import io.zer0.muse.data.agentbot.BotLiveIntentRules
import io.zer0.muse.ui.chat.isRestartContinueCommand

/** Match the entire direct utterance. Never strip commands, mentions, quotes or another clause. */
internal enum class TaskInquiry {
    PROGRESS, CONTINUE;

    companion object {
        private val question = Regex(
            """(?:请问|麻烦问下|问下|想问下)?(?:刚才的任务|这个任务|任务|你|你那边)?(?:现在|目前|当前)?""" +
                """(?:进度(?:如何|怎么样了?|怎样了?|到哪(?:里|一步|儿)?了?|呢|多少了?|是什么)?|""" +
                """进展(?:如何|怎么样了?|怎样了?|到哪(?:里|一步|儿)?了?|呢)?|""" +
                """(?:做|办|处理|执行|进行)到哪(?:里|一步|儿)?了?|有(?:什么|啥)?新?进展(?:了)?(?:吗|么)?|""" +
                """(?:还在|正在)(?:做|跑|处理|运行|执行)(?:吗|么)|(?:做|办|处理|执行)完了吗|完成了吗|""" +
                """(?:汇报|说|报告)(?:一下|下)?(?:当前|现在的)?进度)""",
        )
        private val phrases = setOf(
            "现在咋样了", "现在什么进度", "当前进度呢", "现在到哪一步了", "到哪一步了",
            "进度怎么样啦", "进度咋样了", "进度咋样", "做完了没", "做好了吗", "弄好了吗", "做得怎么样了",
            "progress update", "what's the current status", "where are we now",
            "any progress", "any updates", "status update", "what's the status", "are you still working",
            "進度怎麼樣了", "как продвигается",
        )

        fun parse(text: String): TaskInquiry? {
            if (text.length > 72 || text.isBlank()) return null
            if (isRestartContinueCommand(text)) return CONTINUE
            val line = text.trim().trimEnd { it in "?!？。！.…" }.trimEnd().lowercase()
            return PROGRESS.takeIf { BotLiveIntentRules.status.matches(line) || line in phrases || question.matches(line) }
        }
    }
}
