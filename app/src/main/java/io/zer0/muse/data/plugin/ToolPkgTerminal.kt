package io.zer0.muse.data.plugin

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.UUID
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext

internal class ToolPkgTerminalOrigin(
    val page: ToolPkgTerminal,
    val generation: Long,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ToolPkgTerminalOrigin>
}

internal enum class ToolPkgTerminalDenial(val code: String) {
    FOREGROUND("foreground"),
    PERMISSION("permission"),
    NOT_INSTALLED("notinstalled"),
    NOT_READY("notready"),
    CHANGED("changed"),
    UNSUPPORTED("unsupported"),
    INVALID("invalid"),
    MISSING("missing"),
    BUSY("busy"),
    CANCELLED("cancelled"),
    EXPIRED("expired"),
}

internal class ToolPkgTerminalRejected(val reason: ToolPkgTerminalDenial) : IllegalStateException(reason.code)

internal data class ToolPkgTerminalEpoch(
    val packages: Int,
    val terminal: PluginCapabilityGrant?,
    val interactive: PluginCapabilityGrant?,
)

/** Page-scoped state confined to Main. Workspace I/O is bounded and stays off Main. */
internal class ToolPkgTerminal(
    val owner: ToolPkgIdentity,
    private val clock: () -> Long,
    private val workspace: () -> ToolPkgTerminalWorkspace,
) {
    enum class Action { OPEN, COMMAND, INPUT }

    data class Session(
        val id: String,
        val name: String,
        val expiresAt: Long,
        val jobDeadline: Long?,
    )

    data class Request(val name: String, val action: Action, val detail: String = "")

    private class Entry(val id: String, val name: String, val expiresAt: Long, val workspace: ToolPkgTerminalWorkspace) {
        var content = ""
        var job: ToolPkgTerminalJob? = null

        fun show(chunk: String) {
            content = (content + chunk).takeLast(ROWS * COLS)
        }

        fun screen() = content.split('\n').flatMap { it.chunked(COLS).ifEmpty { listOf("") } }
            .takeLast(ROWS).joinToString("\n")
    }

    private sealed interface Answer {
        data object Accepted : Answer
        data class Refused(val reason: ToolPkgTerminalDenial) : Answer
    }

    private var resumed = false
    private var generation = 0L
    private var epoch: ToolPkgTerminalEpoch? = null
    private val entries = linkedMapOf<String, Entry>()
    private val sessionState = MutableStateFlow<List<Session>>(emptyList())
    val sessions = sessionState.asStateFlow()
    private val requestState = MutableStateFlow<Request?>(null)
    val request = requestState.asStateFlow()
    private var decision: CompletableDeferred<Answer>? = null

    fun setResumed(active: Boolean) {
        if (resumed == active) return
        resumed = active
        generation++
        clear(ToolPkgTerminalDenial.FOREGROUND)
    }

    fun origin(): ToolPkgTerminalOrigin? =
        if (resumed) ToolPkgTerminalOrigin(this, generation) else null

    fun invalidate(current: ToolPkgTerminalEpoch, enabled: Boolean) {
        if (!enabled || epoch?.let { it != current } == true) {
            generation++
            clear(ToolPkgTerminalDenial.CHANGED)
        }
    }

    private fun clear(reason: ToolPkgTerminalDenial) {
        epoch = null
        entries.values.forEach {
            it.job?.stop(ToolPkgTerminalJob.CANCELLED)
            it.workspace.close()
        }
        entries.clear()
        publish()
        decision?.complete(Answer.Refused(reason))
        requestState.value = null
    }

    fun answer(item: Request, accepted: Boolean) {
        if (resumed && requestState.value === item) {
            decision?.complete(if (accepted) Answer.Accepted else Answer.Refused(ToolPkgTerminalDenial.CANCELLED))
            requestState.value = null
        }
    }

    fun stop(id: String) = remove(id, ToolPkgTerminalDenial.CANCELLED)

    fun cancelJob(id: String) {
        val item = entries[id] ?: return
        item.job?.stop(ToolPkgTerminalJob.CANCELLED)
        if (item.name == requestState.value?.name && requestState.value?.action == Action.INPUT) {
            decision?.complete(Answer.Refused(ToolPkgTerminalDenial.CANCELLED))
            requestState.value = null
        }
        publish()
    }

    fun endInvocation(callId: String) {
        entries.values.forEach { item ->
            if (item.job?.invocation == callId) item.job?.stop(ToolPkgTerminalJob.CANCELLED)
        }
        publish()
    }

    private fun remove(id: String, reason: ToolPkgTerminalDenial) {
        val item = entries.remove(id) ?: return
        if (item.name == requestState.value?.name) {
            decision?.complete(Answer.Refused(reason))
            requestState.value = null
        }
        item.job?.stop(ToolPkgTerminalJob.CANCELLED)
        item.workspace.close()
        publish()
    }

    fun expire() {
        val now = clock()
        entries.values.filter { it.expiresAt <= now }.forEach { remove(it.id, ToolPkgTerminalDenial.EXPIRED) }
        entries.values.forEach { item ->
            val job = item.job
            if (job != null && job.running && job.deadline <= now) {
                job.stop(ToolPkgTerminalJob.TIMED_OUT)
                if (item.name == requestState.value?.name && requestState.value?.action == Action.INPUT) {
                    decision?.complete(Answer.Refused(ToolPkgTerminalDenial.EXPIRED))
                    requestState.value = null
                }
            }
        }
        publish()
    }

    private fun publish() {
        sessionState.value = entries.values.map { entry ->
            Session(entry.id, entry.name, entry.expiresAt, entry.job?.takeIf { it.running }?.deadline)
        }
    }

    private suspend fun consent(item: Request) {
        if (decision != null) deny(ToolPkgTerminalDenial.BUSY)
        val answer = CompletableDeferred<Answer>()
        decision = answer
        requestState.value = item
        try {
            when (val result = withTimeoutOrNull(APPROVAL_MS) { answer.await() }) {
                Answer.Accepted -> Unit
                is Answer.Refused -> deny(result.reason)
                null -> deny(ToolPkgTerminalDenial.EXPIRED)
            }
        } finally {
            requestState.value = null
            decision = null
        }
    }

    suspend fun handle(
        origin: ToolPkgTerminalOrigin,
        current: ToolPkgTerminalEpoch,
        args: JsonObject,
        callId: String,
        live: () -> Unit = {},
        recheck: suspend () -> Unit,
    ): JsonElement {
        suspend fun checkSource() {
            recheck()
            coroutineContext.ensureActive()
            if (!resumed || origin.page !== this || origin.generation != generation) {
                deny(ToolPkgTerminalDenial.FOREGROUND)
            }
            invalidate(current, enabled = true)
            if (origin.generation != generation) deny(ToolPkgTerminalDenial.CHANGED)
            expire()
        }
        checkSource()
        epoch = current

        val op = args.string("op")
        if (op == "create") {
            val name = args.terminalString("sessionName") ?: DEFAULT_NAME
            if (!NAME.matches(name) || name.isBlank()) deny(ToolPkgTerminalDenial.INVALID)
            entries.values.find { it.name == name }?.let { return created(it, false) }
            if (entries.size >= MAX_SESSIONS) deny(ToolPkgTerminalDenial.BUSY)
            consent(Request(name, Action.OPEN))
            checkSource()
            val volume = workspace()
            try {
                val active = coroutineContext
                volume.prepare {
                    active.ensureActive()
                    live()
                }
                checkSource()
                if (entries.size >= MAX_SESSIONS || entries.values.any { it.name == name }) {
                    deny(ToolPkgTerminalDenial.BUSY)
                }
            } catch (failure: Exception) {
                volume.close()
                throw failure
            }
            val item = Entry(UUID.randomUUID().toString(), name, clock() + SESSION_MS, volume)
            entries[item.id] = item
            publish()
            return created(item, true)
        }
        if (op == "hiddenExec") deny(ToolPkgTerminalDenial.UNSUPPORTED)
        val id = args.terminalString("sessionId") ?: deny(ToolPkgTerminalDenial.INVALID)
        val item = entries[id] ?: deny(ToolPkgTerminalDenial.MISSING)
        return when (op) {
            "start" -> {
                val raw = args.terminalString("command") ?: deny(ToolPkgTerminalDenial.INVALID)
                val command = ToolPkgTerminalCommand.parse(raw)
                val interactive = command.verb == ToolPkgTerminalCommand.Verb.COLLECT
                if (interactive && !args.bool("interactive")) deny(ToolPkgTerminalDenial.INVALID)
                if (item.job?.running == true) deny(ToolPkgTerminalDenial.BUSY)
                val timeout = args.timeout(interactive)
                consent(Request(item.name, Action.COMMAND, raw))
                checkSource()
                if (entries[id] !== item) deny(ToolPkgTerminalDenial.MISSING)
                if (item.job?.running == true) deny(ToolPkgTerminalDenial.BUSY)
                val job = ToolPkgTerminalJob(command, clock() + timeout, callId.takeUnless { interactive })
                item.job = job
                publish()
                buildJsonObject {
                    put("sessionId", id)
                    put("jobId", job.id)
                    put("state", if (interactive) "input" else "running")
                }
            }
            "next" -> {
                val job = item.job(args, callId)
                job.next(id, item::show) ?: run {
                    step(job, live, ::checkSource) { guard -> item.workspace.run(job.command, guard) }
                    if (job.exitCode == 0 && job.command.verb == ToolPkgTerminalCommand.Verb.CLEAR) item.content = ""
                    requireNotNull(job.next(id, item::show))
                }
            }
            "input" -> {
                val job = item.job ?: deny(ToolPkgTerminalDenial.NOT_READY)
                if (!job.running || !job.interactive) deny(ToolPkgTerminalDenial.NOT_READY)
                val text = args.terminalString("input")
                val control = args.terminalString("control")
                val key = when {
                    control == "ctrl" && text == "c" -> "Ctrl+C"
                    control == "ctrl" && text == "d" -> "Ctrl+D"
                    text != null && control in listOf(null, "enter") &&
                        text.length <= ToolPkgTerminalCommand.MAX_LINE && text.none { ToolPkgTerminalCommand.unsafeTextChar(it) } ->
                        "Enter  ${text}"
                    else -> deny(ToolPkgTerminalDenial.INVALID)
                }
                consent(Request(item.name, Action.INPUT, key))
                checkSource()
                if (item.job !== job || !job.running) deny(ToolPkgTerminalDenial.NOT_READY)
                when (key) {
                    "Ctrl+C" -> cancelJob(id)
                    "Ctrl+D" -> {
                        val lines = job.lineData
                        step(job, live, ::checkSource) { guard -> item.workspace.save(job.command, lines, guard) }
                    }
                    else -> if (!job.addLine(requireNotNull(text))) {
                        job.complete(ToolPkgTerminalOutput("Workspace input limit reached", 2))
                        publish()
                    }
                }
                JsonPrimitive("Input accepted")
            }
            "cancel" -> {
                item.job(args, callId)
                cancelJob(id)
                buildJsonObject { put("success", true) }
            }
            "screen" -> buildJsonObject {
                put("sessionId", item.id)
                put("rows", ROWS)
                put("cols", COLS)
                put("content", item.screen())
            }
            "status" -> buildJsonObject {
                put("sessionId", item.id)
                put("sessionAlive", true)
                put("mode", "workspace")
                put("remainingMs", (item.expiresAt - clock()).coerceAtLeast(0))
                item.job?.let { job ->
                    put("jobId", job.id)
                    put("state", when {
                        !job.running -> "done"
                        job.interactive -> "input"
                        else -> "running"
                    })
                    job.exitCode?.let { put("exitCode", it) }
                }
            }
            "close" -> {
                stop(item.id)
                buildJsonObject {
                    put("sessionId", item.id)
                    put("success", true)
                    put("message", "Session closed")
                }
            }
            else -> deny(ToolPkgTerminalDenial.UNSUPPORTED)
        }
    }

    private suspend fun step(
        job: ToolPkgTerminalJob,
        live: () -> Unit,
        recheck: suspend () -> Unit,
        execute: suspend (() -> Unit) -> ToolPkgTerminalOutput,
    ) {
        if (job.stepping) deny(ToolPkgTerminalDenial.BUSY)
        job.stepping = true
        try {
            val remaining = (job.deadline - clock()).coerceAtLeast(0)
            val result = withTimeoutOrNull(remaining) {
                val active = coroutineContext
                execute {
                    active.ensureActive()
                    if (job.stopped.get()) deny(ToolPkgTerminalDenial.CANCELLED)
                    if (job.deadline <= clock()) deny(ToolPkgTerminalDenial.EXPIRED)
                    live()
                }
            }
            recheck()
            if (result == null) job.stop(ToolPkgTerminalJob.TIMED_OUT) else job.complete(result)
        } catch (error: ToolPkgTerminalRejected) {
            when (error.reason) {
                ToolPkgTerminalDenial.EXPIRED -> job.stop(ToolPkgTerminalJob.TIMED_OUT)
                ToolPkgTerminalDenial.CANCELLED -> job.stop(ToolPkgTerminalJob.CANCELLED)
                else -> {
                    job.stop(ToolPkgTerminalJob.CANCELLED)
                    throw error
                }
            }
        } finally {
            job.stepping = false
            publish()
        }
    }

    private fun Entry.job(args: JsonObject, callId: String): ToolPkgTerminalJob {
        val id = args.terminalString("jobId")
        return job?.takeIf { it.id == id && (it.invocation == null || it.invocation == callId) }
            ?: deny(ToolPkgTerminalDenial.MISSING)
    }

    private fun JsonObject.timeout(interactive: Boolean): Long {
        val raw = get("timeoutMs") ?: return if (interactive) 60_000L else 5_000L
        val ms = (raw as? JsonPrimitive)?.takeUnless { it.isString }?.content?.toLongOrNull()
            ?: deny(ToolPkgTerminalDenial.INVALID)
        if (ms <= 0) deny(ToolPkgTerminalDenial.INVALID)
        return ms.coerceAtMost(60_000L)
    }

    private fun created(item: Entry, isNew: Boolean) = buildJsonObject {
        put("sessionId", item.id)
        put("sessionName", item.name)
        put("isNewSession", isNew)
    }

    private fun JsonObject.terminalString(key: String): String? {
        val value = get(key) ?: return null
        return (value as? JsonPrimitive)?.takeIf { it.isString }?.content ?: deny(ToolPkgTerminalDenial.INVALID)
    }

    companion object {
        const val CAPABILITY = "toolpkg.terminal"
        const val ACTION = "toolpkg_terminal"
        const val APPROVAL_MS = 8_000L
        private const val SESSION_MS = 5 * 60_000L
        private const val MAX_SESSIONS = 4
        private const val DEFAULT_NAME = "Terminal"
        private const val ROWS = 24
        private const val COLS = 80
        private val NAME = Regex("""[\p{L}\p{M}\p{N} ._-]{1,48}""")
        fun deny(reason: ToolPkgTerminalDenial): Nothing = throw ToolPkgTerminalRejected(reason)
    }
}
