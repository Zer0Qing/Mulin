package io.zer0.muse.tools

import io.zer0.ai.core.ToolCall
import io.zer0.common.AppJson
import io.zer0.common.ProcessWriteGate
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.JsonObject
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** In-memory approval for exactly one handler invocation. A recovery record cannot re-create it. */
internal class McpCallApproval(
    private val call: ToolCall,
    private val registration: ToolRegistry.Registration,
    private val owner: ToolExecutionContext,
) : AbstractCoroutineContextElement(Key) {
    private val claimed = AtomicBoolean()
    private val generation = ProcessWriteGate.generation

    private fun bound(context: ToolExecutionContext): Boolean =
        !owner.assistantId.isNullOrBlank() && !owner.sessionId.isNullOrBlank() && owner.spaceId.isNotBlank() &&
            !(owner.delegationOrigin?.turnId ?: owner.requestUserMessageId).isNullOrBlank() &&
            owner.mayExecute != null && !owner.isSubagentContext && call.id.isNotBlank() && call.id == owner.toolCallId &&
            context.copy(expectedRouteRegistration = owner.expectedRouteRegistration, mayExecute = owner.mayExecute) == owner

    private fun claim(name: String, args: JsonObject, context: ToolExecutionContext): Boolean {
        val approved = runCatching { AppJson.parseToJsonElement(call.arguments) }.getOrNull()
        return call.name == name && args == approved && registration === context.expectedRouteRegistration &&
            bound(context) && !ProcessWriteGate.restoring && generation == ProcessWriteGate.generation &&
            claimed.compareAndSet(false, true)
    }

    companion object Key : CoroutineContext.Key<McpCallApproval> {
        suspend fun consume(name: String, args: JsonObject, context: ToolExecutionContext?): Boolean {
            val coroutine = currentCoroutineContext()
            coroutine.ensureActive()
            return context != null && coroutine[Key]?.claim(name, args, context) == true
        }
    }
}
