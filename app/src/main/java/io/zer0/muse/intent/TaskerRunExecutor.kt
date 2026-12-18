package io.zer0.muse.intent

import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

internal class TaskerRunExecutor(
    private val store: TaskerRunStore,
    private val authorization: suspend () -> String?,
    private val sessionUsable: suspend (String) -> Boolean,
    private val complete: suspend (TaskerRun, beforeSend: suspend () -> Unit) -> String,
    private val save: suspend (TaskerRun, String, Long) -> Boolean,
    private val hasSavedPair: suspend (TaskerRun) -> Boolean,
    private val notify: suspend (TaskerRun, String) -> TaskerNotice,
    private val timeoutMillis: Long = 120_000,
) {
    suspend fun execute(id: String) {
        if (!active.add(id)) return
        try {
            val run = store.receipt(id) ?: return
            when (run.state) {
                TaskerRunState.QUEUED -> runQueued(run)
                TaskerRunState.DISPATCHED -> reconcile(run)
                else -> Unit
            }
        } finally {
            active.remove(id)
        }
    }

    private suspend fun runQueued(run: TaskerRun) {
        val generation = ProcessWriteGate.generation
        var from = TaskerRunState.QUEUED
        var replyCommitted = false
        try {
            checkAuthorized(run, generation)
            val bound = store.sessionId()
            val sessionId = if (sessionUsable(bound)) bound else store.replaceSession(bound)
            val executing = run.copy(sessionId = sessionId)
            val reply = withTimeoutOrNull(timeoutMillis) {
                complete(executing) {
                    checkAuthorized(run, generation)
                    if (!store.dispatch(run.id, sessionId, generation)) {
                        throw TaskerExecutionStopped(TaskerRunState.RESTORE_CHANGED)
                    }
                    from = TaskerRunState.DISPATCHED
                    checkAuthorized(run, generation)
                }
            }
            if (reply == null) {
                store.finish(run.id, from, TaskerRunState.TIMED_OUT)
                return
            }
            check(from == TaskerRunState.DISPATCHED)
            checkAuthorized(run, generation)
            if (!saveReply(executing, reply, generation)) {
                checkAuthorized(run, generation)
                store.finish(run.id, from, TaskerRunState.SAVE_FAILED)
                return
            }
            replyCommitted = true
            val notice = deliverNotice(executing, reply, generation)
            store.finish(run.id, from, TaskerRunState.COMPLETED, notice)
        } catch (stopped: TaskerExecutionStopped) {
            store.finish(run.id, from, stopped.state)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (replyCommitted) throw failure
            Logger.w(TAG, "Tasker 执行失败 (${failure.javaClass.simpleName})")
            store.finish(run.id, from, TaskerRunState.MODEL_FAILED)
        }
    }

    private suspend fun saveReply(run: TaskerRun, reply: String, generation: Long): Boolean = try {
        save(run, reply, generation)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        Logger.w(TAG, "Tasker 会话写入失败 (${failure.javaClass.simpleName})")
        checkAuthorized(run, generation)
        false
    }

    private suspend fun deliverNotice(run: TaskerRun, reply: String, generation: Long): TaskerNotice = try {
        checkAuthorized(run, generation)
        notify(run, reply)
    } catch (stopped: TaskerExecutionStopped) {
        TaskerNotice.NOT_ATTEMPTED
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        Logger.w(TAG, "Tasker 结果通知失败 (${failure.javaClass.simpleName})")
        TaskerNotice.FAILED
    }

    private suspend fun reconcile(run: TaskerRun) {
        // 两条确定性 ID 的消息同时存在才确认提交。已派发的一轮永不重新请求模型。
        if (hasSavedPair(run)) {
            store.finish(run.id, run.state, TaskerRunState.COMPLETED, TaskerNotice.UNKNOWN)
        } else {
            store.finish(run.id, run.state, TaskerRunState.OUTCOME_UNKNOWN)
        }
    }

    private suspend fun checkAuthorized(run: TaskerRun, generation: Long) {
        val live = authorization()
        if (TaskerRunStore.restoreChanged(generation)) throw TaskerExecutionStopped(TaskerRunState.RESTORE_CHANGED)
        if (live != run.authorization) throw TaskerExecutionStopped(TaskerRunState.REVOKED)
    }

    private class TaskerExecutionStopped(val state: TaskerRunState) : Exception()

    private companion object {
        const val TAG = "TaskerRunExecutor"
        val active = ConcurrentHashMap.newKeySet<String>()
    }
}
