package io.zer0.muse.mcp

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean

/** Kept out of remembered chat state, saved state, tool output and conversation history. */
internal class McpLoginOwner(
    val session: String,
    val assistant: String,
    val turn: String,
    val space: String,
    val current: suspend () -> Boolean,
)

internal class McpLoginPrompt(
    val owner: McpLoginOwner,
    val server: McpServerConfig,
    val access: McpAccess,
    val target: String? = null,
    val scopes: String = "",
    val valid: suspend () -> Boolean = { true },
) {
    val decision = CompletableDeferred<Boolean>()
    val clicked = AtomicBoolean()

    suspend fun await(signal: kotlinx.coroutines.Deferred<*>? = null): Boolean {
        if (!McpLoginSurface.visible(owner) || !owner.current() || !valid()) return false
        McpLoginSurface.queue.update { it + this }
        return try {
            withTimeoutOrNull(McpLoginPolicy.WAIT_MS) {
                select {
                    decision.onAwait { it }
                    signal?.onAwait { it != false }
                }
            } == true && owner.current() && valid()
        } finally {
            decision.complete(false)
            McpLoginSurface.queue.update { it - this }
        }
    }

    suspend fun approve() {
        val systemBrowser = McpLoginSurface.host(owner) ?: return
        if (!clicked.compareAndSet(false, true)) return
        val approved = owner.current() && valid()
        if (decision.isCompleted) return
        val active = approved && McpLoginSurface.host(owner) === systemBrowser && systemBrowser.resumed()
        decision.complete(active && (target == null || access == McpAccess.REGISTER || systemBrowser.launch(target)))
    }
}

internal class McpLoginSurface(
    val launch: (String) -> Boolean,
    val session: String,
    val assistant: String,
    val resumed: () -> Boolean,
) {
    fun matches(owner: McpLoginOwner) = owner.session == session && owner.assistant == assistant

    companion object {
        val queue = MutableStateFlow<List<McpLoginPrompt>>(emptyList())
        val surfaces = MutableStateFlow<List<McpLoginSurface>>(emptyList())
        fun host(owner: McpLoginOwner) = surfaces.value.singleOrNull { it.matches(owner) }
        fun visible(owner: McpLoginOwner) = host(owner) != null
    }
}
