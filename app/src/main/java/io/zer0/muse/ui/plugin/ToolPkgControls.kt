package io.zer0.muse.ui.plugin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import io.zer0.muse.R
import io.zer0.muse.data.plugin.PluginManager
import io.zer0.muse.data.plugin.ToolPkgEvents
import io.zer0.muse.data.plugin.ToolPkgFeatures
import io.zer0.muse.data.plugin.ToolPkgHost
import io.zer0.muse.data.plugin.ToolPkgStreamContext
import io.zer0.muse.data.plugin.bool
import io.zer0.muse.data.plugin.string
import io.zer0.muse.data.plugin.toolPkgChunks
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseActionSheetRow
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseSwitch
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

@Composable
internal fun ToolPkgConversation(session: String?, streaming: Boolean, scope: CoroutineScope) {
    if (session == null) return
    val grant = ToolPkgFeatures.CHAT_EVENTS
    val running by rememberUpdatedState(streaming)
    DisposableEffect(session) {
        val view = buildJsonObject {
            put("viewId", java.util.UUID.randomUUID().toString())
            put("runtime", "main")
        }
        val observer = scope.launch {
            try {
                ToolPkgEvents.deliver("ChatViewHook", grant, "view_opened", view, session)
                snapshotFlow { running }.collect { active ->
                    ToolPkgEvents.deliver("ChatViewHook", grant, "view_updated", view, session)
                    val payload = buildJsonObject {
                        put("slot", "main")
                        put("state", if (active) "receiving" else "idle")
                        put("isActive", active)
                        put("isStreaming", active)
                        put("timestamp", System.currentTimeMillis())
                    }
                    ToolPkgEvents.deliver("ChatRuntimeHook", grant, "state_changed", payload, session)
                }
            } finally {
                withContext(NonCancellable) {
                    withTimeoutOrNull(2_000L) { ToolPkgEvents.deliver("ChatViewHook", grant, "view_closed", view, session) }
                }
            }
        }
        onDispose { observer.cancel() }
    }
}

@Composable
internal fun ToolPkgControls(host: ToolPkgHost, plugin: PluginManager.InstalledPlugin, catalog: JsonObject) {
    if (host.permitted(plugin, ToolPkgFeatures.TOGGLE)) ToolPkgToggles(host, plugin)
    if (host.permitted(plugin, ToolPkgFeatures.PROVIDER)) {
        (catalog["providers"] as? JsonArray)?.filterIsInstance<JsonObject>()?.forEach { item ->
            key(item.string("id")) { ToolPkgProvider(host, plugin, item) }
        }
    }
}

@Composable
private fun ToolPkgToggles(host: ToolPkgHost, plugin: PluginManager.InstalledPlugin) {
    var toggles by remember { mutableStateOf<List<JsonObject>>(emptyList()) }
    var revision by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    var running by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    suspend fun request(item: JsonObject?): Boolean {
        if (running) return false
        running = true
        error = null
        try {
            val result = host.dispatch(
                plugin.id,
                plugin.contentSha256,
                buildJsonObject {
                    put("op", "toggle")
                    if (item != null) put("id", item.string("hook"))
                    put(
                        "event",
                        buildJsonObject {
                            put("action", if (item == null) "create" else "toggle")
                            if (item != null) {
                                put("toggleId", item.string("id"))
                                put("isChecked", !item.bool("checked"))
                            }
                        },
                    )
                },
            )
            if (item == null) toggles = (result.jsonObject["toggles"] as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty().take(40)
            return true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            error = failure.message?.take(200).orEmpty()
            return false
        } finally {
            running = false
        }
    }
    LaunchedEffect(revision) { request(null) }
    Text(stringResource(R.string.toolpkg_controls), style = MaterialTheme.typography.titleMedium)
    error?.let {
        Text(stringResource(R.string.toolpkg_action_failed, it), color = MaterialTheme.colorScheme.error)
        MuseCapsuleButton(stringResource(R.string.common_retry), { revision++ }, enabled = !running)
    }
    if (toggles.isEmpty() && !running && error == null) Text(stringResource(R.string.toolpkg_no_controls))
    toggles.forEach { item ->
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            val label = item.string("title").orEmpty()
            Column(Modifier.weight(1f)) {
                Text(label)
                item.string("description")?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
            MuseSwitch(
                checked = item.bool("checked"),
                contentDescription = label,
                onCheckedChange = if (running) {
                    null
                } else {
                    { scope.launch { if (request(item)) revision++ } }
                },
            )
        }
    }
}

/** Endpoint and credentials are deliberately local to this one plugin and open page. */
@Composable
private fun ToolPkgProvider(host: ToolPkgHost, plugin: PluginManager.InstalledPlugin, provider: JsonObject) {
    var endpoint by remember { mutableStateOf("") }
    var secret by remember(endpoint) { mutableStateOf("") }
    var model by remember(endpoint, secret) { mutableStateOf("") }
    var models by remember(endpoint, secret) { mutableStateOf<List<String>>(emptyList()) }
    var text by remember { mutableStateOf("") }
    var answer by remember(endpoint, secret, model) { mutableStateOf("") }
    var error by remember(endpoint, secret, model) { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val contextEmptyModels = stringResource(R.string.toolpkg_missing_model)
    fun submit(method: String) {
        if (busy) return
        busy = true
        error = null
        answer = ""
        val args = buildJsonObject {
            put("op", "provider")
            put("method", method)
            put("id", provider.string("id"))
            put(
                "event",
                buildJsonObject {
                    put(
                        "config",
                        buildJsonObject {
                            put("apiEndpoint", endpoint.trim())
                            put("apiKey", secret)
                            put("modelName", model.trim())
                        },
                    )
                    if (method == "sendMessage") {
                        put("stream", true)
                        put(
                            "chatHistory",
                            buildJsonArray {
                                add(
                                    buildJsonObject {
                                        put("kind", "USER")
                                        put("content", text)
                                    },
                                )
                            },
                        )
                    }
                },
            )
        }
        scope.launch {
            try {
                val stream = ToolPkgStreamContext { value ->
                    val chunk = toolPkgChunks(value).joinToString("")
                    withContext(kotlinx.coroutines.Dispatchers.Main.immediate) {
                        require(chunk.length <= 65_536 - answer.length)
                        answer += chunk
                    }
                }
                val result = if (method == "sendMessage") {
                    withContext(stream) {
                        host.dispatch(plugin.id, plugin.contentSha256, args)
                    }
                } else {
                    host.dispatch(plugin.id, plugin.contentSha256, args)
                }
                val data = result.jsonObject
                if (method == "listModels") {
                    models = (data["models"] as? JsonArray)?.filterIsInstance<JsonObject>()
                        ?.mapNotNull { it.string("id")?.takeIf(String::isNotBlank) }?.distinct()?.take(100).orEmpty()
                    if (models.isEmpty()) error = contextEmptyModels
                } else {
                    check(data["success"] != kotlinx.serialization.json.JsonPrimitive(false))
                    if (answer.isEmpty()) answer = toolPkgChunks(data).joinToString("").take(65_536)
                    check(answer.isNotBlank())
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = failure.javaClass.simpleName
            } finally {
                busy = false
            }
        }
    }
    val available = endpoint.trim().startsWith("https://") && !busy
    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
        Text(provider.string("title") ?: stringResource(R.string.toolpkg_provider), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.toolpkg_provider_notice, plugin.name), style = MaterialTheme.typography.bodySmall)
        MuseTextField(
            endpoint,
            { endpoint = it },
            Modifier.fillMaxWidth(),
            enabled = !busy,
            singleLine = true,
            label = { Text(stringResource(R.string.toolpkg_endpoint)) },
            placeholder = { Text("https://") },
        )
        MuseTextField(
            secret,
            { secret = it },
            Modifier.fillMaxWidth(),
            enabled = !busy,
            singleLine = true,
            label = { Text(stringResource(R.string.settings_asr_api_key)) },
            visualTransformation = PasswordVisualTransformation(),
        )
        MuseCapsuleButton(stringResource(R.string.toolpkg_models), {
            submit("listModels")
        }, enabled = available, variant = IosCapsuleButtonVariant.Secondary)
        models.forEach { id ->
            MuseActionSheetRow(id, enabled = !busy) {
                model = id
                models = emptyList()
            }
        }
        MuseTextField(
            model,
            { model = it },
            Modifier.fillMaxWidth(),
            enabled = !busy,
            singleLine = true,
            label = { Text(stringResource(R.string.toolpkg_model)) },
        )
        MuseTextField(
            text,
            { text = it.take(8192) },
            Modifier.fillMaxWidth(),
            enabled = !busy,
            label = { Text(stringResource(R.string.toolpkg_prompt)) },
        )
        MuseCapsuleButton(
            stringResource(R.string.toolpkg_send),
            { submit("sendMessage") },
            enabled = available && text.isNotBlank() && model.isNotBlank(),
            loading = busy,
        )
        error?.let { Text(stringResource(R.string.toolpkg_action_failed, it), color = MaterialTheme.colorScheme.error) }
        if (answer.isNotBlank()) SelectionContainer { Text(answer) }
    }
}
