package io.zer0.muse.data.milestone

import io.zer0.common.Logger
import io.zer0.muse.data.session.MessageDao
import kotlinx.coroutines.CancellationException

/**
 * Phase 2 2B: 里程碑检查器 — 在消息发送/会话创建时检查是否触发里程碑。
 *
 * 触发条件:
 *  - first_message: 第一条消息
 *  - msg_100: 第 100 条消息
 *  - msg_1000: 第 1000 条消息
 */
class MilestoneChecker(
    private val milestoneDao: MilestoneDao,
    private val messageDao: MessageDao,
) {
    companion object {
        private const val TAG = "MilestoneChecker"

        data class MilestoneDefinition(
            val condition: String,
            val title: String,
            val messageTemplate: String,
        )

        val DEFINITIONS = listOf(
            MilestoneDefinition("first_message", "初次对话", "你们的故事从这条消息开始 ✨"),
            MilestoneDefinition("msg_100", "第 100 条消息", "一百次对话，一百次灵感的碰撞 💡"),
            MilestoneDefinition("msg_1000", "第 1000 条消息", "一千次对话，每一次都是独特的 ✨"),
        )
    }

    /**
     * 检查并触发里程碑。应在消息发送后调用。
     */
    suspend fun checkAndTrigger(sessionId: String, assistantId: String? = null) {
        try {
            checkMessageMilestones(sessionId, assistantId)
        } catch (error: CancellationException) {
            throw error
        } catch (e: Exception) {
            Logger.w(TAG, "Milestone check failed", e)
        }
    }

    private suspend fun checkMessageMilestones(sessionId: String, assistantId: String?) {
        val messageCount = messageDao.countBySession(sessionId)
        val thresholds = mapOf(
            "first_message" to 1L,
            "msg_100" to 100L,
            "msg_1000" to 1000L,
        )
        for ((condition, threshold) in thresholds) {
            if (messageCount >= threshold) {
                insertIfNew(condition, threshold, assistantId, sessionId, sourceOffset = threshold - 1)
            }
        }
    }

    private suspend fun insertIfNew(
        condition: String,
        triggerValue: Long,
        assistantId: String?,
        sessionId: String,
        sourceOffset: Long? = null,
    ) {
        val existing = milestoneDao.findByCondition(condition)
        if (existing != null) return

        val def = DEFINITIONS.find { it.condition == condition } ?: return
        milestoneDao.upsert(
            MilestoneEntity(
                conditionType = condition,
                triggerValue = triggerValue,
                title = def.title,
                message = def.messageTemplate,
                assistantId = assistantId,
                sessionId = sessionId,
                sourceMessageId = sourceOffset?.let { messageDao.getSessionMessageIdAtOffset(sessionId, it) },
            ),
        )
        Logger.i(TAG, "Milestone triggered: $condition (value=$triggerValue)")
    }
}
