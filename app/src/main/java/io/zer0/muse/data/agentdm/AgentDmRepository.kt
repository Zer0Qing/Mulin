package io.zer0.muse.data.agentdm

import io.zer0.muse.data.milestone.CompanionshipMilestones
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.tools.TeamReplyKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * Agent DM 仓库。
 */
class AgentDmRepository(private val dao: AgentMessageDao, private val database: MuseDb? = null) {
    internal data class Inbox(val messages: List<AgentMessageEntity>, val unread: Int, val hasMore: Boolean)

    internal fun observeInbox(limit: Int) = combine(dao.observeInboxRows(limit + 1), dao.observeInboxUnreadCount()) { rows, unread ->
        Inbox(rows.take(limit), unread, rows.size > limit)
    }

    internal suspend fun markInboxRead() = dao.markInboxRead()

    internal data class UserInbox(val messages: List<AgentMessageEntity>, val hasMore: Boolean) {
        val isEmpty: Boolean get() = messages.isEmpty() && !hasMore
    }

    internal fun observeUserInbox(senderId: String?, unreadOnly: Boolean, limit: Int) =
        dao.observeUserInbox(senderId, unreadOnly, limit + 1).map { rows ->
            val visible = withoutRetiredMilestones(rows)
            UserInbox(visible.take(limit), hasMore = rows.size > limit)
        }

    internal fun observeUserInboxSenders() = dao.observeUserInboxSenders()
    internal fun observeUserInboxMessage(id: String) = dao.observeUserInboxMessage(id).map { message ->
        withoutRetiredMilestones(listOfNotNull(message)).singleOrNull()
    }
    internal suspend fun markUserInboxMessageRead(id: String) = dao.markUserInboxMessageRead(id)

    private suspend fun withoutRetiredMilestones(rows: List<AgentMessageEntity>): List<AgentMessageEntity> {
        val db = database ?: return rows
        val messageIds = rows.map(AgentMessageEntity::sourceMessageId).filter(String::isNotBlank)
        val retired = CompanionshipMilestones.retiredMessageIds(db, messageIds)
        return rows.filterNot { it.sourceMessageId in retired }
    }

    internal suspend fun legacyParentTaskId(message: AgentMessageEntity): String? {
        val request = TeamReplyKey.requestId(message.requestId) ?: return null
        return dao.findDelegationParentIds(request, message.fromAgentId).singleOrNull()
    }

    suspend fun sendMessage(fromAgentId: String, toAgentId: String, content: String, replyToId: String? = null): AgentMessageEntity =
        withContext(
            Dispatchers.IO,
        ) {
            val msg = AgentMessageEntity(
                id = UUID.randomUUID().toString(),
                fromAgentId = fromAgentId,
                toAgentId = toAgentId,
                content = content,
                replyToId = replyToId,
            )
            dao.upsert(msg)
            msg
        }

    /**
     * 幂等发送：同一个 requestId 只落一条。
     *
     * 唯一索引负责跨进程/并发兜底；先查是为了让绝大多数重放不做无谓写入。
     * 命中已有记录时原样返回旧行，不覆盖正文、已读状态或创建时间。
     */
    suspend fun sendMessageOnce(
        fromAgentId: String,
        toAgentId: String,
        content: String,
        requestId: String,
        taskId: String = "",
        replyToId: String? = null,
    ): AgentMessageEntity = withContext(Dispatchers.IO) {
        if (requestId.isBlank()) {
            return@withContext sendMessage(fromAgentId, toAgentId, content, replyToId)
        }
        dao.getByRequestId(requestId)?.let { return@withContext it }
        val msg = AgentMessageEntity(
            id = UUID.randomUUID().toString(),
            fromAgentId = fromAgentId,
            toAgentId = toAgentId,
            content = content,
            replyToId = replyToId,
            taskId = taskId,
            requestId = requestId,
        )
        val inserted = dao.insertIgnore(msg)
        if (inserted > 0) msg else dao.getByRequestId(requestId) ?: msg
    }

    suspend fun getInbox(agentId: String, limit: Int = 50) = dao.getInbox(agentId, limit)
    suspend fun getSent(agentId: String, limit: Int = 50) = dao.getSent(agentId, limit)
    internal suspend fun getTeamReply(requestId: String, sender: String, recipient: String): String? {
        val row = dao.getByRequestId(TeamReplyKey.mailbox(requestId)) ?: return null
        if (row.fromAgentId != sender || row.toAgentId != recipient) return null
        return TeamReplyKey.replyBody(row.requestId, row.content)
    }
    suspend fun getConversation(a: String, b: String, limit: Int = 100) = dao.getConversation(a, b, limit)
    suspend fun getUnreadCount(agentId: String) = dao.getUnreadCount(agentId)
    suspend fun markRead(id: String) = dao.markRead(id)
    suspend fun markAllRead(agentId: String) = dao.markAllRead(agentId)
    suspend fun cleanupOlderThan(days: Int = 30) = dao.deleteOlderThan(System.currentTimeMillis() - days * 86400000L)
    fun observeUnread(agentId: String) = dao.observeUnread(agentId)
}
