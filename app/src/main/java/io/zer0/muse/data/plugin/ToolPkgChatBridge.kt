package io.zer0.muse.data.plugin

import android.os.SystemClock
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.session.FolderRepository
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.privacy.SafetyPolicy
import io.zer0.muse.schedule.ChatGenerationManager
import io.zer0.muse.tools.DelegationOrigin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.UUID

internal class ToolPkgChatBridge(
    private val repository: SessionRepository,
    private val database: MuseDb,
    private val assistants: AssistantRepository,
    private val folders: FolderRepository,
    private val currentSpace: suspend () -> String,
    private val generations: ChatGenerationManager,
    private val model: ToolPkgChatModel,
    private val projection: PluginChatBridge,
) {
    val approval = ToolPkgChatApproval()
    private val targets = LinkedHashMap<ScopeKey, LinkedHashMap<String, Target>>()
    private val sentTurns = LinkedHashSet<SendKey>()

    data class Owner(val id: String, val identity: String, val name: String, val permissionEpoch: Int)
    private data class Target(val id: String, val assistant: String, val created: Long, val isAgent: Boolean)
    private data class ScopeKey(val owner: Owner, val source: Target, val space: String, val storage: Long)
    private data class SendKey(val owner: String, val source: String, val turn: String)
    private data class Screen(val surface: ToolPkgChatApproval.Surface, val anchor: ToolPkgChatApproval.Anchor)
    private data class Stream(
        val token: String,
        val frames: Channel<JsonObject>,
        val result: Deferred<Result<JsonObject>>,
        val commit: CompletableDeferred<Unit>,
        val validateFrame: suspend () -> Unit,
    )

    inner class Invocation(
        private val scope: CoroutineScope,
        private val owner: Owner,
        private val origin: PluginSessionContext?,
        private val interactive: Boolean,
        private val checkPackage: suspend () -> Unit,
        private val verifyPackage: suspend () -> Unit,
    ) {
        private var key: ScopeKey? = null
        private var screen: Screen? = null
        private var stream: Stream? = null
        private var sent = false

        fun close() {
            stream?.result?.cancel()
        }
        fun streaming() = stream != null

        suspend fun handle(args: JsonObject): JsonObject {
            val op = requireNotNull(args.string("op")) { "Missing chat operation" }
            if (op == "cancel") return cancel(args)
            if (op == "next") return next(args)
            check(stream == null) { "A chat stream is still running" }
            if (permission(op) != "chat.read") {
                check(origin?.sessionId?.let { it.isNotBlank() && it != PluginChatBridge.SESSION_PLACEHOLDER } == true) {
                    "Chat approval is unavailable without a source chat"
                }
            }
            val source = source()
            return when (op) {
                "current" -> projection.currentChat(source.id)
                "card" -> buildJsonObject { put("card", projection.currentCard(source.id) ?: JsonNull) }
                "list" -> list(source)
                "cards" -> cards(source)
                "history" -> history(target(source, args.required("chatId")), args)
                "status" -> status(target(source, args.required("chatId")))
                "startService" -> start(source, args)
                "create" -> create(source, args)
                "switch" -> switch(source, args.required("chatId"))
                "rename" -> rename(source, args.required("chatId"), args.required("title", 160))
                "delete" -> delete(source, args.required("chatId"))
                "send" -> send(source, args)
                else -> error("Unknown chat operation")
            }
        }

        private suspend fun source(): SessionEntity {
            checkPackage()
            val sourceContext = requireNotNull(origin) { "Open a chat to use this capability" }
            val id = requireNotNull(
                sourceContext.sessionId.takeUnless {
                    it.isBlank() || it == PluginChatBridge.SESSION_PLACEHOLDER
                },
            ) { "Open a chat to use this capability" }
            val current = requireNotNull(eligible(id)) { "The source chat is unavailable" }
            val space = currentSpace()
            val execution = sourceContext.execution
            check(execution == null || execution.sessionId == id && execution.spaceId == space) { "The source chat changed" }
            check(sourceContext.assistantId == null || sourceContext.assistantId == current.assistantId) {
                "The source assistant changed"
            }
            val now = ScopeKey(owner, current.target(), space, ProcessWriteGate.generation)
            check(!ProcessWriteGate.restoring && (key == null || key == now)) { "The source chat changed" }
            key = now
            return current
        }

        private fun requireKey(): ScopeKey = checkNotNull(key)

        private suspend fun eligible(id: String) = repository.getSearchConversation(id)?.takeUnless {
            it.archived || it.isLocked
        }

        private suspend fun target(source: SessionEntity, id: String): SessionEntity {
            if (id == source.id) return source
            foreground(source)
            val selected = synchronized(targets) { targets[requireKey()]?.get(id) }
            return requireNotNull(selected?.let { snapshot -> eligible(id)?.takeIf { it.target() == snapshot } }) {
                "Chat is outside the approved scope"
            }
        }

        private fun admit(session: SessionEntity) = synchronized(targets) {
            val entries = targets.getOrPut(requireKey()) { linkedMapOf() }
            entries[session.id] = session.target()
            if (entries.size > 6) entries.remove(entries.keys.first())
            if (targets.size > 24) targets.remove(targets.keys.first())
        }

        private suspend fun scoped(source: SessionEntity): List<SessionEntity> {
            val surface = if (interactive) approval.surface() else null
            val anchor = surface?.let { approval.anchor(it) }
            if (anchor == null || (screen == null && anchor.chatId != source.id) ||
                (screen != null && (screen?.surface !== surface || screen?.anchor != anchor))
            ) {
                return listOf(source)
            }
            val selected = synchronized(targets) { targets[requireKey()]?.values?.toList().orEmpty() }
            return listOf(source) + repository.getSessionsByIds(selected.map(Target::id)).filter { candidate ->
                candidate.id != source.id && selected.any { it == candidate.target() } &&
                    !candidate.archived && candidate.deletedAt == null && !candidate.isLocked &&
                    !candidate.isMiniPhone && !candidate.externalA2aSession
            }
        }

        private suspend fun list(source: SessionEntity): JsonObject {
            val current = screen?.anchor?.chatId ?: source.id
            val chats = scoped(source).map { session ->
                JsonObject(projection.currentChat(session.id) + ("isCurrent" to JsonPrimitive(session.id == current)))
            }
            source()
            return buildJsonObject {
                put("currentChatId", current)
                put("chats", JsonArray(chats))
            }
        }

        private suspend fun cards(source: SessionEntity): JsonObject {
            val cards = scoped(source).distinctBy { it.assistantId }.mapNotNull { projection.currentCard(it.id) }
            source()
            return buildJsonObject {
                put("totalCount", cards.size)
                put("cards", JsonArray(cards))
            }
        }

        private suspend fun history(target: SessionEntity, args: JsonObject): JsonObject {
            val ranged = args["start"] != null || args["end"] != null
            val order = args.option("order") ?: if (ranged) "asc" else "desc"
            require(order == "asc" || order == "desc") { "Unknown message order" }
            val start = if (ranged) requireNotNull(args.integer("start")) else 0
            val end = if (ranged) requireNotNull(args.integer("end")) else start
            require(start in 0..1_999 && end in start..1_999 && end - start < HISTORY_LIMIT) { "Invalid chat history window" }
            val count = if (ranged) end - start + 1 else (args.integer("limit") ?: 20).coerceIn(1, HISTORY_LIMIT)
            val messages = historyRows(target.id, count, start, descending = !ranged || order == "desc")
            val ordered = if (!ranged && order == "asc") messages.asReversed() else messages
            val active = source()
            check(target(active, target.id).target() == target.target()) { "The target chat changed" }
            return buildJsonObject {
                put("chatId", target.id)
                put("order", order)
                put("limit", count)
                if (ranged) {
                    put("start", start)
                    put("end", end)
                }
                put(
                    "messages",
                    JsonArray(
                        ordered.map { row ->
                            buildJsonObject {
                                put("sender", if (row.role == MessageRole.ASSISTANT) "ai" else "user")
                                put("content", visibleText(row.content).take(4_096))
                                put("timestamp", row.createdAt)
                                row.modelId?.let { put("modelName", it) }
                            }
                        },
                    ),
                )
            }
        }

        private fun status(target: SessionEntity): JsonObject {
            val processing = generations.isStreaming(target.id) || activeTarget == target.id
            return buildJsonObject {
                put("chatId", target.id)
                put("state", if (processing) "processing" else "idle")
                put("isProcessing", processing)
                put("isIdle", !processing)
            }
        }

        private suspend fun foreground(source: SessionEntity): Screen {
            check(interactive) { "Chat approval is unavailable for this invocation" }
            val execution = origin?.execution
            check(
                execution == null || (
                    !execution.isSubagentContext && execution.allowsNativeNavigation &&
                        execution.delegationOrigin?.surface == DelegationOrigin.Surface.CHAT
                    ),
            ) {
                "Chat approval is unavailable for this invocation"
            }
            check(!source.isAgentSession) { "Open a task chat to use this capability" }
            val attached = requireNotNull(approval.surface()) { "Chat approval is unavailable" }
            val anchor = requireNotNull(approval.anchor(attached)) { "Chat approval is unavailable" }
            val previous = screen
            check(
                if (previous == null) {
                    anchor.chatId == source.id && anchor.assistantId == source.assistantId
                } else {
                    previous.surface === attached && previous.anchor == anchor
                },
            ) { "The source chat changed" }
            return Screen(attached, anchor).also { screen = it }
        }

        private suspend fun validate(active: Screen, target: SessionEntity? = null) {
            source()
            check(approval.anchor(active.surface) == active.anchor) { "The source chat changed" }
            if (target != null) {
                val current = eligible(target.id)
                check(
                    current != null && current.target() == target.target() && current.updatedAt == target.updatedAt &&
                        current.title == target.title && current.configSnapshotJson == target.configSnapshotJson &&
                        current.messageCount == target.messageCount && current.folderId == target.folderId,
                ) { "The target chat changed" }
            }
        }

        private suspend fun start(source: SessionEntity, args: JsonObject): JsonObject {
            val active = foreground(source)
            val mode = args.option("initial_mode")?.uppercase()
            require(mode == null || mode == "WINDOW" || mode == "BALL") { "This chat surface cannot open that service mode" }
            require(args.flag("auto_enter_voice_chat") != true && args.flag("wake_launched") != true) {
                "This chat surface cannot wake the app or start voice chat"
            }
            args.flag("keep_if_exists")
            args.timeout()
            validate(active)
            return buildJsonObject {
                put("isConnected", true)
                put("connectionTime", now())
            }
        }

        private suspend fun create(source: SessionEntity, args: JsonObject): JsonObject {
            val group = args.option("group", 100)
            val active = foreground(source)
            val assistantId = args.option("characterCardId") ?: source.assistantId
            require(scoped(source).any { it.assistantId == assistantId }) { "Assistant is outside the approved scope" }
            val assistant = requireNotNull(assistants.getById(assistantId)) {
                "Chat assistant is unavailable"
            }
            val open = args.flag("setAsCurrentChat") ?: true
            val action = if (open) ToolPkgChatAction.CreateAndOpen else ToolPkgChatAction.Create
            val review = request(action, source, assistant.name, group)
            confirm(active, review)
            val id = repository.importConversations {
                validate(active)
                check(assistants.getById(assistant.id) == assistant) { "The chat assistant changed" }
                val folder = group?.let { name ->
                    val existing = database.folderDao().getAll().filter { it.name == name && it.parentId == null }
                    check(existing.size <= 1) { "The chat group is ambiguous" }
                    existing.singleOrNull()?.id ?: folders.createFolder(name)
                }
                repository.createSession(assistant.id, folderId = folder).also { validate(active) }
            }
            val created = checkNotNull(eligible(id)) { "Chat creation could not be verified" }
            if (open) {
                try {
                    open(active, created)
                } catch (failure: IllegalStateException) {
                    throw IllegalStateException("Chat created (${created.id}), but could not be opened", failure)
                }
            }
            admit(created)
            return buildJsonObject {
                put("chatId", created.id)
                put("createdAt", created.createdAt)
            }
        }

        private suspend fun switch(source: SessionEntity, id: String): JsonObject {
            val active = foreground(source)
            val candidate = eligible(id)?.takeUnless { it.isAgentSession }
            val review = request(ToolPkgChatAction.Open, source, candidate?.label() ?: id)
            confirm(active, review, candidate)
            val selected = requireNotNull(candidate) { "The target chat is unavailable" }
            open(active, selected)
            admit(selected)
            return buildJsonObject {
                put("chatId", selected.id)
                put("chatTitle", selected.title)
                put("switchedAt", now())
            }
        }

        private suspend fun open(active: Screen, selected: SessionEntity) {
            val anchor = approval.open(active.surface, active.anchor, selected.id) { validate(active, selected) }
            check(anchor.assistantId == selected.assistantId && eligible(selected.id)?.target() == selected.target()) {
                "The target chat changed"
            }
            source()
            screen = Screen(active.surface, anchor)
        }

        private suspend fun rename(source: SessionEntity, id: String, title: String): JsonObject {
            val active = foreground(source)
            val selected = target(source, id)
            confirm(active, request(ToolPkgChatAction.Rename, source, selected.label(), title), selected)
            val updated = repository.importConversations {
                validate(active, selected)
                repository.renameSession(selected.id, title)
                validate(active)
                checkNotNull(eligible(id)?.takeIf { it.title == title }) { "Chat title could not be verified" }
            }
            return buildJsonObject {
                put("chatId", updated.id)
                put("title", updated.title)
                put("updatedAt", updated.updatedAt)
            }
        }

        private suspend fun delete(source: SessionEntity, id: String): JsonObject {
            val active = foreground(source)
            val selected = target(source, id)
            check(
                selected.id != source.id && selected.id != active.anchor.chatId && !generations.isStreaming(id) &&
                    activeTarget != id,
            ) { "This chat is active and cannot be deleted here" }
            confirm(active, request(ToolPkgChatAction.Delete, source, selected.label()), selected)
            validate(active, selected)
            check(!generations.isStreaming(id) && activeTarget != id) { "This chat is active" }
            repository.softDeleteSession(id)
            val deleted = checkNotNull(repository.getSessionById(id)?.deletedAt) { "Chat deletion could not be verified" }
            return buildJsonObject {
                put("chatId", id)
                put("deletedAt", deleted)
            }
        }

        private fun request(action: ToolPkgChatAction, source: SessionEntity, target: String?, detail: String? = null) =
            ToolPkgChatApproval.Request(action, owner.name, owner.id, source.label(), target, detail)

        private suspend fun confirm(active: Screen, request: ToolPkgChatApproval.Request, target: SessionEntity? = null) {
            verifyPackage()
            val guard: suspend () -> Unit = { validate(active, target) }
            within(CHAT_APPROVAL_MS, "Chat approval expired") {
                whileValid(guard) { approval.request(request, active.surface, active.anchor, guard) }
            }
            verifyPackage()
            guard()
        }

        private suspend fun send(source: SessionEntity, args: JsonObject): JsonObject {
            val active = foreground(source)
            val selected = target(source, args.option("chatId") ?: active.anchor.chatId)
            val body = args.required("message", 4_096, trim = false)
            val requestedRole = args.option("roleCardId")
            require(requestedRole == null || requestedRole == selected.assistantId) { "The target chat owns its assistant" }
            require(args.option("senderName") == null && args.flag("hide_user_message") != true && args.flag("notify_reply") != true) {
                "This chat cannot use hidden messages, sender overrides or notifications"
            }
            val runtime = args.option("runtime")
            require(runtime == null || runtime == "main" || runtime == "floating") { "Unknown chat runtime" }
            args.flag("disable_warning")
            val persist = args.flag("persist_turn") ?: true
            val waifu = args.flag("waifu") ?: false
            val timeout = args.timeout()
            val streaming = args.flag("streaming") == true
            require(SafetyPolicy.checkInput(body).safe) { "Chat input was blocked" }
            check(!selected.isAgentSession && !generations.isStreaming(selected.id) && activeTarget == null) {
                "The target chat is currently processing a message"
            }
            check(!sent) { "A chat message was already requested by this invocation" }
            val assistant = assistants.getById(selected.assistantId)
            val route = model.route(selected.id, repository.getConfigSnapshot(selected.id), assistant)
            val review = request(
                if (persist) ToolPkgChatAction.Send else ToolPkgChatAction.Preview,
                source,
                "${selected.label()} · ${route.model.name}",
                body,
            )
            val validateRunning: suspend () -> Unit = {
                validate(active)
                check(!generations.isStreaming(selected.id) && !review.stopped.isCompleted) { "Chat send was cancelled" }
                check(eligible(selected.id)?.target() == selected.target()) { "The target chat changed" }
            }
            val guard: suspend () -> Unit = {
                validateRunning()
                validate(active, selected)
                check(
                    assistants.getById(selected.assistantId) == assistant &&
                        model.route(selected.id, repository.getConfigSnapshot(selected.id), assistant) == route,
                ) { "The target model changed" }
            }
            val sendAt = SystemClock.elapsedRealtime()
            within(minOf(timeout, CHAT_APPROVAL_MS), "Chat approval expired") {
                confirm(active, review, selected)
            }
            guard()
            reserveSend(source)
            val remaining = (timeout - (SystemClock.elapsedRealtime() - sendAt)).coerceAtLeast(1L)
            val run: suspend (suspend (JsonObject) -> Unit, suspend () -> Unit) -> JsonObject = { emit, commit ->
                approval.begin(review)
                val receipt = try {
                    activeTarget = selected.id
                    within(remaining, "Chat send timed out") {
                        whileValid(validateRunning) {
                            executeSend(
                                selected, body, streaming, waifu, persist, guard,
                                verifyPackage, validateRunning, emit, commit, route, assistant,
                            )
                        }
                    }
                } finally {
                    activeTarget = null
                    approval.finish(review)
                }
                if (persist) {
                    approval.refresh(active.surface, active.anchor, selected.id)?.let {
                        screen = Screen(active.surface, it)
                    }
                }
                receipt
            }
            return if (streaming) begin(run, guard) else run({}, {})
        }

        private fun reserveSend(source: SessionEntity) {
            origin?.execution?.delegationOrigin?.let { execution ->
                val key = SendKey(owner.id, source.id, execution.turnId)
                synchronized(sentTurns) {
                    check(sentTurns.add(key)) { "This source turn already requested a plugin message" }
                    if (sentTurns.size > 128) sentTurns.remove(sentTurns.first())
                }
            }
            sent = true
        }

        private suspend fun begin(
            run: suspend (suspend (JsonObject) -> Unit, suspend () -> Unit) -> JsonObject,
            validateFrame: suspend () -> Unit,
        ): JsonObject {
            val token = UUID.randomUUID().toString()
            val frames = Channel<JsonObject>(Channel.RENDEZVOUS)
            val commit = CompletableDeferred<Unit>()
            val answer = scope.async {
                try {
                    Result.success(
                        run({ frames.send(it) }, {
                            frames.close()
                            commit.await()
                        }),
                    )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    Result.failure(failure)
                } finally {
                    frames.close()
                }
            }
            stream = Stream(token, frames, answer, commit, validateFrame)
            return buildJsonObject { put("streamId", token) }
        }

        private fun stream(args: JsonObject) = requireNotNull(stream?.takeIf { it.token == args.string("streamId") }) {
            "Chat stream is unavailable"
        }

        private suspend fun next(args: JsonObject): JsonObject {
            val pending = stream(args)
            val frame = pending.frames.receiveCatching().getOrNull()
            if (frame != null) {
                try {
                    pending.validateFrame()
                    return buildJsonObject { put("event", frame) }
                } catch (error: Exception) {
                    pending.result.cancel()
                    stream = null
                    throw error
                }
            }
            return try {
                pending.commit.complete(Unit)
                val receipt = pending.result.await().getOrThrow()
                buildJsonObject { put("receipt", receipt) }
            } finally {
                stream = null
            }
        }

        private suspend fun cancel(args: JsonObject): JsonObject {
            stream(args).result.cancelAndJoin()
            stream = null
            return buildJsonObject { put("cancelled", true) }
        }
    }

    @Volatile private var activeTarget: String? = null

    private suspend fun executeSend(
        target: SessionEntity,
        body: String,
        streaming: Boolean,
        waifu: Boolean,
        persist: Boolean,
        guard: suspend () -> Unit,
        verifyPackage: suspend () -> Unit,
        validateOrigin: suspend () -> Unit,
        emit: suspend (JsonObject) -> Unit,
        commit: suspend () -> Unit,
        route: ToolPkgChatModel.Route,
        assistant: AssistantEntity?,
    ): JsonObject {
        val history = historyRows(target.id, 8, 0, descending = true).asReversed().map {
            UIMessage(role = it.role, content = visibleText(it.content).take(1_024))
        }
        val user = UIMessage(role = MessageRole.USER, content = body)
        val chunks = ToolPkgChatChunks(target.id, body, waifu, emit)
        guard()
        if (streaming) chunks.start()
        val answer = within(40_000L, "Chat model did not complete in time") {
            model.reply(route, target.id, history, assistant, user) { delta ->
                guard()
                if (streaming) chunks.add(delta)
            }
        }
        if (streaming) chunks.finish()
        commit()
        verifyPackage()
        guard()
        val reply = UIMessage(role = MessageRole.ASSISTANT, content = answer, modelId = route.model.id)
        if (persist) {
            repository.importConversations {
                guard()
                check(repository.appendMessagePair(target.id, user, reply)) { "Chat turn was not written" }
                validateOrigin()
            }
            check(repository.hasTaskerTurn(target.id, user.id.toString(), reply.id.toString())) { "Chat turn could not be verified" }
        }
        return buildJsonObject {
            put("chatId", target.id)
            put("message", body)
            put("aiResponse", answer)
            put("sentAt", user.createdAt)
            put("receivedAt", reply.createdAt)
        }
    }

    private suspend fun historyRows(id: String, count: Int, start: Int, descending: Boolean): List<UIMessage> =
        repository.getMessagesForConversationWindow(database.messageDao().getToolPkgChatMessageIds(id, count, start, descending))

    companion object {
        const val MANAGE = "toolpkg.chatManage"
        const val SEND = "toolpkg.chatSend"
        private const val HISTORY_LIMIT = 30
        private const val CHAT_APPROVAL_MS = 30_000L

        fun permission(op: String?) = when (op) {
            "current", "card", "list", "cards", "history", "status" -> "chat.read"
            "startService", "create", "switch", "rename", "delete" -> MANAGE
            "send", "next", "cancel" -> SEND
            else -> error("Unknown chat operation")
        }

        private val internalMarkup = Regex(
            """(?is)<(tool_call|tool_result|status|meta|think|thinking)\b[^>]*>.*?(?:</\1\s*>|$)""",
        )

        private fun visibleText(content: String) = internalMarkup.replace(content, "")
        private fun SessionEntity.target() = Target(id, assistantId, createdAt, isAgentSession)
        private fun SessionEntity.label() = "$title · $id"
        private fun now() = System.currentTimeMillis()
    }
}

private fun JsonObject.option(key: String, max: Int = 160): String? {
    val value = this[key] ?: return null
    require(value is JsonPrimitive && value.isString && value.content.length <= max) { "Invalid chat parameter: $key" }
    return value.content.trim().takeIf(String::isNotBlank)
}

private fun JsonObject.required(key: String, max: Int = 160, trim: Boolean = true): String {
    val text = requireNotNull(option(key, max)) { "Missing chat parameter: $key" }
    return if (trim) text else checkNotNull(string(key))
}

private fun JsonObject.flag(key: String): Boolean? {
    val value = this[key] ?: return null
    require(value is JsonPrimitive && !value.isString) { "Invalid chat option: $key" }
    return requireNotNull(value.booleanOrNull) { "Invalid chat option: $key" }
}

private fun JsonObject.integer(key: String): Int? {
    val value = this[key] ?: return null
    require(value is JsonPrimitive && !value.isString) { "Invalid chat number: $key" }
    return requireNotNull(int(key)) { "Invalid chat number: $key" }
}

private fun JsonObject.timeout() = (integer("timeout_ms") ?: 180_000)
    .also { require(it > 0) { "Invalid chat timeout" } }.coerceAtMost(180_000).toLong()

private suspend fun <T : Any> within(timeoutMs: Long, failure: String, operation: suspend () -> T): T =
    checkNotNull(withTimeoutOrNull(timeoutMs) { operation() }) { failure }

private suspend fun <T> whileValid(guard: suspend () -> Unit, work: suspend () -> T): T = coroutineScope {
    val result = async { work() }
    val invalid = async {
        while (isActive) {
            delay(200)
            try {
                guard()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (invalid: IllegalStateException) {
                return@async invalid
            } catch (invalid: IllegalArgumentException) {
                return@async invalid
            }
        }
        error("Chat request cancelled")
    }
    try {
        select {
            result.onAwait { it }
            invalid.onAwait { throw it }
        }
    } finally {
        result.cancel()
        invalid.cancel()
    }
}
