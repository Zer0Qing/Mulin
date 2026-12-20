package io.zer0.muse.tools

import io.zer0.ai.core.ToolCall
import io.zer0.muse.tools.TaskActionJournal.Phase
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/** Created before the approval UI. Never restored or constructed from provider output. */
internal class TaskAction(
    private val call: ToolCall,
    private val context: ToolExecutionContext?,
    private val snapshot: ToolRouteSnapshot?,
    private val target: String = "",
    private val sourceRestricted: Boolean = false,
    private val noReplay: Boolean = false,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private val definition = snapshot?.registrations?.get(call.name)?.definition
    val needsApproval = TaskActionPolicy.requiresApproval(call.name) || definition?.mcpOrigin != null ||
        (definition?.category == "mcp" && call.name != "mcp_login")
    private val started = clock()
    private val used = AtomicBoolean()
    var enteredExecutor = false
        private set
    private val anchor = context?.taskActionSourceId ?: context?.requestUserMessageId ?: context?.memoryUserMessageId ?: context?.taskId
    private val tracked = needsApproval || noReplay

    private val claim by lazy {
        TaskActionJournal.Claim(
            // A delegate gets a separate approval, but shares the root question's dispatch history.
            owner = fingerprint(context?.spaceId, context?.sessionId, anchor),
            action = fingerprint(call.name, target, context?.executionTarget, canonicalArguments(call.arguments)),
            attempt = UUID.randomUUID().toString(),
        )
    }

    private val initiallyLimited = sourceRestricted || TaskActionPolicy.hardLimit(context?.memoryUserText.orEmpty()) ||
        TaskActionPolicy.challengeRequest(call.name, call.arguments)

    private fun limited() = initiallyLimited || context?.taskActionsRestricted?.invoke() == true

    suspend fun refusal(): String? {
        val restricted = limited()
        val readOnly = TaskActionPolicy.allowedWhileRestricted(call.name, snapshot)
        if (context?.sessionId.isNullOrBlank() || anchor.isNullOrBlank() || context.spaceId.isBlank()) {
            if (restricted && !readOnly) return TaskActionPolicy.RESTRICTED
            return if (tracked) TaskActionPolicy.STALE else null
        }
        if (readOnly && !restricted) return null
        val blocked = TaskActionJournal.inspect(claim, restricted)
        val continuation = TaskActionPolicy.followUpOnly(context.memoryUserText.orEmpty())
        return when {
            readOnly -> null
            blocked != null -> blocked
            restricted || continuation && (tracked || call.name != "read_file" ||
                snapshot != null && snapshot.routeFor(call.name) != ToolRouteSnapshot.Route.Local) -> TaskActionPolicy.RESTRICTED
            else -> null
        }
    }

    fun authorizationCurrent(execution: ToolExecutionContext?): Boolean =
        !limited() && (context?.taskActionsRestricted === execution?.taskActionsRestricted || execution?.taskActionsRestricted?.invoke() != true) &&
            (!needsApproval || clock() - started in 0L..APPROVAL_WINDOW_MS)

    suspend fun dispatch(
        actual: ToolCall,
        execution: ToolExecutionContext?,
        approved: Boolean,
        current: suspend () -> Boolean,
        execute: suspend () -> String,
    ): String {
        if (tracked && used.get()) return TaskActionPolicy.STALE
        refusal()?.let { return it }
        if (!tracked) {
            if (!current() || execution?.mayExecute?.invoke() == false) return TaskActionPolicy.STALE
            if (limited() && !TaskActionPolicy.allowedWhileRestricted(call.name, snapshot)) return TaskActionPolicy.RESTRICTED
            return execute()
        }
        if (actual != call || !sameScope(execution) || !used.compareAndSet(false, true)) return TaskActionPolicy.STALE
        suspend fun valid(): Boolean {
            if (!current() || execution?.mayExecute?.invoke() == false) return false
            currentCoroutineContext().ensureActive()
            return authorizationCurrent(execution)
        }
        if ((needsApproval && !approved) || !authorizationCurrent(execution) || !valid()) return TaskActionPolicy.STALE
        TaskActionJournal.reserve(claim)?.let { return it }
        try {
            if (!TaskActionJournal.advance(claim, Phase.INTENT, Phase.DISPATCHED)) return TaskActionPolicy.UNVERIFIED
            if (!valid()) return TaskActionPolicy.STALE
            enteredExecutor = TaskActionJournal.enter(claim)
            if (!enteredExecutor) return TaskActionPolicy.RESTRICTED
        } finally {
            if (!enteredExecutor) withContext(NonCancellable) { TaskActionJournal.withdraw(claim) }
        }
        // Cancellation, a crashed process or an exception leave DISPATCHED frozen. A returned
        // tool receipt does not certify a provider's balance, eligibility or completion.
        val receipt = ToolResultSemantics.Capture(call.name)
        val result = withContext(receipt) { execute() }
        if (receipt.outcome == ToolResultSemantics.Verdict.NOT_DISPATCHED) {
            return withContext(NonCancellable) { TaskActionJournal.withdraw(claim) ?: result }
        }
        // A display result that requires verification cannot close the root as received.
        val received = !TaskActionPolicy.isUnknownOutcome(result, call.name, definition) &&
            TaskActionPolicy.received(
                result, receipt.outcome, providerReceiptRequired = definition?.mcpOrigin != null,
            )
        val phase = if (received) Phase.RECEIVED else Phase.UNKNOWN
        return if (TaskActionJournal.advance(claim, Phase.DISPATCHED, phase) && received) result else TaskActionPolicy.UNVERIFIED
    }

    private fun sameScope(actual: ToolExecutionContext?): Boolean =
        actual != null && context != null && context.spaceId == actual.spaceId && context.scope == actual.scope &&
            context.assistantId == actual.assistantId && context.sessionId == actual.sessionId && context.taskId == actual.taskId &&
            context.requestUserMessageId == actual.requestUserMessageId && context.memoryUserMessageId == actual.memoryUserMessageId &&
            context.executionTarget == actual.executionTarget && context.resourceScope == actual.resourceScope &&
            context.taskActionSourceId == actual.taskActionSourceId

    private fun canonicalArguments(raw: String): String {
        val json = runCatching { Json.parseToJsonElement(raw) }.getOrNull() ?: return raw
        return ordered(json).toString()
    }

    private fun ordered(value: JsonElement): JsonElement = when (value) {
        is JsonObject -> JsonObject(value.toSortedMap().mapValues { ordered(it.value) })
        is JsonArray -> JsonArray(value.map(::ordered))
        is JsonPrimitive -> value
    }

    private fun fingerprint(vararg fields: String?): String {
        val bytes = JsonArray(fields.map { JsonPrimitive(it) }).toString().encodeToByteArray()
        return MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }

    private companion object {
        const val APPROVAL_WINDOW_MS = 120_000L
    }
}
