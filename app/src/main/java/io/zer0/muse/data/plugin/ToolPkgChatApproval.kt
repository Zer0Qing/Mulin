package io.zer0.muse.data.plugin

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

internal enum class ToolPkgChatAction {
    Create, CreateAndOpen, Open, Rename, Delete, Send, Preview
}

internal class ToolPkgChatApproval {
    data class Anchor(val chatId: String, val assistantId: String, val switchToken: Int)

    class Surface(
        val current: () -> Anchor?,
        val open: suspend (String) -> Boolean,
        val refresh: (String) -> Unit = {},
    )

    class Request(
        val action: ToolPkgChatAction,
        val packageName: String,
        val packageId: String,
        val source: String,
        val target: String?,
        val detail: String?,
    ) {
        internal val decision = CompletableDeferred<Boolean>()
        internal val stopped = CompletableDeferred<Unit>()
    }

    private val attached = MutableStateFlow<Surface?>(null)
    private val pending = MutableStateFlow<Request?>(null)
    private val running = MutableStateFlow<Request?>(null)
    private val presenter = MutableStateFlow(false)
    val requests = pending.asStateFlow()
    val active = running.asStateFlow()

    fun attach(surface: Surface) { attached.value = surface }

    fun present(visible: Boolean) {
        presenter.value = visible
        if (!visible) {
            pending.value?.let { decide(it, false) }
            running.value?.let(::stop)
        }
    }

    fun detach(surface: Surface) {
        if (attached.compareAndSet(surface, null)) {
            pending.value?.let { decide(it, false) }
            running.value?.let(::stop)
        }
    }

    suspend fun surface(): Surface? = withContext(Dispatchers.Main.immediate) {
        attached.value.takeIf { presenter.value }
    }

    suspend fun anchor(surface: Surface): Anchor? = withContext(Dispatchers.Main.immediate) {
        if (presenter.value && attached.value === surface) surface.current() else null
    }

    suspend fun refresh(surface: Surface, from: Anchor, target: String): Anchor? =
        withContext(Dispatchers.Main.immediate) {
            if (attached.value === surface && surface.current() == from && from.chatId == target) {
                surface.refresh(target)
                surface.current()
            } else null
        }

    suspend fun open(surface: Surface, from: Anchor, target: String, authorized: suspend () -> Unit): Anchor =
        withContext(Dispatchers.Main.immediate) {
            authorized()
            check(attached.value === surface && surface.current() == from) { "The source chat changed" }
            check(surface.open(target)) { "The target chat did not open" }
            checkNotNull(surface.current()?.takeIf { attached.value === surface && it.chatId == target }) {
                "The target chat did not stay open"
            }
        }

    suspend fun request(item: Request, surface: Surface, anchor: Anchor, validate: suspend () -> Unit) =
        withContext(Dispatchers.Main.immediate) {
            validate()
            check(presenter.value && attached.value === surface && surface.current() == anchor) { "Chat approval is unavailable" }
            check(pending.compareAndSet(null, item)) { "A chat approval is already open" }
            try {
                check(item.decision.await()) { "Chat request declined" }
            } finally {
                pending.compareAndSet(item, null)
            }
        }

    fun decide(item: Request, allow: Boolean) {
        if (pending.value === item) item.decision.complete(allow)
    }

    fun begin(item: Request) {
        check(running.compareAndSet(null, item)) { "A plugin message is already running" }
    }

    fun finish(item: Request) { running.compareAndSet(item, null) }

    fun stop(item: Request) {
        if (running.value === item) item.stopped.complete(Unit)
    }
}
