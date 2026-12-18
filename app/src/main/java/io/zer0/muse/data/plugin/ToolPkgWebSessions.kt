package io.zer0.muse.data.plugin

import android.webkit.WebView
import io.zer0.common.AppJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonElement
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.resume

internal class ToolPkgUiGuard(private val current: () -> Boolean) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ToolPkgUiGuard>

    fun verify() = check(current()) { "The plugin page changed" }
}

internal class ToolPkgWebSession(val owner: String, val identity: String, val source: String? = null) {
    val id: String = UUID.randomUUID().toString()
    private val replies = ConcurrentHashMap<String, (JsonElement) -> Unit>()

    fun expect(ticket: String, reply: (JsonElement) -> Unit): Boolean {
        if (replies.size >= 16) return false
        replies[ticket] = reply
        return true
    }

    fun waiting(ticket: String) = replies.containsKey(ticket)

    fun settle(ticket: String, result: JsonElement) {
        replies.remove(ticket)?.invoke(result)
    }

    fun cancel(ticket: String) {
        replies.remove(ticket)
    }
}

internal object ToolPkgWebSessions {
    private data class Entry(val session: ToolPkgWebSession, val view: WebView, val url: String, val document: Int?)
    private val views = mutableMapOf<Pair<String, String>, Entry>()

    fun bind(session: ToolPkgWebSession, key: String, view: WebView, url: String, document: Int?) {
        views[session.id to key] = Entry(session, view, url, document)
    }

    fun unbind(session: ToolPkgWebSession, key: String, view: WebView) {
        val id = session.id to key
        if (views[id]?.view === view) views.remove(id)
    }

    suspend fun evaluate(
        session: String,
        owner: String,
        identity: String,
        source: String?,
        key: String,
        document: Int?,
        script: String,
    ): JsonElement = withContext(Dispatchers.Main.immediate) {
        require(script.length <= 16_000)
        val entry = requireNotNull(views[session to key]) { "WebView is not attached" }
        check(
            entry.session.owner == owner && entry.session.identity == identity && entry.session.source == source &&
                entry.document == document && entry.view.url == entry.url && entry.view.settings.javaScriptEnabled,
        ) { "WebView is unavailable" }
        val result = withTimeout(3_000) {
            suspendCancellableCoroutine<String> { continuation ->
                entry.view.evaluateJavascript(script) { result ->
                    if (continuation.isActive) continuation.resume(result ?: "null")
                }
            }
        }
        check(views[session to key] === entry && entry.view.url == entry.url) { "WebView changed" }
        require(result.length <= 64_000) { "WebView result exceeds size limit" }
        AppJson.parseToJsonElement(result)
    }
}
