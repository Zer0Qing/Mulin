package io.zer0.muse.data.agentbot

import androidx.room.withTransaction
import io.zer0.muse.data.session.MuseDb

class AgentBotDataCleanup(private val database: MuseDb) {

    suspend fun deleteForSession(sessionId: String) {
        database.withTransaction {
            deleteSessionRows(sessionId)
        }
    }

    suspend fun deleteForAssistant(assistantId: String) {
        database.withTransaction {
            deleteAssistantRows(assistantId)
        }
    }

    suspend fun deleteAssistantRowsInCurrentTransaction(assistantId: String) {
        deleteAssistantRows(assistantId)
    }

    suspend fun deleteSessionRowsInCurrentTransaction(sessionId: String) {
        val tasks = database.botTaskDao().listByOriginSession(sessionId)
        deleteTasks(tasks)
        // 跟进与目标都是从这段对话里长出来的，会话删除后不能再留在工作台。
        database.agentGoalDao().deleteBySession(sessionId)
        database.agentWatcherDao().endRemoteBySession(sessionId)
        database.agentWatcherDao().deleteBySession(sessionId)
        database.botEventDao().deleteBySession(sessionId)
        database.approvalRequestDao().deleteBySession(sessionId)
        database.publicationOutboxDao().deleteBySession(sessionId)
        database.botAnnotationDao().deleteBySession(sessionId)
        database.botMessageCardDao().deleteBySession(sessionId)
        database.botBindingDao().deleteBySession(sessionId)
    }

    private suspend fun deleteSessionRows(sessionId: String) {
        deleteSessionRowsInCurrentTransaction(sessionId)
    }

    private suspend fun deleteAssistantRows(assistantId: String) {
        val tasks = database.botTaskDao().listByAssistant(assistantId)
        deleteTasks(tasks)
        // 会话清理会先解除绑定，需要在此之前找到所有归属同一助手的跟进。
        database.agentWatcherDao().endRemoteByAssistant(assistantId)
        database.agentWatcherDao().deleteByAssistant(assistantId)
        database.agentGoalDao().deleteByAssistant(assistantId)
        database.botBindingDao().listByAssistant(assistantId)
            .map(BotBindingEntity::canonicalAgentSessionId)
            .filter(String::isNotBlank)
            .distinct()
            .forEach { sessionId -> deleteSessionRowsInCurrentTransaction(sessionId) }
        database.botRoutineDao().deleteByBot(assistantId)
        database.botBindingDao().deleteByAssistant(assistantId)
    }

    private suspend fun deleteTasks(tasks: List<BotTaskEntity>) {
        if (tasks.isEmpty()) return
        val taskIds = tasks.map(BotTaskEntity::taskId)
        val runIds = taskIds.flatMap { taskId ->
            database.taskRunDao().listByTask(taskId).map(TaskRunEntity::runId)
        }
        // 旧设备的 SQLite 单次绑定参数上限可能只有 999。
        runIds.chunked(500).forEach { database.taskStepDao().deleteByRuns(it) }
        taskIds.chunked(500).forEach { ids ->
            database.taskRunDao().deleteByTasks(ids)
            database.botEventDao().deleteByTasks(ids)
            database.approvalRequestDao().deleteByTasks(ids)
            database.botMessageCardDao().deleteByTasks(ids)
            database.botTaskDao().deleteByIds(ids)
        }
    }
}
