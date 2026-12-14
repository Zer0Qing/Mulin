package io.zer0.muse.data.plugin

import io.zer0.ai.core.parseProviderAddress
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

internal class ToolPkgProviderInvocation(
    val packageId: String,
    val contentIdentity: String,
    private val endpoint: HttpUrl,
    val validate: suspend () -> Unit,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ToolPkgProviderInvocation> {
        private val networkStarts = setOf("toolpkg_http", "toolpkg_http_start")
        private val allowed = networkStarts + setOf(
            "toolpkg_context", "toolpkg_progress",
            "toolpkg_transfer_next", "toolpkg_transfer_cancel",
        )

        fun endpoint(value: String): HttpUrl? = parseProviderAddress(value)?.takeIf {
            it.isHttps && '%' !in it.encodedPath
        }
    }

    var bridgeIssue: ToolPkgProviderIssue? = null
        private set

    fun noteFailure(action: String) {
        if (action in networkStarts && bridgeIssue == null) bridgeIssue = ToolPkgProviderIssue.CONNECTION
    }

    fun restrict(action: String, params: JsonObject): JsonObject {
        if (action !in allowed) {
            bridgeIssue = ToolPkgProviderIssue.UNSUPPORTED
            throw ToolPkgProviderFailure(ToolPkgProviderIssue.UNSUPPORTED)
        }
        if (action !in networkStarts) return params
        val target = params.string("url")?.toHttpUrlOrNull()
        val basePath = endpoint.encodedPath.trimEnd('/')
        val method = (params.string("method") ?: "GET").uppercase(java.util.Locale.ROOT)
        val modelsPath = when {
            basePath.endsWith("/chat/completions", ignoreCase = true) -> basePath.dropLast("/chat/completions".length) + "/models"
            basePath.endsWith("/responses", ignoreCase = true) -> basePath.dropLast("/responses".length) + "/models"
            else -> "$basePath/models"
        }
        val readOnlyModels = method in setOf("GET", "HEAD") && target?.encodedPath == modelsPath
        if (target == null || !target.isHttps || target.host != endpoint.host || target.port != endpoint.port ||
            target.username.isNotEmpty() || target.password.isNotEmpty() || target.fragment != null ||
            '%' in target.encodedPath || method !in setOf("GET", "HEAD", "POST") ||
            !(readOnlyModels || target.encodedPath == basePath || target.encodedPath.startsWith("$basePath/"))
        ) {
            bridgeIssue = ToolPkgProviderIssue.ENDPOINT
            throw ToolPkgProviderFailure(ToolPkgProviderIssue.ENDPOINT)
        }
        return JsonObject(params + ("followRedirects" to JsonPrimitive(false)))
    }
}

internal suspend fun <T> withToolPkgProviderLease(
    validate: suspend () -> Unit,
    changes: Flow<Unit> = emptyFlow(),
    action: suspend () -> T,
): T {
    validate()
    return coroutineScope {
        val running = async { action().also { validate() } }
        val monitor = async {
            while (true) {
                delay(100)
                validate()
            }
        }
        val updates = launch { changes.collect { validate() } }
        try {
            select {
                running.onAwait { it }
                monitor.onAwait { error("Provider lease monitor ended") }
            }
        } finally {
            monitor.cancel()
            updates.cancel()
        }
    }
}
