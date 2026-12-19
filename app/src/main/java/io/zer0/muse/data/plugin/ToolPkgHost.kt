package io.zer0.muse.data.plugin

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.common.AppJson
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.MainActivity
import io.zer0.muse.BuildConfig
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.tools.AgentConcurrencyLimiter
import io.zer0.muse.tools.ToolRegistry
import io.zer0.muse.tools.script.NodePluginEngine
import io.zer0.muse.tools.script.SkillBridge
import io.zer0.muse.tools.script.SkillBridge.HandleResult
import io.zer0.muse.tools.script.SkillEngineResult
import io.zer0.muse.ui.common.CurrentActivityTracker
import io.zer0.muse.ui.plugin.ToolPkgSettingsApproval
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipFile
import kotlin.coroutines.coroutineContext
import io.zer0.muse.data.primaryLocale

/** All entry points, including UI callbacks, use the same signed package and live permission ledger. */
internal class ToolPkgHost(
    private val context: Context,
    val manager: PluginManager,
    val settings: SettingsRepository,
    private val toolBridge: PluginToolInvokeBridge,
    private val chatBridge: PluginChatBridge,
    private val modelBridge: PluginModelBridge,
    private val toolRegistry: ToolRegistry? = null,
    private val delegationLimiter: AgentConcurrencyLimiter? = null,
    val chat: ToolPkgChatBridge? = null,
    private val memoryBridge: ToolPkgMemoryBridge,
    private val softwareSettings: ToolPkgSoftwareSettings,
) {
    val ledger = PluginCapabilityLedgers.shared(context)
    val windows = ToolPkgWindows()
    val picker = ToolPkgPick(context)
    private val mediaPlayback = ToolPkgMediaPlayback(context)
    private val tasker = ToolPkgTasker(context, settings)
    private val bluetooth by lazy { ToolPkgAndroidBluetooth(context) }
    val handoff = ToolPkgHandoff(context)
    val browser = ToolPkgBrowser()
    private val visits = ToolPkgVisits()
    private val router = PluginBridgeRouter(
        context,
        { id, key, newValue -> manager.setPluginConfig(id, key, newValue) },
        toolBridge, chatBridge, modelBridge,
    )

    suspend fun enabled() = !PluginKillSwitch.isDisabled(context) && settings.arePluginsGloballyEnabled()

    fun permitted(plugin: PluginManager.InstalledPlugin, capability: String, estimate: Boolean = false): Boolean {
        if (!plugin.enabled || !plugin.installationConfirmed || plugin.toolPkgApi == null || capability !in plugin.capabilities) {
            return false
        }
        val grants = if (estimate) ledger.estimateCapabilities(plugin.id, plugin.capabilities)
        else ledger.grantedCapabilities(plugin.id, plugin.capabilities)
        return capability in grants
    }

    fun currentPackage(pluginId: String, identity: String): Boolean =
        !PluginKillSwitch.isDisabled(context) && manager.findPlugin(pluginId)?.let {
            it.enabled && it.installationConfirmed && it.contentSha256 == identity
        } == true

    private fun PluginSessionContext?.uiSource(): String? =
        this?.sessionId?.takeUnless { it.isBlank() || it == PluginChatBridge.SESSION_PLACEHOLDER }

    internal suspend fun promptSourceCurrent(source: PluginSessionContext): Boolean =
        chatBridge.isPromptSourceCurrent(source)

    internal suspend fun chatViewSource(source: PluginSessionContext) = chatBridge.promptSource(source)

    fun bluetoothSource(
        plugin: PluginManager.InstalledPlugin,
        adapter: ToolPkgBluetoothAdapter = bluetooth,
    ): ToolPkgBluetoothSource {
        val capability = ToolPkgBluetoothBridge.CAPABILITY
        val grant = ledger.permissionView(plugin.id).grants[capability]
        return ToolPkgBluetoothSource(ToolPkgIdentity(plugin.id, plugin.contentSha256), safeBluetoothLabel(plugin.name), adapter) {
            val installed = manager.findPlugin(plugin.id)
            installed != null && enabled() && installed.contentSha256 == plugin.contentSha256 &&
                manager.trustedPublishers().any {
                    it.publisherId == installed.publisherId && it.fingerprint == installed.publisherKeyFingerprint
                } &&
                grant?.allowed == true && grant.decidedBy == PluginCapabilityGrant.DECIDED_BY_USER &&
                grant.decidedAt >= installed.installedAt && grant == ledger.permissionView(plugin.id).grants[capability] &&
                permitted(installed, capability) && permitted(installed, PluginCapabilityGateway.UI_INTERACTIVE)
        }
    }

    suspend fun browserPreviewValid(owner: ToolPkgVisits.Owner): Boolean {
        val plugin = manager.findPlugin(owner.pkg) ?: return false
        return handoff.isForeground(ToolPkgIdentity(owner.pkg, owner.identity), owner.source.removePrefix("view:")) &&
            toolPkgUnlocked(context) && enabled() && currentPackage(owner.pkg, owner.identity) &&
            owner.revision == manager.revisionFlow.value && owner.permissionRevision == ledger.permissions.value &&
            permitted(plugin, "network") && permitted(plugin, PluginCapabilityGateway.UI_INTERACTIVE)
    }

    internal suspend fun claimMessageProcessing(plugin: PluginManager.InstalledPlugin): ToolPkgInputLease? {
        if (!enabled() || !currentPackage(plugin.id, plugin.contentSha256)) return null
        val permissions = ledger.permissions.value
        val includeHistory = permitted(plugin, "chat.read")
        val includeSession = permitted(plugin, ToolPkgFeatures.SESSION)
        val grants = buildSet {
            add(ToolPkgFeatures.INPUT)
            if (includeHistory) add("chat.read")
            if (includeSession) add(ToolPkgFeatures.SESSION)
        }
        if (!ledger.claimToolPkg(plugin.id, plugin.capabilities, grants)) return null
        return ToolPkgInputLease(plugin.id, plugin.contentSha256, permissions, includeHistory, includeSession)
    }

    suspend fun dispatch(pluginId: String, identity: String, args: JsonObject): JsonElement = withContext(Dispatchers.IO) {
        coroutineContext[ToolPkgUiGuard]?.verify()
        check(enabled() && currentPackage(pluginId, identity)) { "Plugin disabled or updated" }
        val source = coroutineContext[PluginSessionContext].uiSource()
            ?.takeIf { args.string("op") in setOf("open", "screen", "menu", "xml") }
        if (source != null) check(chatBridge.isUiSourceCurrent(source)) { "The source chat is unavailable" }
        val verified = requireNotNull(manager.loadVerifiedPlugin(pluginId)) { "Package verification failed" }
        require(verified.manifest.hasToolPkgMain() && verified.contentIdentity == identity)
        val op = args.string("op")
        val probe = op == "messageProcessing" && args["probe"] == JsonPrimitive(true)
        val reply = op == "messageProcessing" && args.string("executionId") != null &&
            ToolPkgFeatures.SCOPED_SUBTASK in verified.manifest.hooks
        val result = if (op == "estimatePrompt" || probe) {
            // Fixed-budget reads do not consume extended runtime grants or update the execution circuit breaker.
            execute(verified.manifest, verified.entryCode, ToolPkgBundle.HOST_FUNCTION, "[$args]", PluginExecutionBudget.DEFAULT_TIMEOUT_MS)
        } else {
            PluginFunctionInvoker(context).call(
                verified.manifest, verified.entryCode, ToolPkgBundle.HOST_FUNCTION, "[$args]", null,
                timeoutMs = if (reply || op == "screen" || op == "provider") ToolPkgFeatures.SUBTASK_TIMEOUT_MS
                    else PluginExecutionBudget.DEFAULT_TIMEOUT_MS,
            )
        }
        check(enabled() && currentPackage(pluginId, identity)) { "Plugin disabled or updated" }
        if (source != null) check(chatBridge.isUiSourceCurrent(source)) { "The source chat is unavailable" }
        coroutineContext[ToolPkgUiGuard]?.verify()
        when (result) {
            is SkillEngineResult.Success -> {
                val response = AppJson.parseToJsonElement(result.valueJson)
                if (args.string("op") == "catalog") ToolPkgTemplates.hostCatalog(response) else response
            }
            is SkillEngineResult.Error -> error(result.message.take(384))
        }
    }

    suspend fun execute(
        manifest: PluginManifest,
        code: String,
        function: String,
        argsJson: String,
        timeoutMs: Long,
    ): SkillEngineResult = withContext(Dispatchers.IO) { coroutineScope {
        try {
            check(enabled()) { "Plugins disabled" }
            val verified = requireNotNull(manager.loadVerifiedPlugin(manifest.id)) { "Package verification failed" }
            require(verified.manifest == manifest && verified.entryCode == code)
            val args = (AppJson.parseToJsonElement(argsJson) as? JsonArray)?.singleOrNull() as? JsonObject
            val provider = coroutineContext[ToolPkgProviderInvocation]
            if (provider != null) {
                require(provider.packageId == manifest.id && provider.contentIdentity == verified.contentIdentity &&
                    function == ToolPkgBundle.HOST_FUNCTION && args?.string("op") == "provider")
                provider.validate()
            }
            val permissions = permissionsFor(manifest, function, args, provider != null)
            val hostEntry = function == ToolPkgBundle.HOST_FUNCTION
            check(manifest.tools.none { it.functionName == function } || verified.tools.any { it.functionName == function }) {
                "ToolPkg subpackage is disabled"
            }
            val op = args?.string("op").takeIf { hostEntry }
            val promptLease = coroutineContext[ToolPkgPromptLease].takeIf { op in setOf("prompt", "estimatePrompt") }
            if (op == "prompt" || op == "estimatePrompt" && args?.get("stages") != null) {
                require(promptLease != null) { "Prompt hook requires a source lease" }
            }
            val screenAction = args?.string("action").takeIf { op == "screen" }
            val webEvent = screenAction?.substringAfter(':')?.startsWith("web-") == true
            val background = coroutineContext[ToolPkgBackgroundSession]
            if (op == "background") {
                require(background?.identity == ToolPkgIdentity(verified.id, verified.contentIdentity)) {
                    "Background entry requires the foreground service"
                }
            }
            coroutineScope {
                val call = Invocation(
                    scope = this,
                    function = function.takeIf { name -> verified.tools.any { it.functionName == name } },
                    plugin = verified,
                    permissions = promptLease?.permissions ?: permissions,
                    catalog = op in setOf("catalog", "widget", "providerCatalog"),
                    screenMeasurement = op in setOf("open", "screen", "menu", "xml", "widget"),
                    uiEvent = screenAction != null && !webEvent,
                    webEvent = webEvent,
                    viewSession = args?.string("viewSession").takeIf { op == "screen" },
                    runtime = when {
                        background != null -> "main"
                        !hostEntry -> "sandbox"
                        op == "provider" -> "provider"
                        op in setOf("open", "screen", "menu", "xml", "widget") -> "ui"
                        else -> "main"
                    },
                    readOnly = promptLease != null || op == "estimatePrompt" ||
                        (op == "messageProcessing" && args?.get("probe") == JsonPrimitive(true)),
                    chatTool = manifest.tools.any { it.functionName == function },
                    inputLease = coroutineContext[ToolPkgInputLease].takeIf { op == "messageProcessing" },
                    source = coroutineContext[PluginSessionContext],
                    interactiveChat = manifest.tools.any { it.functionName == function } ||
                        (screenAction != null && !webEvent),
                    promptLease = promptLease,
                    estimating = op == "estimatePrompt",
                    event = op == "event",
                    processing = op == "messageProcessing",
                    processingExecution = args?.string("executionId").takeIf { op == "messageProcessing" },
                    timeoutMs = timeoutMs,
                )
                var completed = false
                try {
                    call.checkActive()
                    call.begin()
                    val result = call.runWithAuthorityWatch {
                        NodePluginEngine(context).callToolPkgFunction(
                            entryCode = if (manifest.tools.isEmpty()) verified.entryCode else ToolPkgSubpackages.guardedCode(verified.entryCode),
                            functionName = function, argsJson = argsJson,
                            timeoutMs = timeoutMs, scopeKey = manifest.id,
                            pluginConfigJson = when {
                                call.catalog || provider != null -> null
                                call.readOnly -> filterToolPkgPromptConfig(manager.getPluginConfigJson(manifest), manifest)
                                else -> manager.getPluginConfigJson(manifest)
                            },
                            bridgeHandler = call::bridge, background = background != null,
                        )
                    }
                    call.checkActive()
                    call.withProviderProgress(result).also {
                        completed = it is SkillEngineResult.Success
                    }
                } finally {
                    try {
                        if (!completed) {
                            call.cancelBluetooth()
                            call.abortPlayback()
                        }
                    } finally {
                        call.close()
                    }
                    val target = coroutineContext[ToolPkgNativeTarget.Origin]?.target
                    if (target != null) withContext(NonCancellable + Dispatchers.Main.immediate) {
                        call.endNativeObservation(target)
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: ToolPkgProviderFailure) {
            SkillEngineResult.Error(error.issue.name)
        } catch (error: Exception) {
            SkillEngineResult.Error(error.message?.take(384) ?: "ToolPkg invocation failed")
        }
    } }

    private fun permissionsFor(
        manifest: PluginManifest, function: String, args: JsonObject?, formalProvider: Boolean,
    ): Set<String> {
        if (manifest.tools.any { it.functionName == function }) return emptySet()
        require(manifest.hasToolPkgMain() && args != null)
        val ui = PluginCapabilityGateway.UI_INTERACTIVE
        return when (function) {
            PluginActivationBridge.ACTIVATION_FUNCTION -> when (args.string("event")) {
                "onStartup" -> setOf(ToolPkgFeatures.LIFECYCLE)
                "onMessage" -> setOf(PluginCapabilityGateway.EVENT_ON_MESSAGE)
                "onToolCall" -> setOf(PluginCapabilityGateway.EVENT_ON_TOOL_CALL)
                else -> error("Unknown lifecycle event")
            }
            PluginActivationBridge.TOOL_CALL_BEFORE_FUNCTION -> setOf(PluginCapabilityGateway.HOOK_TOOL_CALL_BEFORE)
            PluginActivationBridge.SYSTEM_PROMPT_FUNCTION -> setOf(PluginCapabilityGateway.HOOK_SYSTEM_PROMPT)
            "onPromptFinalize" -> setOf(ToolPkgFeatures.PROMPT)
            ToolPkgBundle.HOST_FUNCTION -> when (args.string("op")) {
                "catalog", "open", "screen", "widget" -> setOf(ui)
                "menu" -> setOf(ui, ToolPkgFeatures.MESSAGE_MENU)
                "providerCatalog" -> setOf(ToolPkgFeatures.PROVIDER)
                "provider" -> if (formalProvider) setOf(ToolPkgFeatures.PROVIDER, "network") else setOf(ui, ToolPkgFeatures.PROVIDER)
                "background" -> buildSet {
                    add(PluginCapabilityGateway.RUNTIME_SERVICE)
                    if (ToolPkgFeatures.LIFECYCLE in manifest.capabilities) add(ToolPkgFeatures.LIFECYCLE)
                }
                "prompt", "estimatePrompt" -> setOf(ToolPkgFeatures.PROMPT)
                "messageProcessing" -> setOf(ToolPkgFeatures.INPUT)
                "toggle" -> setOf(ui, ToolPkgFeatures.TOGGLE)
                "xml" -> setOf(ui, ToolPkgFeatures.RENDER)
                "event" -> buildSet {
                    val kind = args.string("kind")
                    add(when (kind) {
                        "ChatInputHook", "MessageProcessingPlugin" -> ToolPkgFeatures.INPUT
                        "ChatViewHook", "ChatRuntimeHook" -> ToolPkgFeatures.CHAT_EVENTS
                        "SummaryGenerateHook" -> ToolPkgFeatures.SUMMARY
                        "ToolLifecycleHook" -> PluginCapabilityGateway.EVENT_ON_TOOL_CALL
                        "AppLifecycleHook" -> ToolPkgFeatures.LIFECYCLE
                        "ChatMessageHook" -> PluginCapabilityGateway.EVENT_ON_MESSAGE
                        else -> error("Unknown event")
                    })
                    val event = args["event"] as? JsonObject
                    if (event?.string("chatId") != null) add(ToolPkgFeatures.SESSION)
                    if (kind == "ChatViewHook" && event?.string("workspacePath") != null) add("resource.read")
                }
                else -> error("Unknown operation")
            }
            else -> error("Undeclared entry")
        }
    }

    suspend fun runBackground(identity: ToolPkgIdentity) = withContext(Dispatchers.IO) {
        coroutineScope {
            check(coroutineContext[ToolPkgBackgroundSession]?.identity == identity)
            val plugin = requireNotNull(manager.loadVerifiedPlugin(identity.id)) { "Package verification failed" }
            require(plugin.contentIdentity == identity.signature && plugin.manifest.hasToolPkgMain())
            val watch = launch {
                while (true) {
                    check(enabled() && currentPackage(identity.id, identity.signature)) { "Plugin disabled or changed" }
                    checkBackgroundGrant(plugin)
                    check(PluginServiceHostService.hasVisibleToolPkgNotification(context)) { "Background notification disabled" }
                    delay(250)
                }
            }
            try {
                checkBackgroundGrant(plugin)
                val result = execute(
                    plugin.manifest, plugin.entryCode, ToolPkgBundle.HOST_FUNCTION, """[{"op":"background"}]""",
                    PluginExecutionBudget.LONG_TASK_TIMEOUT_MS,
                )
                check(result is SkillEngineResult.Success) { "ToolPkg background invocation failed" }
            } finally {
                watch.cancel()
            }
        }
    }

    private fun checkBackgroundGrant(plugin: PluginManager.VerifiedPlugin) {
        val capability = PluginCapabilityGateway.RUNTIME_SERVICE
        val grant = ledger.permissionView(plugin.id).grants[capability]
        val installed = requireNotNull(manager.findPlugin(plugin.id)) { "Plugin was removed" }
        check(capability in plugin.capabilities && grant?.allowed == true &&
            grant.decidedBy == PluginCapabilityGrant.DECIDED_BY_USER &&
            installed.contentSha256 == plugin.contentIdentity && grant.decidedAt >= installed.installedAt &&
            capability in ledger.grantedCapabilities(plugin.id, plugin.capabilities)
        ) { "Grant background execution to this plugin version in its permissions" }
    }

    private inner class Invocation(
        private val scope: CoroutineScope,
        val plugin: PluginManager.VerifiedPlugin,
        val permissions: Set<String>,
        val catalog: Boolean,
        val uiEvent: Boolean,
        private val screenMeasurement: Boolean,
        private val webEvent: Boolean,
        private val viewSession: String?,
        private val runtime: String,
        val readOnly: Boolean,
        private val chatTool: Boolean,
        private val inputLease: ToolPkgInputLease?,
        private val source: PluginSessionContext?,
        private val interactiveChat: Boolean,
        function: String?,
        private val promptLease: ToolPkgPromptLease?,
        private val estimating: Boolean,
        private val event: Boolean,
        private val processing: Boolean,
        private val processingExecution: String?,
        private val timeoutMs: Long,
    ) {
        private val callId = UUID.randomUUID().toString()
        private val id = plugin.id
        private val identity = ToolPkgIdentity(id, plugin.contentIdentity)
        private var bluetoothUsed: ToolPkgBluetoothSource? = null
        private val files = ToolPkgFiles(manager.toolPkgPrivateDir(id))
        private val bundle = ToolPkgBundle.decode(plugin.extraFiles)
        private val originalDumpEntry by lazy { ToolPkgPromptDump.matchesEntry(plugin.toolPkgArchive, plugin.entryCode) }
        private val mainContextKey = "toolpkg_main:${bundle.packageId}"
        private val runtimeKey = if (runtime == "main") mainContextKey else "toolpkg_${runtime}:$callId"
        private val version = manager.revisionFlow.value
        private val permissionsAtStart = ledger.permissions.value
        private val invokedFunctions = ConcurrentHashMap.newKeySet<String>().apply { function?.let(::add) }
        private var claimed = false
        private var subtaskLease: ToolPkgSubagentLease? = null
        private val privateRoutes = mutableMapOf<String, PluginModelBridge.PrivateRoute>()
        private var delegatedTools: ToolPkgSubagentTools? = null
        private var toolAccessClaimed = false
        private var subtaskStarts = 0
        private var sessionClaimedAt = permissionsAtStart.takeIf { inputLease?.includeSession == true }
        private var settingsApprovals = 0
        private val transfers = ToolPkgTransfers(scope)
        private val images = ToolPkgImages()
        private var hasRegisteredImages = false
        private val sockets = mutableMapOf<String, SocketLease>()
        private val providerProgress = mutableListOf<JsonElement>()
        private var providerProgressChars = 0

        fun withProviderProgress(result: SkillEngineResult): SkillEngineResult {
            if (providerProgress.isEmpty() || result !is SkillEngineResult.Success) return result
            val value = AppJson.parseToJsonElement(result.valueJson) as? JsonObject ?: return result
            val intermediate = (value["intermediate"] as? JsonArray).orEmpty()
            return result.copy(valueJson = JsonObject(value + ("intermediate" to JsonArray(providerProgress + intermediate))).toString())
        }

        suspend fun close() {
            images.close()
            chatCall?.close()
            transfers.close()
            sockets.keys.toList().forEach(::disposeSocket)
            val terminal = coroutineContext[ToolPkgTerminalOrigin]
            if (terminal != null) {
                withContext(NonCancellable + Dispatchers.Main.immediate) { terminal.page.endInvocation(callId) }
            }
        }

        fun cancelBluetooth() = bluetoothUsed?.cancelAction()

        fun endNativeObservation(target: ToolPkgNativeTarget) {
            target.end(callId)
        }

        private suspend fun nativeUi(params: JsonObject): JsonObject = withContext(Dispatchers.Main.immediate) {
            require(uiEvent) { "Use a control on the selected plugin test page" }
            val target = requireNotNull(coroutineContext[ToolPkgNativeTarget.Origin]?.target) {
                "Select the plugin test page before requesting UI access"
            }
            require(target.identity == identity) { "UI target belongs to a different package" }
            val automation = settings.readScreenAutomationAuthorization()
            val approval = suspend {
                checkActive()
                val grant = ledger.permissionView(id).grants["host.tool.invoke"]
                check("host.tool.invoke" in plugin.capabilities && grant?.allowed == true &&
                    grant.decidedBy == PluginCapabilityGrant.DECIDED_BY_USER &&
                    "host.tool.invoke" in ledger.grantedCapabilities(id, plugin.capabilities) &&
                    ledger.permissions.value == permissionsAtStart) { "Explicit plugin tool permission is required" }
                check(automation.enabled && settings.readScreenAutomationAuthorization() == automation && target.current()) {
                    "The test page closed or screen automation was revoked"
                }
            }
            withLease(approval) {
                target.perform(callId, params) {
                    val verified = withContext(Dispatchers.IO) { manager.loadVerifiedPlugin(id) }
                    check(verified?.contentIdentity == plugin.contentIdentity) { "UI package verification failed" }
                    approval()
                }
            }
        }

        private fun disposeSocket(id: String) {
            val lease = sockets.remove(id) ?: return
            lease.watcher.cancel()
            lease.socket.dispose()
        }
        private var chatCall: ToolPkgChatBridge.Invocation? = null

        private suspend fun chatAction(args: JsonObject): JsonObject {
            val op = args.string("op")
            val capability = ToolPkgChatBridge.permission(op)
            require(!readOnly || capability == "chat.read") { "Only reads are available during this hook" }
            val call = chatCall ?: checkNotNull(chat) { "Chat host unavailable" }.Invocation(
                scope, ToolPkgChatBridge.Owner(id, plugin.contentIdentity, plugin.manifest.name, permissionsAtStart),
                source, interactiveChat && !readOnly,
                checkPackage = {
                    checkActive()
                    check(ledger.permissions.value == permissionsAtStart) { "Plugin permissions changed during the chat request" }
                },
                verifyPackage = {
                    withContext(Dispatchers.IO) {
                        check(manager.loadVerifiedPlugin(id)?.contentIdentity == plugin.contentIdentity) { "Package verification failed" }
                    }
                },
            ).also { chatCall = it }
            if (op != "next" && op != "cancel") claim(ToolPkgFeatures.SESSION, capability)
            return call.handle(args)
        }
        private var requestedPlayback = false

        suspend fun abortPlayback() {
            if (requestedPlayback) mediaPlayback.abort(callId)
        }

        fun begin() {
            when {
                estimating -> check(grantedCapabilities().containsAll(permissions)) { "Estimate permission no longer available" }
                inputLease == null -> check(ledger.claimToolPkg(id, plugin.capabilities, permissions)) { "Permission no longer available" }
                else -> check(inputLease.matches(id, plugin.contentIdentity, ledger.permissions.value)) { "Message hook permission revoked" }
            }
            claimed = true
        }

        private fun claim(vararg names: String) {
            val required = names.toSet() - permissions
            val allowed = if (estimating) grantedCapabilities().containsAll(required)
            else ledger.claimToolPkg(id, plugin.capabilities, required)
            check(allowed) { "Missing permission: ${required.joinToString()}" }
        }

        private fun grantedCapabilities(): Set<String> =
            if (estimating) ledger.estimateCapabilities(id, plugin.capabilities)
            else ledger.grantedCapabilities(id, plugin.capabilities)

        private fun networkGrants(grants: Set<String>): Set<String> = buildSet {
            add("network")
            if (PluginCapabilityGateway.NETWORK_LOCAL in grants) add(PluginCapabilityGateway.NETWORK_LOCAL)
        }

        private suspend fun checkLease(generation: Int) {
            checkActive()
            check(generation == ledger.permissions.value) { "Plugin capability changed during the operation" }
        }

        private suspend fun acquire(required: Set<String>): suspend () -> Unit {
            val generation = ledger.permissions.value
            val origin = coroutineContext[PluginSessionContext]?.execution
            claim(*required.toTypedArray())
            return {
                check(origin?.mayExecute?.invoke() != false) { "Session closed" }
                checkLease(generation)
            }
        }

        private suspend fun imageAction(params: JsonObject): JsonObject {
            val op = params.string("op")
            val registration = op == "registerBase64" || op == "registerPath"
            val nativeImage = registration || op == "openRegistered"
            if (nativeImage) {
                require(chatTool && runtime == "sandbox" && !readOnly) { "Image links require an active package tool invocation" }
            }
            val callContext = coroutineContext
            // Session validation may suspend. Keep it outside the decoder's synchronous callbacks.
            checkActive()
            val active: () -> Unit = {
                callContext.ensureActive()
                check(currentPackage(id, plugin.contentIdentity)) {
                    "Package image invocation ended"
                }
                if (nativeImage || hasRegisteredImages) {
                    // A registered image can be copied into another bitmap through crop or composite.
                    check(ledger.permissions.value == permissionsAtStart) { "Package image authorization changed" }
                }
                subtaskLease?.checkFast()
            }
            val result = if (op == "registerPath") {
                manager.withToolPkgFiles(id) {
                    checkActive()
                    active()
                    claim("resource.read")
                    images.run(params, active) { path -> files.readImageInput(path, active) }
                }
            } else {
                images.run(params, active)
            }
            if (registration) hasRegisteredImages = true
            checkActive()
            active()
            return result
        }

        private suspend fun visitOwner(): ToolPkgVisits.Owner {
            val visitContext = coroutineContext[PluginSessionContext]
            val origin = visitContext?.execution
            val source = when {
                viewSession != null -> "view:$viewSession"
                origin != null -> {
                    check(origin.sessionId == visitContext.sessionId && origin.mayExecute?.invoke() != false &&
                        settings.currentSpaceIdFlow.first() == origin.spaceId && chatBridge.isOriginCurrent(origin)
                    ) { "Plugin tool source changed" }
                    "chat:${origin.spaceId}:${origin.sessionId}:${origin.assistantId.orEmpty()}"
                }
                else -> "call:$callId"
            }
            return ToolPkgVisits.Owner(id, plugin.contentIdentity, source, manager.revisionFlow.value, ledger.permissions.value)
        }

        private suspend fun <T> privateFileAccess(lease: suspend () -> Unit, block: (() -> Unit) -> T): T =
            manager.withToolPkgFiles(id) {
                lease()
                val call = coroutineContext
                val generation = ledger.permissions.value
                block {
                    call.ensureActive()
                    check(currentPackage(id, plugin.contentIdentity) && ledger.permissions.value == generation) {
                        "Package or permission changed during file transfer"
                    }
                }
            }

        private suspend fun privateStorage(params: JsonObject): HandleResult {
            val op = requireNotNull(params.string("op"))
            val expected = when (op) {
                "get", "remove" -> setOf("op", "key")
                "set" -> setOf("op", "key", "value")
                "key" -> setOf("op", "index")
                "clear", "length", "keys" -> setOf("op")
                else -> error("Unknown package storage action")
            }
            require(params.keys == expected) { "Invalid package storage parameters" }
            require((expected - setOf("op", "index")).all { (params[it] as? JsonPrimitive)?.isString == true }) {
                "Package storage keys and values must be strings"
            }
            val generation = ledger.permissions.value
            val lease = acquire(setOf("storage"))
            return withContext(Dispatchers.IO) {
                privateFileAccess(lease) { checkActive ->
                    // Serialize the write with permission changes and the signed package install lock.
                    synchronized(ledger) {
                        checkActive()
                        check(ledger.permissions.value == generation) { "Package storage permission changed" }
                        val store = ToolPkgStorage.fileFor(context.filesDir, id, plugin.publisherKeyFingerprint)
                        SkillBridge.toolPkgStorage(store, op, params)
                    }
                }
            }
        }

        private fun interactiveFileAction(): String {
            require(uiEvent && PluginCapabilityGateway.UI_INTERACTIVE in permissions && toolPkgUnlocked(context)) {
                "Use this file action from an unlocked plugin page"
            }
            val source = requireNotNull(viewSession) { "Open the package page to perform this action" }
            check(handoff.isForeground(identity, source)) { "Return to the package page" }
            return source
        }

        private suspend fun visit(args: JsonObject, grants: Set<String>): JsonObject {
            val required = networkGrants(grants)
            val lease = acquire(required)
            return withLease(lease) {
                val owner = visitOwner()
                val target = visits.resolve(owner, args, download = false)
                val request = visits.request(target, args)
                val response = ToolPkgHttp.from(request, PluginCapabilityGateway.NETWORK_LOCAL in required, lease).exchange(request)
                visits.parse(owner, response, args)
            }
        }

        private suspend fun download(args: JsonObject, grants: Set<String>, existingLease: (suspend () -> Unit)? = null): JsonObject {
            val required = networkGrants(grants) + "resource.write"
            val lease = existingLease ?: acquire(required)
            val target = visits.resolve(visitOwner(), args, download = true)
            val destination = requireNotNull(args.string("destination"))
            val request = JsonObject(args + ("url" to JsonPrimitive(target)))
            privateFileAccess(lease) { files.validateTransferDestination(destination) }
            return withLease(lease) {
                ToolPkgFileTransfers.download(context.cacheDir, ToolPkgHttp.from(request,
                    PluginCapabilityGateway.NETWORK_LOCAL in required, lease), request, destination) { stage ->
                    privateFileAccess(lease) { active ->
                        stage.inputStream().use { files.importTransfer(destination, it, ToolPkgFiles.MAX_TRANSFER_BYTES, active) }
                    }
                }
            }
        }

        private suspend fun upload(args: JsonObject, grants: Set<String>, existingLease: (suspend () -> Unit)? = null): JsonObject {
            val source = interactiveFileAction()
            val required = networkGrants(grants) + "resource.read"
            val lease = existingLease ?: acquire(required)
            return withLease(lease) {
                val paths = ToolPkgFileTransfers.pathsForUpload(args)
                val target = ToolPkgFileTransfers.uploadTarget(args)
                val payload = privateFileAccess(lease) { ToolPkgFileTransfers.multipart(args, files, it) }
                check(handoff.ask(identity, source, ToolPkgHandoff.Action.Upload(target, paths), lease)) { "Upload cancelled" }
                withLease({
                    lease()
                    check(toolPkgUnlocked(context) && handoff.isForeground(identity, source)) { "Upload left the unlocked package page" }
                }) {
                    ToolPkgHttp.from(payload, PluginCapabilityGateway.NETWORK_LOCAL in required).exchange(payload)
                }
            }
        }

        private suspend fun openFile(args: JsonObject): JsonObject {
            val source = interactiveFileAction()
            require(args.string("environment") in setOf(null, "android")) { "Only the package's Android storage is available" }
            val path = requireNotNull(args.string("path"))
            val lease = acquire(setOf("resource.read"))
            val generation = ledger.permissions.value
            val origin = coroutineContext[PluginSessionContext]?.execution
            return withLease(lease) {
                handoff.open(identity, source, path, args.bool("share"), args.string("title"), lease, {
                    enabled() && currentPackage(id, plugin.contentIdentity) && ledger.permissions.value == generation &&
                        handoff.isAttached(identity, source) && origin?.mayExecute?.invoke() != false
                }) { target ->
                    privateFileAccess(lease) { files.copyForHandoff(path, target, it) }
                }
            }
        }

        private suspend fun browse(args: JsonObject): JsonObject {
            interactiveFileAction()
            requireNotNull(viewSession) { "Open the package page to use its browser" }
            val lease = acquire(setOf("network", PluginCapabilityGateway.UI_INTERACTIVE))
            val owner = visitOwner()
            suspend fun verify() {
                coroutineContext.ensureActive()
                if (!browserPreviewValid(owner)) {
                    browser.close(owner)
                    error("Package browser permission is unavailable")
                }
                lease()
            }
            return withLease(::verify) {
                val op = args.string("op")
                val page = if (op == "start" || op == "navigate") {
                    require(args["headers"] == null && args["user_agent"] == null) { "Offline pages have no request headers" }
                    val url = args.string("url")
                    if (url == null) {
                        require(op == "start" && !args.containsKey("url")) { "A package page URL is required" }
                        null
                    } else {
                        val asset = browser.asset(url, bundle)
                        val bytes = privateFileAccess(::verify) { active ->
                            if (asset.source == null) {
                                ToolPkgBundle.readBytes(plugin.extraFiles, asset)
                            } else {
                                val archive = requireNotNull(plugin.toolPkgArchive) { "Package archive is unavailable" }
                                require(ToolPkgBinaryArchive.digest(archive, checkActive = active) == bundle.archiveSha256) {
                                    "ToolPkg archive integrity check failed"
                                }
                                ZipFile(archive).use { ToolPkgBinaryArchive(it).read(asset.source, ToolPkgBrowser.MAX_ASSET_BYTES) }
                            }.also { active() }
                        }
                        require(bytes.size <= ToolPkgBrowser.MAX_ASSET_BYTES) { "Package page is too large" }
                        browser.navigatePage(url, bytes.decodeToString(throwOnInvalidSequence = true))
                    }
                } else null
                browser.execute(owner, args, page, ::verify)
            }
        }

        private suspend fun <T> withLease(check: suspend () -> Unit, body: suspend () -> T): T = coroutineScope {
            check()
            val watch = launch {
                while (true) {
                    delay(ToolPkgTransfers.POLL_MS)
                    check()
                }
            }
            try {
                body().also { check() }
            } finally {
                watch.cancel()
            }
        }

        suspend fun <T> runWithAuthorityWatch(body: suspend () -> T): T =
            if (promptLease == null && inputLease == null && !event && coroutineContext[ToolPkgUiGuard] == null) body()
            else withLease({ checkActive() }, body)

        private suspend fun openSocket(params: JsonObject, grants: Set<String>): JsonObject {
            check(sockets.size < 2) { "Too many open WebSocket connections" }
            val required = networkGrants(grants)
            val generation = ledger.permissions.value
            val socket = ToolPkgSocket()
            val local = PluginCapabilityGateway.NETWORK_LOCAL in required
            try {
                withLease(acquire(required)) {
                    ToolPkgHttp.from(params, local).openWebSocket(params, local, socket, socket::attach)
                }
            } catch (error: Exception) {
                socket.dispose()
                throw error
            }
            val watcher = scope.launch {
                try {
                    while (true) {
                        delay(ToolPkgTransfers.POLL_MS)
                        checkLease(generation)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    socket.revoke(error.message ?: "WebSocket authorization ended")
                } finally {
                    socket.stopConnection()
                }
            }
            sockets[socket.id] = SocketLease(socket, watcher, generation)
            return buildJsonObject { put("id", socket.id) }
        }

        private suspend fun socketAction(action: String, params: JsonObject): JsonObject {
            val socketId = requireNotNull(params.string("id"))
            val lease = requireNotNull(sockets[socketId]) { "Unknown WebSocket" }
            if (action == "toolpkg_socket_dispose") {
                disposeSocket(socketId)
                return ok()
            }
            return try {
                checkLease(lease.generation)
                val response = when (action) {
                    "toolpkg_socket_next" -> lease.socket.next()
                    "toolpkg_socket_send" -> buildJsonObject { put("ok", lease.socket.send(params)) }
                    "toolpkg_socket_close" -> buildJsonObject {
                        put("ok", lease.socket.close(params.int("code") ?: 1000, params.string("reason").orEmpty()))
                    }
                    else -> error("Unknown WebSocket action")
                }
                checkLease(lease.generation)
                if (response.string("type") in setOf("close", "closed")) disposeSocket(socketId)
                response
            } catch (error: Exception) {
                disposeSocket(socketId)
                throw error
            }
        }

        private suspend fun deviceAccess(source: PluginSessionContext?): ToolPkgDeviceAccess {
            val bound = requireNotNull(source) { "Run this device action from a foreground chat tool call" }
            val origin = requireNotNull(bound.execution) { "Device action has no source execution" }
            require(origin.allowsNativeNavigation && !origin.isSubagentContext &&
                origin.delegationOrigin?.surface == io.zer0.muse.tools.DelegationOrigin.Surface.CHAT &&
                origin.delegationOrigin.sessionId == bound.sessionId &&
                origin.sessionId == bound.sessionId && bound.sessionId.isNotBlank() &&
                bound.sessionId != PluginChatBridge.SESSION_PLACEHOLDER
            ) { "Device action requires a foreground chat origin" }
            val access = ToolPkgDeviceAccess(
                ToolPkgDeviceOwner(id, plugin.contentIdentity, bound.sessionId, origin.spaceId, origin.assistantId),
                ToolPkgDeviceAccess.foreground(),
                invocationId = callId,
                running = { origin.mayExecute?.invoke() != false },
            ) {
                enabled() && currentPackage(id, plugin.contentIdentity) && ledger.permissions.value == permissionsAtStart &&
                    manager.revisionFlow.value == version && settings.currentSpaceIdFlow.first() == origin.spaceId &&
                    chatBridge.isOriginCurrent(origin)
            }
            access.recheck()
            return access
        }

        suspend fun checkActive(verifyStoredSettings: Boolean = true): Set<String> {
            coroutineContext.ensureActive()
            coroutineContext[ToolPkgProviderInvocation]?.validate?.invoke()
            coroutineContext[ToolPkgUiGuard]?.let { guard ->
                coroutineContext[PluginSessionContext].uiSource()?.let { source ->
                    check(chatBridge.isUiSourceCurrent(source)) { "The source chat is unavailable" }
                }
                guard.verify()
            }
            subtaskLease?.check()
            check((!verifyStoredSettings || enabled()) && currentPackage(id, plugin.contentIdentity) &&
                (manager.revisionFlow.value == version || manager.loadVerifiedPlugin(id)?.let { live ->
                    live.contentIdentity == plugin.contentIdentity &&
                        invokedFunctions.all { function -> live.tools.any { it.functionName == function } }
                } == true)
            ) { "Plugin disabled, changed or missing dependency" }
            val source = coroutineContext[PluginSessionContext]
            check(source?.execution?.mayExecute?.invoke() != false) { "Session closed" }
            if (event && source != null) {
                check(promptSourceCurrent(source)) { "Event source changed" }
            }
            if (processing && source?.execution != null) {
                check(source.execution.toolPkgSourceCurrent?.invoke() == true && chatBridge.isOriginCurrent(source.execution) &&
                    settings.currentSpaceIdFlow.first() == source.execution.spaceId
                ) { "Message processing source changed" }
            }
            if (promptLease != null) {
                check(promptLease.id == id && promptLease.identity == plugin.contentIdentity &&
                    ledger.permissions.value == promptLease.generation &&
                    coroutineContext[PluginSessionContext] === promptLease.source && promptSourceCurrent(promptLease.source)
                ) { "Prompt source or permission changed" }
            }
            val grants = grantedCapabilities()
            if (inputLease != null) {
                check(inputLease.matches(id, plugin.contentIdentity, ledger.permissions.value)) { "Message hook permission revoked" }
            } else if (!claimed || ledger.permissions.value != permissionsAtStart) {
                permissions.forEach { check(it in grants) { "$it required" } }
            }
            return if (claimed) grants + permissions else grants
        }

        private suspend fun privateModelLease(session: PluginSessionContext?): ToolPkgSubagentLease {
            subtaskLease?.let { it.check(); return it }
            val source = requireNotNull(session?.execution) { "A live source chat is required" }
            require(session.sessionId == source.sessionId && session.sessionId != PluginChatBridge.SESSION_PLACEHOLDER)
            require(runtime == "sandbox" || processingExecution != null && inputLease != null)
            require(coroutineContext[PluginToolCallMarker] == null && !source.isSubagentContext)
            val sourceCurrent = requireNotNull(source.toolPkgSourceCurrent) { "The source chat has no active generation" }
            val generation = ledger.permissions.value
            val lease = ToolPkgSubagentLease(
                timeoutMs,
                isCurrent = {
                    enabled() && source.mayExecute?.invoke() != false &&
                        settings.currentSpaceIdFlow.first() == source.spaceId && chatBridge.isOriginCurrent(source)
                },
                isFastCurrent = {
                    currentPackage(id, plugin.contentIdentity) && ledger.permissions.value == generation && sourceCurrent()
                },
            )
            lease.check()
            if (sessionClaimedAt == generation) {
                claim("host.model.call")
            } else {
                claim("host.model.call", ToolPkgFeatures.SESSION)
                sessionClaimedAt = generation
            }
            lease.check()
            subtaskLease = lease
            return lease
        }

        private suspend fun privateModelRoute(function: String, source: PluginSessionContext?) =
            privateRoutes.getOrPut(function) { modelBridge.privateRoute(function, source?.execution?.toolPkgSourceModel) }

        private suspend fun startSubtask(params: JsonObject, session: PluginSessionContext?, grants: Set<String>): JsonObject {
            require(params["workspacePath"] in setOf(null, JsonNull) && !params.bool("enableMemoryAutoUpdate")) {
                "Subtasks use a private tool scope without workspace or memory writes"
            }
            require(params.string("chatId")?.let { it == session?.sessionId } != false)
            require(params.string("roleCardId")?.let { it == session?.assistantId } != false)
            val lease = privateModelLease(session)
            check(++subtaskStarts <= MAX_SUBTASK_STARTS) { "Too many subtasks for this invocation" }
            val source = requireNotNull(session?.execution)
            val runTools = params.bool("subTask") && (toolAccessClaimed || "host.tool.invoke" in grants)
            if (runTools && !toolAccessClaimed) {
                claim("host.tool.invoke")
                toolAccessClaimed = true
                delegatedTools = toolRegistry?.let { ToolPkgSubagentTools(it, toolBridge, id, source, lease::check) }
            }
            val model = privateModelRoute(params.string("functionType") ?: "CHAT", session)
            val tools = delegatedTools.takeIf { runTools }
            val limiter = delegationLimiter
            val runner = ToolPkgSubagent(
                snapshot = model.snapshot,
                route = { turns, definitions, budget, onDelta ->
                    lease.check()
                    val result = modelBridge.streamPrivate(model, turns, definitions, budget, onDelta)
                    limiter?.accountTokens(result.usage?.total ?: 0)
                    result
                },
                tools = tools?.definitions.orEmpty(),
                runTool = { name, call, args ->
                    requireNotNull(tools).run(name, call, args)
                },
                checkActive = lease::check,
            )
            // 子任务归入实际用户轮次 / 运行标识的请求预算；外层已有槽位时不重复占槽。
            return if (limiter == null) {
                transfers.start(lease::check) { event ->
                    lease.supervise { runner.execute(params, event) }
                }
            } else {
                val rootId = requestBudgetRootId(requireNotNull(session))
                transfers.start(lease::check) { event ->
                    lease.supervise {
                        limiter.withRequest(rootId) {
                            limiter.runMember { runner.execute(params, event) }
                        }
                    }
                }
            }
        }

        private fun requestBudgetRootId(session: PluginSessionContext): String {
            val execution = requireNotNull(session.execution) { "Subtask requires a live source execution" }
            val scope = session.sessionId.takeIf { it.isNotBlank() && it != PluginChatBridge.SESSION_PLACEHOLDER }
            val turn = execution.requestUserMessageId?.trim()?.takeIf { it.isNotEmpty() }
                ?: execution.messageId?.trim()?.takeIf { it.isNotEmpty() }
                ?: processingExecution?.trim()?.takeIf { it.isNotEmpty() }
                ?: execution.taskId?.trim()?.takeIf { it.isNotEmpty() }
            val key = when {
                scope != null && turn != null -> "$scope:$turn"
                turn != null -> turn
                scope != null -> scope
                else -> callId
            }
            return "toolpkg:$key"
        }

        suspend fun bridge(raw: String): HandleResult {
            var action = "toolpkg"
            val provider = coroutineContext[ToolPkgProviderInvocation]
            var bluetoothRejected = false
            val response = try {
                val grants = checkActive()
                val obj = requireNotNull(AppJson.parseToJsonElement(raw) as? JsonObject)
                action = requireNotNull(obj.string("action"))
                val rawParams = obj["params"] as? JsonObject ?: JsonObject(emptyMap())
                val params = provider?.restrict(action, rawParams) ?: rawParams
                val measurement = action == "toolpkg_measure_text" && screenMeasurement
                require(!catalog || action in setOf("toolpkg_context", "toolpkg_subpackage") || measurement) { "Catalogs cannot perform actions" }
                require(!webEvent || action == "toolpkg_context" || measurement || action == "toolpkg_files" &&
                    params.string("op") in setOf("read", "readBinary")) { "Web events may only update page state and read package resources" }
                require(chatCall?.streaming() != true || action in setOf("toolpkg_chat", "toolpkg_context", "toolpkg_progress")) {
                    "Finish the chat stream before starting another action"
                }
                require(!readOnly || action in setOf("toolpkg_context", "toolpkg_files", "chat_read", "toolpkg_chat", "storage_get", "toolpkg_subpackage") ||
                    action == "toolpkg_storage" && params.string("op") == "get") {
                    "Only reads are available during this hook"
                }
                if (promptLease != null || estimating) {
                    require(action != "chat_read" && (action != "toolpkg_chat" || params.string("op") in setOf("current", "card"))) {
                        "Only source metadata is available during a prompt hook"
                    }
                }
                val session = coroutineContext[PluginSessionContext]
                val data = when (action) {
                    "toolpkg_storage" -> privateStorage(params).let { storage ->
                        when (storage) {
                            is HandleResult.Output -> AppJson.parseToJsonElement(storage.json)
                            is HandleResult.Failure -> error(storage.message)
                            HandleResult.NotBridge -> error("Missing package storage response")
                        }
                    }
                    "toolpkg_subpackage" -> {
                        val index = requireNotNull(params.int("index"))
                        val function = requireNotNull(plugin.manifest.tools.getOrNull(index)?.functionName)
                        check(plugin.tools.any { it.functionName == function }) { "ToolPkg subpackage is disabled" }
                        invokedFunctions.add(function)
                        checkActive()
                        ok()
                    }
                    "toolpkg_measure_text" -> {
                        require(measurement) { "Measure text from a plugin page" }
                        ToolPkgTextMeasure.measure(context, params)
                    }
                    "toolpkg_settings_read", "toolpkg_settings_write", "toolpkg_settings_test" ->
                        callSoftwareSettings(action, params, session)
                    "toolpkg_native_ui" -> nativeUi(params)
                    "toolpkg_public_app" -> ToolPkgNative.publicHostApp(
                        context.packageName, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE,
                    )
                    "toolpkg_context" -> buildJsonObject {
                        put("language", context.resources.primaryLocale().toLanguageTag())
                        put("callId", callId)
                        put("runtime", runtime)
                        put("runtimeKey", runtimeKey)
                        put("background", coroutineContext[ToolPkgBackgroundSession] != null)
                        if (processingExecution != null && !readOnly && inputLease != null) put("processingExecution", processingExecution)
                        put("state", JsonObject(emptyMap()))
                        val generation = ledger.permissions.value
                        val sessionClaimed = sessionClaimedAt == generation
                        if (provider == null && !catalog && (sessionClaimed || ToolPkgFeatures.SESSION in grants) && session != null) {
                            if (!sessionClaimed) {
                                claim(ToolPkgFeatures.SESSION)
                                sessionClaimedAt = generation
                            }
                            check(ledger.permissions.value == generation) { "Source session permission changed" }
                            session.sessionId.takeUnless { it.isBlank() || it == PluginChatBridge.SESSION_PLACEHOLDER }
                                ?.let { put("chatId", it) }
                            put("toolSessionId", session.execution?.taskId ?: callId)
                            session.assistantId?.let { put("callerCardId", it) }
                        }
                    }
                    "toolpkg_progress" -> {
                        val stream = coroutineContext[ToolPkgStreamContext]
                        val listener = session?.onProgress ?: session?.execution?.onProgress
                        if (stream != null || listener == null && ToolPkgFeatures.PROVIDER in permissions) {
                            val value = params["value"] ?: JsonPrimitive(requireNotNull(params.string("text")))
                            val chars = value.toString().length
                            require(chars <= MAX_PROVIDER_PROGRESS_CHARS) { "Stream chunk too large" }
                            if (stream != null) {
                                stream.emit(value)
                            } else {
                                require(chars <= MAX_PROVIDER_PROGRESS_CHARS - providerProgressChars) {
                                    "Provider progress exceeded output limit"
                                }
                                providerProgressChars += chars
                                providerProgress.add(value)
                            }
                        } else {
                            requireNotNull(listener) { "No progress listener" }.invoke(requireNotNull(params.string("text")).take(1024))
                        }
                        ok()
                    }
                    "toolpkg_config" -> {
                        manager.setToolPkgEnvironment(plugin, requireNotNull(params["values"] as? JsonObject)) {
                            checkActive()
                            claim("config.write")
                        }
                        ok()
                    }
                    "toolpkg_workflows" -> {
                        manager.toolPkgWorkflows(plugin, params) {
                            checkActive()
                            claim("storage")
                        }
                    }
                    "toolpkg_pick" -> {
                        val source = interactiveFileAction()
                        val lease = acquire(setOf("resource.read", "resource.write"))
                        withLease(lease) {
                            picker.choose(plugin, source, params, lease, { path, input ->
                                privateFileAccess(lease) { active ->
                                    files.importTransfer(path, input, ToolPkgFiles.LIMIT.toLong()) {
                                        active()
                                        check(toolPkgUnlocked(context)) { "Device locked during file import" }
                                    }
                                }
                            }, { path -> manager.withToolPkgFiles(id) { files.discardSelection(path) } })
                        }
                    }
                    "toolpkg_open_file" -> openFile(params)
                    "toolpkg_visit" -> visit(params, grants)
                    "toolpkg_download" -> download(params, grants)
                    "toolpkg_upload" -> upload(params, grants)
                    "toolpkg_browser" -> browse(params)
                    "toolpkg_download_start" -> {
                        val lease = acquire(networkGrants(grants) + "resource.write")
                        transfers.start(lease) { download(params, grants, lease) }
                    }
                    "toolpkg_upload_start" -> {
                        interactiveFileAction()
                        val lease = acquire(networkGrants(grants) + "resource.read")
                        transfers.start(lease) { upload(params, grants, lease) }
                    }
                    ToolPkgBluetoothBridge.ACTION -> {
                        val source = coroutineContext[ToolPkgBluetoothSource.Action]?.source?.takeIf {
                            runtime == "ui" && uiEvent && session == null && it.owner == identity &&
                                PluginCapabilityGateway.UI_INTERACTIVE in permissions
                        }
                        val receipt = if (source != null && ToolPkgBluetoothBridge.CAPABILITY !in plugin.capabilities) {
                            ToolPkgBluetoothBridge.failure(ToolPkgBluetoothProblem.REVOKED)
                        } else {
                            bluetoothUsed = source
                            ToolPkgBluetoothBridge.dispatch(source, params)
                        }
                        bluetoothRejected = (receipt as? JsonObject)?.get("ok") == JsonPrimitive(false)
                        receipt
                    }
                    "toolpkg_files" -> {
                        val required = ToolPkgFiles.permissions(params)
                        val workspace = ToolPkgChatWorkspace.requested(params)
                        val writing = "resource.write" in required
                        action = if (writing) "toolpkg_files_write" else "toolpkg_files_read"
                        val livePermissions = promptLease?.generation ?: ledger.permissions.value
                        manager.withToolPkgFiles(id) {
                            val current = checkActive()
                            // Send diagnostics require a deliberate grant because the payload contains chat text.
                            if (readOnly && writing) {
                                val consent = ledger.permissionView(id).grants["resource.write"]
                                require(!workspace && !estimating && promptLease?.permissions?.contains(ToolPkgFeatures.PROMPT) == true &&
                                    consent?.allowed == true && consent.decidedBy == PluginCapabilityGrant.DECIDED_BY_USER &&
                                    ToolPkgPromptDump.permits(bundle, plugin.manifest.version, params) && originalDumpEntry
                                ) { "Only reads are available during this hook without explicit diagnostic permission" }
                            }
                            val callContext = coroutineContext
                            val guard = {
                                callContext.ensureActive()
                                subtaskLease?.checkFast()
                                check(currentPackage(id, plugin.contentIdentity) && ledger.permissions.value == livePermissions) {
                                    "Package or permission changed during file operation"
                                }
                            }
                            guard()
                            claim(*(if (workspace) required + ToolPkgFeatures.SESSION else required).toTypedArray())
                            // The file lock is synchronous. Check the suspending owner on each side of the operation.
                            check(session?.execution?.mayExecute?.invoke() != false) { "Session closed" }
                            val result = if (workspace) {
                                val origin = requireNotNull(session) { "Open the source chat to use its workspace" }
                                check(promptSourceCurrent(origin)) { "The source chat is unavailable" }
                                ToolPkgChatWorkspace.operate(
                                    manager.toolPkgPrivateDir(id), id, origin.sessionId, params, current, !readOnly, guard,
                                )
                            } else files.operate(params, current, !readOnly, guard)
                            checkActive()
                            guard()
                            result
                        }
                    }
                    "toolpkg_resource" -> {
                        manager.withToolPkgFiles(id) {
                            checkActive()
                            val callContext = coroutineContext
                            val livePermissions = ledger.permissions.value
                            claim("resource.read", "resource.write")
                            files.resource(bundle, plugin.extraFiles, params, plugin.toolPkgArchive) {
                                callContext.ensureActive()
                                check(currentPackage(id, plugin.contentIdentity) && ledger.permissions.value == livePermissions) {
                                    "Package or permission changed during resource export"
                                }
                            }
                        }
                    }
                    "toolpkg_resource_info" -> manager.withToolPkgFiles(id) {
                        checkActive()
                        val callContext = coroutineContext
                        val livePermissions = ledger.permissions.value
                        claim("resource.read")
                        val result = ToolPkgResourceInfo.read(
                            bundle, plugin.extraFiles, plugin.toolPkgArchive, requireNotNull(params.string("key")),
                        ) {
                            callContext.ensureActive()
                            check(currentPackage(id, plugin.contentIdentity) && ledger.permissions.value == livePermissions) {
                                "Package or permission changed during resource inspection"
                            }
                        }
                        checkActive()
                        check(ledger.permissions.value == livePermissions) { "Permission changed during resource inspection" }
                        result
                    }
                    "toolpkg_data" -> {
                        val callContext = coroutineContext
                        val active = {
                            callContext.ensureActive()
                            check(currentPackage(id, plugin.contentIdentity)) { "Package changed during binary processing" }
                        }
                        val result = ToolPkgData.run(params, active)
                        checkActive()
                        result
                    }
                    "toolpkg_image" -> imageAction(params)
                    "toolpkg_wasm" -> {
                        manager.withToolPkgFiles(id) {
                            checkActive()
                            val callContext = coroutineContext
                            files.wasmBytes(bundle, plugin.toolPkgArchive, requireNotNull(params.string("key"))) {
                                callContext.ensureActive()
                                check(currentPackage(id, plugin.contentIdentity)) { "Package changed while reading WASM" }
                            }
                        }
                    }
                    "toolpkg_device" -> {
                        claim("device.info")
                        val status = androidx.core.content.ContextCompat.registerReceiver(
                            context,
                            null,
                            android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED),
                            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
                        )
                        buildJsonObject {
                            for (key in listOf("level", "scale", "status")) put(key,status?.getIntExtra(key,-1) ?: -1)
                        }
                    }
                    "toolpkg_http" -> {
                        val required = networkGrants(grants - if (provider == null) emptySet() else setOf(PluginCapabilityGateway.NETWORK_LOCAL))
                        val lease = acquire(required)
                        withLease(lease) {
                            ToolPkgHttp.from(params, PluginCapabilityGateway.NETWORK_LOCAL in required, lease).exchange(params)
                        }
                    }
                    "toolpkg_http_start" -> {
                        val required = networkGrants(grants - if (provider == null) emptySet() else setOf(PluginCapabilityGateway.NETWORK_LOCAL))
                        val lease = acquire(required)
                        transfers.start(lease) { event ->
                            withLease(lease) {
                                ToolPkgHttp.from(params, PluginCapabilityGateway.NETWORK_LOCAL in required, lease).exchange(params, event)
                            }
                        }
                    }
                    "toolpkg_transfer_next" -> transfers.next(requireNotNull(params.string("id")))
                    "toolpkg_transfer_cancel" -> buildJsonObject {
                        put("ok", transfers.cancel(requireNotNull(params.string("id"))))
                    }
                    "toolpkg_socket_open" -> openSocket(params, grants)
                    "toolpkg_socket_send", "toolpkg_socket_next", "toolpkg_socket_close", "toolpkg_socket_dispose" ->
                        socketAction(action, params)
                    "toolpkg_background" -> {
                        checkBackgroundGrant(plugin)
                        when (val op = params.string("op")) {
                            "start", "stop" -> {
                                check(uiEvent) { "Start or stop background execution from a plugin page action" }
                                if (op == "start") {
                                    check(ToolPkgFeatures.LIFECYCLE !in plugin.capabilities ||
                                        ToolPkgFeatures.LIFECYCLE in grants) { "Missing application lifecycle permission" }
                                }
                                PluginServiceHostService.requestToolPkg(context, identity, op == "start")
                            }
                            "status" -> Unit
                            else -> error("Unknown background action")
                        }
                        buildJsonObject { put("state", PluginServiceHostService.toolPkgStatus(identity)) }
                    }
                    "toolpkg_ipc_available" -> buildJsonObject {
                        val capability = PluginCapabilityGateway.RUNTIME_SERVICE
                        put("available", capability in grants && PluginServiceHostService.toolPkgSession(identity) != null)
                    }
                    "toolpkg_ipc_call" -> {
                        checkBackgroundGrant(plugin)
                        check(coroutineContext[ToolPkgBackgroundSession] == null) { "Cannot wait on the current IPC context" }
                        require(params.string("targetContextKey")?.let { it == mainContextKey } != false) { "IPC target is not active" }
                        val channel = requireNotNull(params.string("channel")).trim()
                        require(channel.length in 1..128) { "Invalid IPC channel" }
                        val target = requireNotNull(PluginServiceHostService.toolPkgSession(identity)) { "IPC target is stopped" }
                        val call = buildJsonObject {
                            put("channel", channel)
                            put("callerContextKey", runtimeKey)
                            params["payload"]?.let { put("payload", it) }
                        }
                        withLease(acquire(setOf(PluginCapabilityGateway.RUNTIME_SERVICE))) { target.call(call) }
                    }
                    "toolpkg_ipc_next", "toolpkg_ipc_reply" -> {
                        val sessionContext = requireNotNull(coroutineContext[ToolPkgBackgroundSession]) { "No background IPC context" }
                        require(sessionContext.identity == identity)
                        checkBackgroundGrant(plugin)
                        if (action == "toolpkg_ipc_next") {
                            PluginServiceHostService.markToolPkgRunning(identity)
                            sessionContext.next()
                        } else {
                            sessionContext.reply(params)
                            ok()
                        }
                    }
                    "toolpkg_model" -> {
                        withLease(acquire(setOf("host.model.call"))) { callModel(params) }
                    }
                    "toolpkg_subtask_config" -> {
                        privateModelLease(session)
                        val function = requireNotNull(params.string("functionType"))
                        privateModelRoute(function, session).snapshot.json()
                    }
                    "toolpkg_subtask_start" -> startSubtask(params, session, grants)
                    "toolpkg_model_start" -> {
                        val lease = acquire(setOf("host.model.call"))
                        val model = modelArguments(params)
                        transfers.start(lease) { event ->
                            withLease(lease) {
                                val reason = modelBridge.streamTurns(model.messages, model.budget, model.thinking, model.functionType) { delta ->
                                    event(buildJsonObject { put("text", delta) })
                                }
                                buildJsonObject { put("finishReason", reason) }
                            }
                        }
                    }
                    "toolpkg_calc" -> {
                        claim("host.tool.invoke")
                        val expression = requireNotNull(params.string("expression"))
                        require(expression.isNotBlank() && expression.length <= 512) { "Invalid calculator expression" }
                        val number = io.zer0.muse.tools.Calculator.eval(expression)
                        require(number.isFinite()) { "Calculation failed" }
                        buildJsonObject { put("result", number) }
                    }
                    "toolpkg_chat" -> chatAction(params)
                    ToolPkgMemoryPolicy.ACTION, ToolPkgMemoryPolicy.WRITE_ACTION -> {
                        check(chatTool && coroutineContext[PluginToolCallMarker] == null) { "Memory requires a chat tool entry" }
                        val method = ToolPkgMemoryMethod.from(params.string("method"))
                        require(method.writes == (action == ToolPkgMemoryPolicy.WRITE_ACTION))
                        memoryBridge.execute(plugin, bundle.packageId, method, params, session, permissionsAtStart, ::checkActive)
                    }
                    "toolpkg_window" -> {
                        require(bundle.api in setOf("1.1.0", "1.2.0") &&
                            ToolPkgFeatures.OVERLAY in grants && PluginCapabilityGateway.UI_INTERACTIVE in grants
                        ) { "ui.overlay and ui.interactive required" }
                        claim(ToolPkgFeatures.OVERLAY, PluginCapabilityGateway.UI_INTERACTIVE)
                        withContext(Dispatchers.Main.immediate) {
                            checkActive()
                            windows.handle(ToolPkgWindows.Permission(id, plugin.contentIdentity, plugin.manifest.name), params, uiEvent, session.uiSource())
                        }
                    }
                    ToolPkgTerminal.ACTION -> {
                        val source = coroutineContext[ToolPkgTerminalOrigin].takeIf {
                            uiEvent && runtime == "ui" && session == null &&
                                PluginCapabilityGateway.UI_INTERACTIVE in permissions &&
                                coroutineContext[ToolPkgBackgroundSession] == null
                        }
                        terminalCall(plugin, source, params, callId)
                    }
                    "toolpkg_web_eval" -> {
                        check(uiEvent && PluginCapabilityGateway.UI_INTERACTIVE in permissions) { "Use a plugin page control to evaluate local WebView script" }
                        ToolPkgWebSessions.evaluate(requireNotNull(viewSession), id, plugin.contentIdentity, session.uiSource(),
                            requireNotNull(params.string("key")), params.int("document"), requireNotNull(params.string("script")))
                    }
                    "toolpkg_notify" -> {
                        claim("notify")
                        sendNotification(plugin, params)
                    }
                    "toolpkg_music" -> {
                        val access = deviceAccess(session)
                        if (params.string("op") in setOf("play", "playQueue")) {
                            claim(ToolPkgDeviceAccess.MEDIA, "resource.read")
                            requestedPlayback = true
                        } else claim(ToolPkgDeviceAccess.MEDIA)
                        mediaPlayback.handle(access, files, params)
                    }
                    "toolpkg_ffmpeg" -> {
                        when (params.string("op")) {
                            "info" -> {
                                params.onlyDeviceFields("op")
                                claim(ToolPkgDeviceAccess.MEDIA)
                                ToolPkgMediaConvert.info()
                            }
                            "convert" -> {
                                val access = deviceAccess(session)
                                claim(ToolPkgDeviceAccess.MEDIA, "resource.read", "resource.write")
                                ToolPkgMediaConvert.convert(access, files, params)
                            }
                            else -> error("FFmpeg command execution is unavailable. Use FFmpeg.convert for package files.")
                        }
                    }
                    "toolpkg_tasker" -> {
                        val event = ToolPkgTaskerEvent.parse(params)
                        val access = deviceAccess(session)
                        claim(ToolPkgDeviceAccess.TASKER)
                        val name = plugin.manifest.name.filterNot { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() }.take(64)
                        JsonPrimitive(tasker.trigger(name, access, event))
                    }
                    "toolpkg_android_setting" -> {
                        claim("device.info")
                        ToolPkgDeviceNavigation.readSetting(context, params)
                    }
                    else -> {
                        val request = JsonObject(obj + ("__bridge__" to JsonPrimitive(true))).toString()
                        val lease = when (action) {
                            "http_get", "http_post" -> networkGrants(grants)
                            "model_call" -> setOf("host.model.call")
                            else -> emptySet()
                        }
                        if (lease.isNotEmpty()) {
                            return withLease(acquire(lease)) { router.handleRequest(request, id, plugin.manifest, grants) }
                        }
                        val capability = PluginCapabilityGateway.CAPABILITY_ACTIONS.entries.firstOrNull {
                            it.key in grants && action in it.value
                        }?.key
                        if (capability != null) claim(capability)
                        if (action == "tool_invoke") {
                            requireNotNull(capability) { "Tool invocation permission required" }
                            require(!processing) { "Message processing tools require a delegated subtask" }
                            val alias = params.string("name")?.trim()?.lowercase()
                            check(alias !in ToolPkgMemoryPolicy.nativeTools) {
                                "Use Tools.Memory for ToolPkg memory access"
                            }
                            require(alias !in ToolPkgBluetoothBridge.legacyHostTools) {
                                "Use Tools.System.bluetooth from a plugin page to access a selected device"
                            }
                            rejectToolPkgHostTerminal(alias)
                            require(alias?.startsWith("browser_") != true && alias !in setOf(
                                "start_browser", "stop_browser", "manage_cookies", "visit_web", "download_file",
                                "multipart_request", "open_file", "share_file", "grep_context",
                                "read_file", "read_file_full", "read_file_binary", "read_file_part", "list_files",
                                "write_file", "write_file_binary", "file_exists", "file_info", "apply_file",
                                "create_file", "edit_file", "delete_file", "move_file", "copy_file", "find_files",
                                "grep_code", "make_directory", "create_directory", "zip_files", "unzip_files",
                            )) { "Use the isolated package network and file interfaces" }
                            val source = requireNotNull(session) { "Run this tool from an active chat tool call" }
                            val origin = requireNotNull(source.execution) { "Run this tool from an active chat tool call" }
                            require(origin.sessionId == source.sessionId) { "Plugin tool source changed" }
                            val name = requireNotNull(params.string("name")).trim()
                            val resolved = when {
                                ':' in name -> manager.resolveToolPkgTool(plugin, name)
                                name.startsWith("plugin_") -> manager.requireToolPkgToolId(plugin, name)
                                else -> name
                            }
                            val normalizedTool = resolved.lowercase()
                            ToolPkgNative.checkTool(normalizedTool, ToolRegistry.requiresDeviceInteractionLock(normalizedTool))
                            val routed = obj + ("__bridge__" to JsonPrimitive(true)) +
                                ("params" to JsonObject(params + ("name" to JsonPrimitive(resolved))))
                            val device = if (resolved in ToolPkgNative.navigationTools) {
                                val arguments = requireNotNull(params["arguments"] as? JsonObject)
                                ToolPkgDeviceNavigation.validate(resolved, arguments)
                                deviceAccess(source)
                            } else null
                            val authorization = ToolPkgToolApproval {
                                checkActive()
                                device?.recheck()
                                check(ledger.permissions.value == permissionsAtStart) { "Plugin permissions changed during tool approval" }
                                check(settings.currentSpaceIdFlow.first() == origin.spaceId && chatBridge.isOriginCurrent(origin)) {
                                    "Plugin tool source changed"
                                }
                            }
                            authorization.recheck()
                            val target = PluginManager.parsePluginToolId(resolved)?.first
                            val approvalContext = if (target == null) authorization else {
                                val identity = checkNotNull(manager.loadVerifiedPlugin(target)).contentIdentity
                                authorization + ToolPkgSubpackageCall {
                                    authorization.recheck()
                                    check(manager.loadVerifiedPlugin(target)?.contentIdentity == identity) { "Tool target changed" }
                                    manager.requireToolPkgToolId(plugin, resolved)
                                }
                            }
                            if (params["bufferProgress"] == JsonPrimitive(true)) {
                                val progress = ToolPkgNative.Progress()
                                val buffered = PluginSessionContext(
                                    source.sessionId, origin.copy(onProgress = progress::record), progress::record, source.assistantId,
                                )
                                return withContext(approvalContext + buffered) {
                                    val output = router.handleRequest(JsonObject(routed).toString(), id, plugin.manifest, grants)
                                    authorization.recheck()
                                    approvalContext[ToolPkgSubpackageCall]?.revalidate?.invoke()
                                    progress.attach(output)
                                }
                            }
                            return withContext(approvalContext) {
                                router.handleRequest(JsonObject(routed).toString(), id, plugin.manifest, grants)
                            }
                        }
                        return router.handleRequest(request, id, plugin.manifest, grants, audit = !estimating)
                    }
                }
                HandleResult.Output(data.toString())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (denied: ToolPkgTerminalRejected) {
                HandleResult.Failure("TOOLPKG_TERMINAL:${denied.reason.code}:${context.getString(denied.reason.messageResource)}")
            } catch (error: Exception) {
                provider?.noteFailure(action)
                val message = if (provider != null) {
                    "ToolPkg provider bridge failed"
                } else if (action.startsWith("toolpkg_settings_") && error !is ToolPkgSettingsRejection) {
                    "SoftwareSettings request could not be completed"
                } else {
                    error.message?.take(250) ?: "ToolPkg bridge error"
                }
                HandleResult.Failure(message)
            }
            if (!estimating && action.startsWith("toolpkg_") && action !in quietBridgeActions) {
                val success = response is HandleResult.Output && !bluetoothRejected
                ledger.recordBridge(id, action, plugin.capabilities, success)
                PluginBridgeCallLog.record(id, action, success, if (success) null else "Rejected", System.currentTimeMillis())
            }
            return response
        }

        private suspend fun callSoftwareSettings(
            action: String, params: JsonObject, session: PluginSessionContext?,
        ): JsonObject {
            val method = ToolPkgSettingsMethod.parse(params)
            val capability = when (action) {
                "toolpkg_settings_read" -> SETTINGS_READ
                "toolpkg_settings_write" -> SETTINGS_WRITE
                "toolpkg_settings_test" -> SETTINGS_TEST
                else -> error("Unknown settings action")
            }
            requireSettings(method.capability == capability && runtime == "sandbox" && !readOnly) {
                "Settings require an active foreground chat tool"
            }
            val source = requireSettingsValue(session) { "Settings require an active foreground chat tool" }
            val origin = requireSettingsValue(source.execution) { "Settings require an active foreground chat tool" }
            requireSettings(origin.sessionId == source.sessionId && origin.allowsNativeNavigation && !origin.isSubagentContext) {
                "Settings require an active foreground chat tool"
            }
            val activity = requireSettingsValue(CurrentActivityTracker.current() as? MainActivity) { "Open the app to use settings" }
            val generation = ledger.permissions.value
            val restoreGeneration = ProcessWriteGate.generation
            val spaceEpoch = settings.currentSpaceChangedAtFlow.first()
            val permissionsLease = acquire(setOf(capability))
            fun verifySignature() {
                requireSettings(manager.loadVerifiedPlugin(id)?.let {
                    it.contentIdentity == plugin.contentIdentity && capability in it.capabilities
                } == true) { "Settings package verification failed" }
            }
            verifySignature()
            return ToolPkgSettingsApproval.withForeground(activity) { foreground ->
                fun checkLive() {
                    requireSettings(ledger.permissions.value == generation && foreground() &&
                        currentPackage(id, plugin.contentIdentity) && !ProcessWriteGate.restoring &&
                        ProcessWriteGate.generation == restoreGeneration
                    ) { "Settings authorization ended" }
                }
                suspend fun recheck(checkedStore: Boolean = false) {
                    checkLive()
                    if (checkedStore) checkActive(verifyStoredSettings = false) else permissionsLease()
                    val spaceCurrent = checkedStore || settings.currentSpaceIdFlow.first() == origin.spaceId &&
                        settings.currentSpaceChangedAtFlow.first() == spaceEpoch
                    requireSettings(spaceCurrent && origin.mayExecute?.invoke() != false && chatBridge.isSettingsOriginCurrent(origin)
                    ) { "Settings authorization ended" }
                    checkLive()
                }
                withLease({ recheck() }) {
                    val commit = ToolPkgSettingsCommit(
                        requireNotNull(coroutineContext[Job]), origin.spaceId to spaceEpoch, live = ::checkLive,
                    ) { checkedStore ->
                        recheck(checkedStore)
                        verifySignature()
                    }
                    withContext(commit) {
                        softwareSettings.call(
                            method,
                            params,
                            ToolPkgSettingsOwner(id, plugin.contentIdentity, origin.spaceId),
                            plugin,
                            approve = { review ->
                                requireSettings(++settingsApprovals == 1) { "Review one settings change per tool invocation" }
                                val selected = ToolPkgSettingsApproval.confirm(activity, plugin.manifest.name, id, review)
                                commit.check()
                                selected
                            },
                            recheck = { recheck() },
                        )
                    }
                }
            }
        }
    }

    private fun sendNotification(plugin: PluginManager.VerifiedPlugin, params: JsonObject): JsonObject {
        val channelId = "toolpkg"
        val notifications = requireNotNull(context.getSystemService(NotificationManager::class.java))
        check(notifications.areNotificationsEnabled()) { "Notifications disabled" }
        notifications.createNotificationChannel(NotificationChannel(channelId, "ToolPkg", NotificationManager.IMPORTANCE_DEFAULT))
        check(notifications.getNotificationChannel(channelId).importance != NotificationManager.IMPORTANCE_NONE)
        val text = requireNotNull(params.string("body")).trim()
        require(text.isNotEmpty())
        val title = listOfNotNull(plugin.manifest.name.take(48), params.string("title")?.take(96)).joinToString(" · ")
        val notification = Notification.Builder(context, channelId)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(text.take(512))
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .build()
        notifications.notify(plugin.id, 1, notification)
        return ok()
    }

    private data class SocketLease(val socket: ToolPkgSocket, val watcher: Job, val generation: Int)

    private data class ModelArguments(
        val messages: List<UIMessage>,
        val budget: Int,
        val thinking: Boolean,
        val functionType: String?,
        val recordTokenUsage: Boolean,
    )

    private fun modelArguments(args: JsonObject): ModelArguments {
        val turns = requireNotNull(args["turns"] as? JsonArray)
        val messages = turns.map {
            require(it is JsonObject)
            val role = when (it.string("kind")?.uppercase()) {
                "ASSISTANT" -> MessageRole.ASSISTANT
                "USER" -> MessageRole.USER
                "SYSTEM", "SUMMARY" -> MessageRole.SYSTEM
                else -> error("Unsupported model turn")
            }
            UIMessage(role = role, content = requireNotNull(it.string("content")))
        }
        val budget = (args.int("maxTokens") ?: PluginModelBridge.MAX_TOKENS_CAP).coerceIn(1, PluginModelBridge.MAX_TOKENS_CAP)
        val function = args.string("functionType")
        val record = args["recordTokenUsage"]?.let {
            require(it is JsonPrimitive && !it.isString) { "Invalid token usage option" }
            requireNotNull(it.content.toBooleanStrictOrNull()) { "Invalid token usage option" }
        } ?: (function != null) // Only the formal routed envelope defaults to usage accounting.
        return ModelArguments(messages, budget, args.bool("enableThinking"), function, record)
    }

    private suspend fun callModel(args: JsonObject): JsonObject {
        val model = modelArguments(args)
        require(model.functionType != null || model.messages.all { it.role == MessageRole.USER }) {
            "Only legacy user text can omit the model function"
        }
        val completion = modelBridge.completeToolPkgCall(
            model.messages, model.budget, model.thinking, model.functionType, model.recordTokenUsage,
        )
        val text = completion.text
        require(text.length <= PluginModelBridge.MAX_OUTPUT_CHARS) { "Model response too long" }
        val tools = completion.toolCalls.orEmpty()
        require(tools.size <= 64 && tools.sumOf { it.arguments.length } <= PluginModelBridge.MAX_OUTPUT_CHARS) {
            "Model tool receipt too long"
        }
        return buildJsonObject {
            put("text", text)
            put("turns", buildJsonArray {
                add(buildJsonObject { put("kind", "ASSISTANT"); put("content", text) })
                for (tool in tools) add(buildJsonObject {
                    put("kind", "TOOL_CALL")
                    put("toolName", tool.name)
                    put("content", tool.arguments)
                    put("metadata", buildJsonObject { put("toolCallId", tool.id) })
                })
            })
            put("finishReason", if (tools.isEmpty()) "stop" else "tool_call")
            put("metadata", buildJsonObject {
                put("route", "plugin")
                completion.finishReason?.let { put("providerFinishReason", it) }
            })
            put("receivedAt", System.currentTimeMillis())
        }
    }

    companion object {
        private const val MAX_PROVIDER_PROGRESS_CHARS = 16 * 1024
        private const val MAX_SUBTASK_STARTS = 24
        private val quietBridgeActions = setOf("toolpkg_transfer_next", "toolpkg_socket_next", "toolpkg_ipc_next", "toolpkg_ipc_reply")
        fun current(): ToolPkgHost? = org.koin.core.context.GlobalContext.getOrNull()?.getOrNull<ToolPkgHost>()
        private fun ok() = buildJsonObject { put("ok", true) }
    }
}
