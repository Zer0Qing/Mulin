package io.zer0.muse.ui.plugin

import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.zer0.muse.R
import io.zer0.muse.data.plugin.PluginCapabilityGateway
import io.zer0.muse.data.plugin.PluginCapabilityGrant
import io.zer0.muse.data.plugin.PluginManager
import io.zer0.muse.data.plugin.PluginSessionContext
import io.zer0.muse.data.plugin.ToolPkgBluetoothBridge
import io.zer0.muse.data.plugin.ToolPkgBluetoothSource
import io.zer0.muse.data.plugin.ToolPkgFeatures
import io.zer0.muse.data.plugin.ToolPkgHost
import io.zer0.muse.data.plugin.ToolPkgIdentity
import io.zer0.muse.data.plugin.ToolPkgNativeTarget
import io.zer0.muse.data.plugin.ToolPkgUiGuard
import io.zer0.muse.data.plugin.ToolPkgWebSession
import io.zer0.muse.data.plugin.ToolPkgWindows
import io.zer0.muse.data.plugin.bool
import io.zer0.muse.data.plugin.string
import io.zer0.muse.ui.common.form.MuseActionSheetRow
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.navigation.MuseTopBarIconButton
import io.zer0.muse.ui.common.state.MuseIndeterminateProgressBar
import io.zer0.muse.ui.common.surface.MuseSurface
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.UUID
import kotlin.coroutines.EmptyCoroutineContext

internal data class ToolPkgLaunch(
    val plugin: PluginManager.InstalledPlugin,
    val message: JsonObject? = null,
    val sessionId: String? = null,
    val openKey: String? = null,
    val instance: String = UUID.randomUUID().toString(),
)

internal object ToolPkgPanels {
    var launch by mutableStateOf<ToolPkgLaunch?>(null)

    fun chatPlugins(): List<PluginManager.InstalledPlugin> {
        val host = ToolPkgHost.current() ?: return emptyList()
        return host.manager.list().filter { plugin ->
            plugin.toolPkgMain && host.permitted(plugin, PluginCapabilityGateway.UI_INTERACTIVE) &&
                (
                    host.permitted(plugin, ToolPkgFeatures.TOGGLE) ||
                        plugin.toolPkgFeatures.any { it == "NavigationEntry" || it == "ToolboxUiModule" }
                    )
        }
    }

    fun messagePlugins(): List<PluginManager.InstalledPlugin> {
        val host = ToolPkgHost.current() ?: return emptyList()
        return host.manager.list().filter {
            it.toolPkgMain && host.permitted(it, PluginCapabilityGateway.UI_INTERACTIVE) &&
                (host.permitted(it, ToolPkgFeatures.MESSAGE_MENU) || host.permitted(it, ToolPkgFeatures.RENDER))
        }
    }

    fun showMessage(plugin: PluginManager.InstalledPlugin, sessionId: String, id: String, sender: String, body: String, index: Int) {
        launch = ToolPkgLaunch(
            plugin,
            message = buildJsonObject {
                put("messageIndex", index)
                put(
                    "message",
                    buildJsonObject {
                        put("id", id)
                        put("sender", sender)
                        put("content", body)
                    },
                )
            },
            sessionId = sessionId,
        )
    }
}

@Composable
internal fun ToolPkgEntry(plugin: PluginManager.InstalledPlugin) {
    if (!plugin.enabled || !plugin.toolPkgMain) return
    val host = ToolPkgHost.current() ?: return
    val tick by host.ledger.changes.collectAsState()
    val allowed = remember(plugin, tick) { host.permitted(plugin, PluginCapabilityGateway.UI_INTERACTIVE) }
    MuseActionSheetRow(
        text = stringResource(if (allowed) R.string.toolpkg_open else R.string.toolpkg_allow_ui),
        icon = MuseIcons.puzzle,
        enabled = allowed,
    ) { ToolPkgPanels.launch = ToolPkgLaunch(plugin) }
}

@Composable
internal fun ToolPkgApplicationLayer(manager: PluginManager, activity: ComponentActivity) {
    val host = remember { ToolPkgHost.current() } ?: return
    LaunchedEffect(host) { ToolPkgDesktopWidgets.observe(activity, host) }
    val revision by manager.revisionFlow.collectAsState()
    val installed = remember(revision) { manager.list().filter { it.toolPkgMain && it.enabled } }
    if (installed.isEmpty()) {
        LaunchedEffect(revision) { ToolPkgPanels.launch = null }
        host.chat?.let { ToolPkgChatDialog(it.approval) }
        return
    }
    val global by host.settings.pluginsGloballyEnabledFlow.collectAsState(initial = null)
    val tick by host.ledger.changes.collectAsState()
    val request = ToolPkgPanels.launch
    fun allowed(id: String, identity: String, vararg caps: String): Boolean {
        val p = installed.find { it.id == id && it.contentSha256 == identity } ?: return false
        return global == true && host.currentPackage(id, identity) && host.permitted(p, PluginCapabilityGateway.UI_INTERACTIVE) &&
            caps.all { host.permitted(p, it) }
    }
    ToolPkgOverlayBinding(host, activity)
    val valid = request != null && allowed(request.plugin.id, request.plugin.contentSha256) &&
        (
            request.message == null || host.permitted(request.plugin, ToolPkgFeatures.MESSAGE_MENU) ||
                host.permitted(request.plugin, ToolPkgFeatures.RENDER)
            )
    LaunchedEffect(revision, tick, global, request) {
        if (global != null) {
            host.windows.retain { allowed(it.owner, it.identity, ToolPkgFeatures.OVERLAY) }
            if (!valid && ToolPkgPanels.launch == request) ToolPkgPanels.launch = null
        }
    }
    if (global != true) return
    if (request != null && valid) {
        key(request) {
            Dialog(
                onDismissRequest = { if (ToolPkgPanels.launch === request) ToolPkgPanels.launch = null },
                properties = DialogProperties(usePlatformDefaultWidth = false),
            ) {
                Box(Modifier.fillMaxSize()) {
                    ToolPkgPage(host, request, activity) { if (ToolPkgPanels.launch === request) ToolPkgPanels.launch = null }
                    ToolPkgWindowLayer(host)
                }
            }
        }
    } else {
        ToolPkgWindowLayer(host)
    }
    host.chat?.let { ToolPkgChatDialog(it.approval) }
}

internal fun screenAction(screen: JsonObject, key: String, value: JsonElement, web: ToolPkgWebSession? = null): JsonObject =
    buildJsonObject {
        put("op", "screen")
        listOf("route", "page", "state", "params").forEach { name -> screen[name]?.let { put(name, it) } }
        put("action", key)
        val message = (value as? JsonObject).takeIf { key.substringAfter(':').startsWith("web-message-") }
        val ticket = message?.string("ticket")
        if (ticket != null) put("webReply", ticket)
        put("value", if (ticket != null) message["args"] ?: JsonNull else value)
        web?.let { put("viewSession", it.id) }
    }

private fun JsonObject.items(key: String) = (get(key) as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()

@Composable
private fun ToolPkgPage(host: ToolPkgHost, request: ToolPkgLaunch, activity: ComponentActivity, dismiss: () -> Unit) {
    val plugin = request.plugin
    val overlayGrants by host.windows.systemGrants.collectAsState()
    val overlay = remember(plugin) { ToolPkgWindows.Permission(plugin.id, plugin.contentSha256, plugin.name) }
    val scope = rememberCoroutineScope()
    var catalog by remember { mutableStateOf<JsonObject?>(null) }
    var screen by remember { mutableStateOf<JsonObject?>(null) }
    var loading by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    val current = screen
    val tree = current?.get("tree") as? JsonObject
    val route = current?.string("route")
    val ordinaryPage = route != null && request.message == null && request.sessionId == null
    val bluetooth = remember(host, plugin, route, ordinaryPage) {
        if (ordinaryPage && request.openKey == null && ToolPkgBluetoothBridge.CAPABILITY in plugin.capabilities) {
            host.bluetoothSource(plugin)
        } else {
            null
        }
    }
    if (bluetooth != null) ToolPkgBluetoothPrompts(activity, bluetooth)
    var nativeSelection by remember(route) { mutableStateOf<Int?>(null) }
    var nativeTarget by remember(route) { mutableStateOf<ToolPkgNativeTarget?>(null) }
    val automation by host.settings.automationEnabledFlow.collectAsState(initial = false)
    val permissionRevision by host.ledger.permissions.collectAsState()
    val nativeSelected = nativeSelection == permissionRevision
    val windows by host.windows.windows.collectAsState()
    val nativeGrant = remember(plugin, permissionRevision) {
        host.ledger.permissionView(plugin.id).grants["host.tool.invoke"]?.let {
            it.allowed && it.decidedBy == PluginCapabilityGrant.DECIDED_BY_USER
        } == true && host.permitted(plugin, "host.tool.invoke")
    }
    val nativeAvailable = ordinaryPage && automation && nativeGrant &&
        windows.none { it.visible }
    LaunchedEffect(nativeAvailable, permissionRevision) {
        if (!nativeAvailable || !nativeSelected) nativeSelection = null
    }
    val page = current?.get("page") ?: current?.get("route")
    val web = remember(plugin.id, plugin.contentSha256, request.sessionId, page) {
        ToolPkgWebSession(plugin.id, plugin.contentSha256, request.sessionId)
    }
    val terminal = key(page) { rememberToolPkgTerminal(host, plugin, activity) }
    ToolPkgPicker(host, plugin.id, plugin.contentSha256, web.id)
    ToolPkgHandoffUi(host, plugin.id, plugin.contentSha256, web.id)
    ToolPkgBrowserPreview(host, plugin.id, plugin.contentSha256, "view:${web.id}")
    val webEvents = remember(web) { ArrayDeque<Pair<String, JsonElement>>() }
    val selectable = catalog
    fun back() {
        if (current != null && request.openKey == null && !loading) {
            terminal.sessions.value.forEach { terminal.stop(it.id) }
            screen = null
            failure = null
        } else {
            dismiss()
        }
    }
    BackHandler { back() }
    fun run(action: JsonObject, close: Boolean = false, control: String? = null) {
        if (loading) return
        val ticket = action.string("webReply")
        if (ticket != null && !web.waiting(ticket)) return
        val legacyControl = control != null && !control.startsWith("web-") && !control.startsWith("widget-")
        val origin = nativeTarget?.takeIf { legacyControl && nativeAvailable && nativeSelected && it.current() }
        failure = null
        loading = true
        val terminalOrigin = if (ordinaryPage && control in setOf("click", "confirm")) terminal.origin() else null
        scope.launch {
            try {
                val guard = ToolPkgUiGuard {
                    ToolPkgPanels.launch === request && (ticket == null || web.waiting(ticket))
                }
                val session = if (request.sessionId != null && action.string("op") != "catalog") {
                    PluginSessionContext(request.sessionId)
                } else {
                    EmptyCoroutineContext
                }
                val bluetoothOrigin = if (legacyControl && bluetooth != null) {
                    ToolPkgBluetoothSource.Action(bluetooth)
                } else {
                    EmptyCoroutineContext
                }
                val nativeOrigin = origin?.let { ToolPkgNativeTarget.Origin(it) } ?: EmptyCoroutineContext
                val response = withContext(guard + session + bluetoothOrigin + nativeOrigin + (terminalOrigin ?: EmptyCoroutineContext)) {
                    host.dispatch(plugin.id, plugin.contentSha256, action)
                }
                require(response is JsonObject)
                if (ticket != null && !web.waiting(ticket)) return@launch
                when {
                    response.bool("closed") || close -> dismiss()
                    action.string("op") == "catalog" -> catalog = response
                    else -> {
                        require(response["tree"] is JsonObject)
                        screen = if ("receipt" in response) JsonObject(response - "receipt") else response
                    }
                }
                if (ticket != null) web.settle(ticket, response["receipt"] ?: JsonNull)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                failure = error.message?.take(240).orEmpty()
            } finally {
                if (ticket != null) web.settle(ticket, JsonNull)
                loading = false
                val next = screen
                val event = webEvents.removeFirstOrNull()
                if (currentCoroutineContext().isActive && next != null && (next["page"] ?: next["route"]) == page && event != null) {
                    run(screenAction(next, event.first, event.second, web))
                }
            }
        }
    }
    LaunchedEffect(reload) {
        run(
            buildJsonObject {
                if (request.openKey != null) {
                    put("op", "open")
                    put("key", request.openKey)
                } else {
                    put("op", "catalog")
                }
            },
        )
    }
    MuseSurface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(MuseSpacing.lg)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (current != null && request.openKey == null) {
                    MuseTopBarIconButton(MuseIcons.arrowLeft, stringResource(R.string.action_back), ::back, enabled = !loading)
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        current?.string("title") ?: plugin.name,
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        if (current == null) "ToolPkg · ${plugin.toolPkgApi}" else plugin.name,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                MuseTopBarIconButton(MuseIcons.x, stringResource(R.string.common_close), dismiss)
            }
            if (loading) MuseIndeterminateProgressBar()
            if (nativeAvailable) {
                MuseActionSheetRow(
                    stringResource(if (nativeSelected) R.string.toolpkg_native_test_stop else R.string.toolpkg_native_test_open),
                    icon = MuseIcons.puzzle,
                    enabled = nativeSelected || !loading,
                ) {
                    if (nativeSelected) nativeTarget?.stop()
                    nativeSelection = if (nativeSelected) null else permissionRevision
                }
                if (nativeSelected) {
                    key(route, permissionRevision) {
                        ToolPkgNativeTestArea(
                            ToolPkgIdentity(plugin.id, plugin.contentSha256),
                            plugin.name,
                            activity.javaClass.name,
                            ownsPage = {
                                ToolPkgPanels.launch === request && host.currentPackage(plugin.id, plugin.contentSha256) &&
                                    host.windows.windows.value.none { it.visible } &&
                                    host.ledger.permissions.value == permissionRevision
                            },
                            onTarget = { nativeTarget = it },
                        )
                    }
                }
            }
            if (current == null && host.permitted(plugin, ToolPkgFeatures.OVERLAY)) {
                val authorized = overlay in overlayGrants
                MuseActionSheetRow(
                    stringResource(if (authorized) R.string.toolpkg_overlay_revoke else R.string.toolpkg_overlay_title),
                    icon = MuseIcons.puzzle,
                    enabled = !loading,
                ) {
                    if (authorized) host.windows.revoke(overlay) else host.windows.request(overlay)
                }
            }
            failure?.let { detail ->
                Text(stringResource(R.string.toolpkg_action_failed, detail), color = MaterialTheme.colorScheme.error)
                if (selectable == null) MuseCapsuleButton(stringResource(R.string.common_retry), { reload++ }, enabled = !loading)
            }
            key(page) {
                Column(
                    Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = MuseSpacing.lg),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.md),
                ) {
                    ToolPkgTerminalControls(terminal, plugin.name)
                    if (tree != null) {
                        CompositionLocalProvider(LocalToolPkgWebSession provides web) {
                            ToolPkgView(tree, !loading) { key, value, close ->
                                if (key != null) {
                                    if (loading && key.substringAfter(':').startsWith("web-") && webEvents.size < 16) {
                                        webEvents.addLast(key to value)
                                    } else {
                                        run(
                                            screenAction(current, key, value, web),
                                            close,
                                            control = key.substringAfter(':'),
                                        )
                                    }
                                } else if (close) dismiss()
                            }
                        }
                    } else if (selectable != null) {
                        val message = request.message
                        val sender = (message?.get("message") as? JsonObject)?.string("sender")
                        val pages = if (message == null) {
                            selectable.items("pages")
                        } else {
                            buildList {
                                if (host.permitted(plugin, ToolPkgFeatures.MESSAGE_MENU)) {
                                    addAll(
                                        selectable.items("menus").filter {
                                            val senders = it["senders"] as? JsonArray
                                            senders.isNullOrEmpty() || JsonPrimitive(sender) in senders
                                        },
                                    )
                                }
                                if (host.permitted(plugin, ToolPkgFeatures.RENDER)) {
                                    val body = (message["message"] as? JsonObject)?.string("content").orEmpty()
                                    for (item in selectable.items("renderers")) {
                                        val tag = item.string("tag") ?: continue
                                        if (!tag.matches(Regex("[a-zA-Z_][a-zA-Z_.0-9:-]{0,63}"))) continue
                                        val start = Regex("<" + Regex.escape(tag) + "(?=[\\s>])").find(body)?.range?.first ?: continue
                                        val end = body.indexOf("</$tag>", start)
                                        if (end >= start && end - start <= 65536) {
                                            add(
                                                JsonObject(
                                                    item + ("xmlContent" to JsonPrimitive(body.substring(start, end + tag.length + 3))),
                                                ),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        if (message == null) ToolPkgControls(host, plugin, selectable)
                        if (pages.isEmpty() && (
                                message != null ||
                                    (!host.permitted(plugin, ToolPkgFeatures.TOGGLE) && !host.permitted(plugin, ToolPkgFeatures.PROVIDER))
                                )
                        ) {
                            Text(stringResource(if (message == null) R.string.toolpkg_no_page else R.string.toolpkg_no_action))
                        } else {
                            if (message != null) Text(stringResource(R.string.toolpkg_message_notice))
                            pages.forEach { page ->
                                MuseActionSheetRow(page.string("title").orEmpty(), icon = MuseIcons.puzzle, enabled = !loading) {
                                    run(
                                        buildJsonObject {
                                            if (message != null && "xmlContent" in page) {
                                                put("op", "xml")
                                                put("id", page.string("id"))
                                                put(
                                                    "event",
                                                    buildJsonObject {
                                                        put("tagName", page.string("tag"))
                                                        put("xmlContent", page.string("xmlContent"))
                                                    },
                                                )
                                            } else if (message != null) {
                                                put("op", "menu")
                                                put("id", page.string("id"))
                                                val extra = if (host.permitted(plugin, ToolPkgFeatures.SESSION)) {
                                                    mapOf("chatId" to JsonPrimitive(request.sessionId))
                                                } else {
                                                    emptyMap()
                                                }
                                                put("event", JsonObject(message + extra))
                                            } else {
                                                put("op", "open")
                                                put("key", page.string("key"))
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
