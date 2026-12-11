package io.zer0.muse.intent

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.await
import androidx.work.workDataOf
import io.zer0.ai.ChatService
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.common.Logger
import io.zer0.muse.MuseApp
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.notification.MuseNotificationManager
import io.zer0.muse.transformer.stripThinkTags
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.core.context.GlobalContext

class TaskerRunWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val id = inputData.getString(TaskerTriggerReceiver.EXTRA_RUN_ID) ?: return@withContext Result.failure()
        val app = applicationContext as? MuseApp
        if (app != null && withTimeoutOrNull(20_000L) { app.startupReady.first { it } } != true) {
            return@withContext Result.retry()
        }
        try {
            executor(applicationContext).execute(id)
            Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Logger.w(TAG, "Tasker 回执未能完成 (${failure.javaClass.simpleName})")
            Result.retry()
        }
    }

    private fun executor(context: Context): TaskerRunExecutor {
        val koin = GlobalContext.get()
        val settings = koin.get<SettingsRepository>()
        val sessions = koin.get<SessionRepository>()
        val assistants = koin.get<AssistantRepository>()
        val chat = koin.get<ChatService>()
        return TaskerRunExecutor(
            store = TaskerRunStore.forContext(context),
            authorization = { settings.taskerAuthorizationFlow.first() },
            sessionUsable = { id -> sessions.getSessionById(id)?.let { it.deletedAt == null && it.assistantId == "default" } ?: true },
            complete = { run, beforeSend ->
                val assistant = assistants.getById("default")
                val user = run.message(MessageRole.USER, requireNotNull(run.prompt))
                beforeSend()
                val completion = chat.completeText(
                    utilityPurpose = io.zer0.ai.core.UtilityPurpose.AUTOMATION,
                    messages = listOf(user),
                    temperature = assistant?.temperature,
                    maxTokens = assistant?.maxTokens,
                )
                stripThinkTags(completion.text).ifBlank { "(空回复)" }
            },
            save = { run, reply, generation ->
                sessions.saveTaskerTurn(
                    sessionId = requireNotNull(run.sessionId),
                    title = TaskerTriggerReceiver.TASKER_SESSION_TITLE,
                    user = run.message(MessageRole.USER, requireNotNull(run.prompt)),
                    assistant = run.message(MessageRole.ASSISTANT, reply),
                    generation = generation,
                    isAuthorized = { settings.taskerAuthorizationFlow.first() == run.authorization },
                )
            },
            hasSavedPair = { run ->
                sessions.hasTaskerTurn(
                    requireNotNull(run.sessionId),
                    run.messageId(MessageRole.USER.name),
                    run.messageId(MessageRole.ASSISTANT.name),
                )
            },
            notify = { run, reply ->
                val policy = settings.notificationPolicyFlow.first()
                MuseNotificationManager(context).postTaskerCompletionNotice(
                    policy = policy,
                    runId = run.id,
                    sessionId = requireNotNull(run.sessionId),
                    title = TaskerTriggerReceiver.TASKER_SESSION_TITLE,
                    reply = reply,
                )
            },
        )
    }

    private fun TaskerRun.message(role: MessageRole, content: String): UIMessage =
        UIMessage(id = Uuid.parse(messageId(role.name)), role = role, content = content)

    internal companion object {
        private const val TAG = "TaskerRunWorker"

        suspend fun enqueue(context: Context, id: String) {
            val request = OneTimeWorkRequestBuilder<TaskerRunWorker>()
                .setInputData(workDataOf(TaskerTriggerReceiver.EXTRA_RUN_ID to id))
                .build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork("tasker-run:$id", ExistingWorkPolicy.KEEP, request)
                .await()
        }

        suspend fun recoverPending(context: Context) {
            TaskerRunStore.forContext(context).pending().forEach { enqueue(context, it.id) }
        }
    }
}
