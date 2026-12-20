package io.zer0.muse.mcp

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.selects.select
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.concurrent.ConcurrentHashMap

internal typealias McpPagePrompt = suspend (McpExternalPage, CompletableDeferred<Unit>?) -> Boolean

/** A response or a notification may only wake the original outstanding call. */
internal class McpUrlExchange {
    private class Call(val job: Job, val prompt: McpPagePrompt?, val epoch: Long) {
        val closed = CompletableDeferred<Unit>()
    }

    private val calls = ConcurrentHashMap<Long, Call>()
    private val seen = ConcurrentHashMap.newKeySet<String>()
    private val waiting = ConcurrentHashMap<String, CompletableDeferred<Unit>>()

    fun attach(id: Long, job: Job, prompt: McpPagePrompt?, epoch: Long) {
        calls[id] = Call(job, prompt, epoch)
    }

    fun detach(id: Long) {
        calls.remove(id)?.closed?.complete(Unit)
    }

    fun disconnect() {
        calls.keys.forEach(::detach)
        waiting.clear()
    }

    fun notifyComplete(params: JsonObject?) {
        val id = (params?.get("elicitationId") as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return
        waiting.remove(id)?.complete(Unit)
    }

    fun owner(expectedId: Long?): Long? = expectedId ?: calls.keys.toList().singleOrNull()

    suspend fun open(
        owner: Long,
        page: McpExternalPage,
        epoch: () -> Long,
        checkCompletion: Boolean,
    ): Boolean {
        val call = calls[owner] ?: return false
        val prompt = call.prompt ?: return false
        fun current() = call.job.isActive && calls[owner] === call && call.epoch == epoch()
        if (!current() || seen.size >= 1024 || !seen.add(page.id)) return false
        val signal = if (checkCompletion) CompletableDeferred<Unit>() else null
        if (signal != null) waiting[page.id] = signal
        return try {
            current() && coroutineScope {
                val response = async { current() && prompt(page, signal) }
                try {
                    select {
                        call.closed.onAwait { false }
                        response.onAwait { it && current() }
                    }
                } finally {
                    response.cancel()
                }
            }
        } finally {
            waiting.remove(page.id)
        }
    }
}

/** The callback runs on a transport worker. A late prompt cannot reopen a finished call. */
internal class McpInteractionPrivacy : AutoCloseable {
    private var finished = false
    private var hold: AutoCloseable? = null

    @Synchronized
    fun begin(): Boolean {
        if (finished) return false
        if (hold == null) hold = io.zer0.common.VerificationPrivacy.enter()
        return true
    }

    @Synchronized
    override fun close() {
        finished = true
        hold?.close()
        hold = null
    }
}
