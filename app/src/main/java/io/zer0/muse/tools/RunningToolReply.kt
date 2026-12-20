
package io.zer0.muse.tools

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** One transient reply per turn, backed by a specific live invocation. */
internal class RunningToolReply(
    private val scope: CoroutineScope,
    private val current: () -> Boolean,
    private val show: (Boolean) -> Unit,
) : AbstractCoroutineContextElement(Key) {
    private val lock = Any()
    private val pending = mutableMapOf<Attempt, Job>()
    private var visibleAttempt: Attempt? = null
    private var shown = false
    private var closed = false

    fun attempt(name: String): Attempt? = synchronized(lock) {
        if (closed || shown || name in interactiveTools || !scope.isActive || !current()) null else Attempt(name)
    }

    fun close() = synchronized(lock) {
        closed = true
        pending.values.forEach { it.cancel() }
        pending.clear()
        if (visibleAttempt != null) {
            visibleAttempt = null
            show(false)
        }
    }

    inner class Attempt(private val name: String) : AbstractCoroutineContextElement(AttemptKey) {
        // Protected by the turn's lock, including callbacks from the blocking executor.
        private var used = false
        private var isDispatchLive: () -> Boolean = { true }

        fun bindDispatchLifetime(current: () -> Boolean) = synchronized(lock) {
            isDispatchLive = current
        }

        suspend fun <T> execute(toolName: String, block: suspend () -> T): T {
            if (toolName != name) return block()
            val execution = currentCoroutineContext()[Job]
            val tracked = synchronized(lock) {
                if (used || closed || shown || !scope.isActive || execution?.isActive == false || !isDispatchLive() || !current()) {
                    false
                } else {
                    used = true
                    pending[this] = scope.launch {
                        delay(REPLY_AFTER_MS)
                        // An exit or body already queued at this deadline gets to retire the attempt.
                        yield()
                        synchronized(lock) {
                            if (this@Attempt in pending && !closed && !shown && scope.isActive &&
                                execution?.isActive != false && isDispatchLive() && current()
                            ) {
                                visibleAttempt = this@Attempt
                                shown = true
                                show(true)
                            }
                        }
                    }
                    true
                }
            }
            if (!tracked) return block()
            try {
                return block()
            } finally {
                closeAttempt()
            }
        }

        fun closeAttempt() = synchronized(lock) {
            used = true
            pending.remove(this)?.cancel()
            if (visibleAttempt === this) {
                visibleAttempt = null
                show(false)
            }
        }
    }

    companion object Key : CoroutineContext.Key<RunningToolReply> {
        private const val REPLY_AFTER_MS = 8_000L
        private val interactiveTools = setOf(
            "mcp_login", "ask_user", "request_user_action", "read_user_file",
            "delegate_agent", "subagent_task", "team_workflow",
            "send_sticker", "list_stickers", "react_message",
        )
    }

    object AttemptKey : CoroutineContext.Key<Attempt>
}

internal suspend fun <T> observeRunningTool(name: String, block: suspend () -> T): T {
    val attempt = currentCoroutineContext()[RunningToolReply.AttemptKey]
    return if (attempt != null) attempt.execute(name, block) else block()
}
