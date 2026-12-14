package io.zer0.muse.data.agentbot

import io.zer0.muse.tools.BotLiveRunControl
import io.zer0.muse.tools.BotLiveYield
import kotlinx.coroutines.Job
import java.util.concurrent.atomic.AtomicReference

internal class BotLiveSchedulerRunControl(
    val permit: BotLivePermit,
    private val authorized: suspend () -> Boolean,
    private val verifiedAmendments: suspend () -> List<String>?,
    private val actions: suspend (BotLivePermit, String, String, String, Boolean, suspend () -> String) -> String,
    private val awaitBrowser: suspend () -> Unit = {},
) : BotLiveRunControl {
    override suspend fun current(): Boolean = authorized()

    suspend fun requireCurrent() {
        if (!current()) throw BotLiveYield("stale_execution")
    }

    override suspend fun beforeModel(): List<String> {
        requireCurrent()
        awaitBrowser()
        val instructions = verifiedAmendments() ?: throw BotLiveYield("input_unavailable")
        requireCurrent()
        return instructions
    }

    override suspend fun afterModel() {
        requireCurrent()
        awaitBrowser()
        requireCurrent()
    }

    override suspend fun beforeTool(name: String, callId: String, arguments: String) {
        requireCurrent()
        awaitBrowser()
        requireCurrent()
    }

    override suspend fun dispatch(name: String, callId: String, arguments: String, local: Boolean, invoke: suspend () -> String): String {
        requireCurrent()
        val result = actions(permit, name, callId, arguments, local, invoke)
        requireCurrent()
        return result
    }
}

internal class BotLiveSchedulerAttempt(val run: TaskRunEntity, val generation: Long, val job: Job) {
    private val settlementReason = AtomicReference<String>()
    val stopReason: String? get() = settlementReason.get()

    fun markForSettlement(reason: String) {
        settlementReason.compareAndSet(null, reason)
    }

    fun stop(reason: String): Boolean {
        if (!settlementReason.compareAndSet(null, reason)) return false
        job.cancel(BotLiveYield(reason))
        return true
    }
}

internal fun liveStepLabel(toolName: String): String = when (toolName) {
    "browser_navigate", "browser_snapshot", "browser_extract", "browser_get_html",
    "browser_scroll", "browser_scroll_bottom", "browser_click", "browser_type",
    -> "web"
    "browser_download" -> "download"
    "read_file", "list_files", "search_files", "grep", "find_files", "knowledge_search" -> "read"
    "write_file", "edit_file", "create_file" -> "file_work"
    else -> "tool"
}

private val keycapEmoji = Regex("[0-9#*]\\uFE0F?\\u20E3")

internal fun isLiveFinalText(text: String): Boolean = keycapEmoji.replace(text, "").codePoints().anyMatch { Character.isLetterOrDigit(it) }
