package io.zer0.muse.data

import androidx.room.withTransaction
import io.zer0.common.AppJson
import io.zer0.common.Hashing
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.agentbot.BotTaskEntity
import io.zer0.muse.data.agentbot.executionSpaceId
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.todo.SessionTodoRepository
import io.zer0.muse.tools.TodoTool
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import org.koin.core.context.GlobalContext

private const val DAILY_TASK_PREFIX = "daily-action:"
internal const val DAILY_ACTION_TITLE_LIMIT = 160
internal const val DAILY_ACTION_TEXT_LIMIT = 800
internal const val DAILY_ACTION_STEP_LIMIT = 400

@Serializable
internal data class Ui107DailyActionPlan(
    val title: String,
    val objective: String,
    val steps: List<String>,
    val deliverable: String,
) {
    fun isValid(): Boolean = title.isValidField(DAILY_ACTION_TITLE_LIMIT) &&
        objective.isValidField(DAILY_ACTION_TEXT_LIMIT) &&
        deliverable.isValidField(DAILY_ACTION_TEXT_LIMIT) &&
        steps.size in 1..12 && steps.all { it.isValidField(DAILY_ACTION_STEP_LIMIT) }

    private fun String.isValidField(limit: Int): Boolean =
        isNotBlank() && length <= limit && none { it.isISOControl() && it != '\n' }
}

internal fun isUi107DailyActionId(taskId: String): Boolean = taskId.startsWith(DAILY_TASK_PREFIX)

internal val BotTaskEntity.isUi107DailyAction: Boolean get() = isUi107DailyActionId(taskId)

internal fun DailyBriefingRecord.ui107DailyActionId(): String? {
    if (assistantId.isNullOrBlank() || source == null) return null
    return DAILY_TASK_PREFIX + Hashing.sha256Hex(
        AppJson.encodeToString(DailyBriefingRecord.serializer(), ui107DailyActionVersion()),
    )
}

private fun DailyBriefingRecord.ui107DailyActionVersion(): DailyBriefingRecord = copy(
    slotKey = slotKey.takeIf { feedKey.isNullOrBlank() },
    read = false,
    placement = BriefingPlacement.FEED,
)

internal fun BotTaskEntity.matchesUi107DailyAction(entry: DailyBriefingRecord): Boolean =
    entry.source?.let { source ->
        taskId == entry.ui107DailyActionId() && botId == entry.assistantId &&
            originSessionId == source.sessionId && requestMessageId == source.messageId &&
            executionSpaceId() == source.spaceId
    } == true

internal class Ui107DailyActionSources(
    private val settings: SettingsRepository,
    private val conversations: BriefingConversations,
) {
    suspend fun isCurrent(entry: DailyBriefingRecord, generation: Long): Boolean {
        val id = entry.ui107DailyActionId() ?: return false
        return openCurrent(id, generation)?.ui107DailyActionVersion() == entry.ui107DailyActionVersion()
    }

    suspend fun currentFor(task: BotTaskEntity, generation: Long): DailyBriefingRecord? =
        openCurrent(task.taskId, generation)?.takeIf(task::matchesUi107DailyAction)

    suspend fun excerpts(entry: DailyBriefingRecord): List<String>? {
        val primary = entry.source ?: return null
        val assistant = entry.assistantId ?: return null
        return (listOf(primary) + entry.article?.supportingSources.orEmpty()).map { source ->
            conversations.sourceExcerpt(source, assistant, primary.spaceId) ?: return null
        }
    }

    private suspend fun openCurrent(id: String, generation: Long): DailyBriefingRecord? {
        if (ProcessWriteGate.restoring || generation != ProcessWriteGate.generation) return null
        val space = settings.currentSpaceIdFlow.first()
        val entry = settings.dailyBriefingsFlow.first().firstOrNull {
            it.source?.spaceId == space && it.placement != BriefingPlacement.HIDDEN && it.ui107DailyActionId() == id
        } ?: return null
        if (!conversations.canOpenSource(entry) || ProcessWriteGate.restoring || generation != ProcessWriteGate.generation) {
            return null
        }
        return entry
    }
}

internal fun ui107DailyActionSources(): Ui107DailyActionSources {
    val koin = GlobalContext.get()
    return Ui107DailyActionSources(koin.get(), koin.get())
}

internal suspend fun updateUi107DailyTodo(
    database: MuseDb,
    repository: SessionTodoRepository,
    sources: Ui107DailyActionSources,
    entry: DailyBriefingRecord,
    generation: Long,
    snapshot: TodoTool.TodoList,
    index: Int,
    completed: Boolean,
): Boolean {
    val session = entry.source?.sessionId ?: return false
    return withContext(NonCancellable) {
        val saved = database.withTransaction {
            if (!sources.isCurrent(entry, generation)) return@withTransaction false
            val current = repository.load(session)
            val next = updateUi107DailyTodoList(current, snapshot, index, completed) ?: return@withTransaction false
            if (next != current) repository.save(session, next)
            check(sources.isCurrent(entry, generation)) { "Daily todo source changed during update" }
            true
        }
        if (saved && !ProcessWriteGate.restoring && generation == ProcessWriteGate.generation) {
            TodoTool.syncFromDatabase(session, repository.load(session))
        }
        saved
    }
}

internal fun updateUi107DailyTodoList(
    current: TodoTool.TodoList,
    snapshot: TodoTool.TodoList,
    index: Int,
    completed: Boolean,
): TodoTool.TodoList? {
    if (current != snapshot) return null
    val item = current.todos.getOrNull(index) ?: return null
    val status = if (completed) "completed" else "pending"
    if (status == item.status) return current
    val updated = item.copy(
        status = status,
        statusSource = TodoTool.TodoStatusSource(kind = TodoTool.TodoStatusSourceKind.USER),
    )
    return current.copy(todos = current.todos.toMutableList().apply { this[index] = updated })
}
