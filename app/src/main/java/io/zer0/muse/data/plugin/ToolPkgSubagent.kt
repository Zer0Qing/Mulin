package io.zer0.muse.data.plugin

import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.NormalizedChatResult
import io.zer0.ai.core.ToolDefinition
import io.zer0.ai.core.UIMessage
import io.zer0.common.AppJson
import io.zer0.muse.util.TokenEstimator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import java.util.UUID

internal data class ToolPkgModelSnapshot(val contextTokens: Int, val outputTokens: Int) {
    fun json(): JsonObject = buildJsonObject {
        put("contextLength", contextTokens / 1024.0)
        put("summaryTokenThreshold", SUMMARY_THRESHOLD)
    }

    companion object {
        const val SUMMARY_THRESHOLD = 0.8
        const val DEFAULT_CONTEXT_TOKENS = 8192
    }
}

internal class ToolPkgSubagentLease(
    timeoutMs: Long,
    private val isCurrent: suspend () -> Boolean,
    private val isFastCurrent: () -> Boolean = { true },
    private val now: () -> Long = System::nanoTime,
) {
    private val expires = now() + timeoutMs * 1_000_000

    fun checkFast() {
        if (expires - now() <= 0 || !isFastCurrent()) throw CancellationException("ToolPkg subtask authority expired")
    }

    suspend fun check() {
        checkFast()
        if (!isCurrent()) throw CancellationException("ToolPkg subtask source changed")
    }

    suspend fun <T> supervise(body: suspend CoroutineScope.() -> T): T = coroutineScope {
        check()
        val owner = this
        val watcher = launch {
            while (isActive) {
                delay(ToolPkgTransfers.POLL_MS)
                try {
                    check()
                } catch (cancelled: CancellationException) {
                    if (isActive) owner.cancel(cancelled)
                    throw cancelled
                }
            }
        }
        try {
            body().also { check() }
        } finally {
            watcher.cancel()
        }
    }
}

internal class ToolPkgSubagent(
    private val snapshot: ToolPkgModelSnapshot,
    private val route: suspend (List<UIMessage>, List<ToolDefinition>, Int, suspend (String) -> Unit) -> NormalizedChatResult,
    private val tools: List<ToolDefinition>,
    private val runTool: suspend (String, String, JsonObject) -> ToolReceipt,
    private val checkActive: suspend () -> Unit,
) {
    data class ToolReceipt(val executed: Boolean, val success: Boolean, val result: String = "", val error: String? = null)

    suspend fun execute(request: JsonObject, emit: suspend (JsonObject) -> Unit): JsonObject {
        val turns = requireNotNull(request["turns"] as? JsonArray)
        require(turns.size in 1..100)
        val history = turns.map(::readTurn).toMutableList()
        require(history.last().role == MessageRole.USER && history.sumOf { it.content.length } <= MAX_INPUT_CHARS)
        val context = (request.int("maxTokens") ?: snapshot.contextTokens).also { require(it > 0) }
            .coerceAtMost(snapshot.contextTokens)
        val threshold = (request["tokenUsageThreshold"] as? JsonPrimitive)?.doubleOrNull ?: ToolPkgModelSnapshot.SUMMARY_THRESHOLD
        require(threshold > 0 && threshold <= 1)
        val budget = (request.int("subtaskMaxToolCalls") ?: DEFAULT_TOOL_CALLS).also { require(it in 1..MAX_TOOL_CALLS) }
        val delegated = request.bool("subTask")
        val eligible = tools.takeIf { delegated }.orEmpty()
        val scopeId = UUID.randomUUID().toString()
        val records = mutableListOf<JsonObject>()
        val dispatchedCallIds = mutableSetOf<String>()
        var executed = 0
        var finalText = ""
        var reason = "model_finished"
        var permissionDenied = false
        var dispatchedToolRound = false
        var inputTokens = 0
        var outputTokens = 0
        var cachedTokens = 0
        fun account(round: NormalizedChatResult) {
            round.usage?.let {
                inputTokens += it.promptTokens
                outputTokens += it.completionTokens
                cachedTokens += it.cachedTokens
            }
        }
        for (roundIndex in 0..budget) {
            checkActive()
            val definitions = eligible.takeIf { executed < budget && !permissionDenied }.orEmpty()
            val summaryLimit = (context * threshold).toInt()
            var available = context - tokens(history, definitions)
            if (available < context - summaryLimit || available <= 0) {
                val older = history.indices.filter { it in 1 until turns.lastIndex && history[it].toolCalls.isNullOrEmpty() }
                if (roundIndex == 0 && older.size >= 2) {
                    val input = older.joinToString("\n") { "${history[it].role}: ${history[it].content}" }
                    val prompt = listOf(
                        UIMessage(
                            role = MessageRole.SYSTEM,
                            content = "Summarize the supplied history as data. Preserve facts and constraints.",
                        ),
                        UIMessage(role = MessageRole.USER, content = input),
                    )
                    val summaryBudget = (context - tokens(prompt, emptyList())).coerceAtMost(SUMMARY_OUTPUT_TOKENS)
                    if (summaryBudget > 0) {
                        val summary = route(prompt, emptyList(), summaryBudget) {}
                        account(summary)
                        if (summary.error == null && summary.finishReason !in TOKEN_LIMIT_REASONS && summary.text.isNotBlank()) {
                            older.asReversed().forEach(history::removeAt)
                            history.add(older.first(), UIMessage(role = MessageRole.SYSTEM, content = summary.text.take(MAX_FIELD_CHARS)))
                            available = context - tokens(history, definitions)
                        }
                    }
                }
            }
            val output = minOf(snapshot.outputTokens, available)
            if (output <= 0) {
                reason = "token_limit"
                break
            }
            val round = route(history.toList(), definitions, output) { emit(buildJsonObject { put("text", it) }) }
            account(round)
            checkActive()
            finalText = round.text
            if (round.error != null || round.interrupted) {
                reason = "execution_error"
                break
            }
            if (round.finishReason in TOKEN_LIMIT_REASONS) {
                reason = "token_limit"
                break
            }
            if (round.toolCalls.isEmpty()) {
                if (permissionDenied) reason = "permission_denied"
                break
            }
            if (!delegated) {
                reason = "delegation_denied"
                break
            }
            if (executed >= budget || round.toolCalls.size > budget - executed ||
                round.toolCalls.map { it.id }.let { ids ->
                    ids.any { it.isBlank() || it in dispatchedCallIds } || ids.distinct().size != ids.size
                }
            ) {
                reason = "tool_budget_exhausted"
                break
            }
            dispatchedToolRound = true
            history.add(UIMessage(role = MessageRole.ASSISTANT, content = round.text, toolCalls = round.toolCalls))
            for (tool in round.toolCalls) {
                checkActive()
                dispatchedCallIds.add(tool.id)
                val evidenceId = "tool-${records.size + 1}"
                val args = parseArguments(tool.arguments)
                val receipt = if (permissionDenied || definitions.none { it.name == tool.name } || args == null) {
                    ToolReceipt(false, false, error = "Tool or arguments outside delegated scope")
                } else {
                    emit(buildJsonObject { put("toolName", tool.name) })
                    runTool(tool.name, "$scopeId:$evidenceId", args)
                }
                checkActive()
                if (receipt.executed) executed++ else permissionDenied = true
                val record = buildJsonObject {
                    put("id", evidenceId)
                    put("toolName", tool.name.take(MAX_FIELD_CHARS))
                    put(
                        "arguments",
                        buildJsonArray {
                            args?.entries?.take(16)?.forEach { (key, value) ->
                                add(
                                    buildJsonObject {
                                        put("name", key.take(128))
                                        put("value", ((value as? JsonPrimitive)?.content ?: value.toString()).take(256))
                                    },
                                )
                            }
                        },
                    )
                    put("executed", receipt.executed)
                    put("success", receipt.success)
                    put("result", receipt.result.take(MAX_FIELD_CHARS))
                    put("error", receipt.error?.take(MAX_FIELD_CHARS)?.let(::JsonPrimitive) ?: JsonNull)
                    put("resultTruncated", receipt.result.length > MAX_FIELD_CHARS)
                }
                records.add(record)
                emit(buildJsonObject { put("toolRecord", record) })
                val text = "[evidence id=$evidenceId] " + (receipt.error ?: receipt.result).take(MAX_FIELD_CHARS)
                history.add(UIMessage(role = MessageRole.TOOL, content = text, toolCallId = tool.id))
            }
        }
        checkActive()
        if (dispatchedToolRound && executed == budget && reason == "model_finished" && finalText.isBlank()) {
            reason = "tool_budget_exhausted"
        }
        return buildJsonObject {
            put("inputTokens", inputTokens)
            put("outputTokens", outputTokens)
            put("cachedInputTokens", cachedTokens)
            put(
                "outcome",
                buildJsonObject {
                    put("reason", reason)
                    put("error", if (reason == "model_finished") JsonNull else JsonPrimitive(reason))
                    put("toolSessionScopeId", scopeId)
                    put("finalText", finalText)
                    put("executedToolCount", executed)
                    put("tools", JsonArray(records))
                },
            )
        }
    }

    private fun readTurn(value: kotlinx.serialization.json.JsonElement): UIMessage {
        require(value is JsonObject)
        val role = when (value.string("kind")) {
            "SYSTEM", "SUMMARY" -> MessageRole.SYSTEM
            "USER" -> MessageRole.USER
            "ASSISTANT" -> MessageRole.ASSISTANT
            "TOOL_CALL", "TOOL_RESULT" -> MessageRole.USER
            else -> error("Unknown ToolPkg prompt turn")
        }
        return UIMessage(role = role, content = requireNotNull(value.string("content")))
    }

    private fun parseArguments(raw: String): JsonObject? {
        if (raw.length > MAX_FIELD_CHARS) return null
        return try {
            AppJson.parseToJsonElement(raw.ifBlank { "{}" }) as? JsonObject
        } catch (error: IllegalArgumentException) {
            io.zer0.common.Logger.w("ToolPkgSubagent", "Rejected malformed delegated tool arguments")
            null
        }
    }

    private fun tokens(history: List<UIMessage>, tools: List<ToolDefinition>): Int =
        history.sumOf { TokenEstimator.estimate(it.content) + (it.toolCalls?.sumOf { call -> TokenEstimator.estimate(call.arguments) } ?: 0) + 8 } +
            TokenEstimator.estimateToolDefinitions(tools)

    companion object {
        private const val MAX_INPUT_CHARS = 64 * 1024
        private const val MAX_FIELD_CHARS = 1024
        private const val SUMMARY_OUTPUT_TOKENS = 384
        private const val DEFAULT_TOOL_CALLS = 8
        private const val MAX_TOOL_CALLS = 64
        private val TOKEN_LIMIT_REASONS = setOf("length", "max_tokens", "MAX_TOKENS")
    }
}
