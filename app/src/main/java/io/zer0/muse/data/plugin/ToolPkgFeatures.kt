package io.zer0.muse.data.plugin

/**
 * Discover requested capabilities for the confirmation screen. This is not an authority:
 * every operation must also pass a live, package-scoped permission check at dispatch.
 */
internal class ToolPkgFeatures(
    sources: Collection<String>,
    private val version: String,
    private val main: Boolean,
) {
    private val program = sources.joinToString("\n")
    val names = linkedSetOf<String>()
    val capabilities = linkedSetOf<String>()
    val hooks = linkedSetOf(ToolPkgBundle.MARKER, ToolPkgBundle.VERSION_MARKER + version)
    val events = linkedSetOf<String>()

    private fun mentions(symbol: String) = Regex("""\b${Regex.escape(symbol)}\b""").containsMatchIn(program)

    private fun since(tag: String, minimum: String) {
        if (ToolPkgApiCompatibility.versions.indexOf(version) < ToolPkgApiCompatibility.versions.indexOf(minimum)) {
            unsupported("$tag (API $minimum)")
        }
    }

    private fun request(pattern: String, vararg grants: String) {
        if (Regex(pattern).containsMatchIn(program)) capabilities.addAll(grants)
    }

    init {
        val methods = Regex("""\bregister(?:ToolPkg)?([A-Z][A-Za-z]+)""")
            .findAll(program).map { it.groupValues[1] }.filter { it in registrations }.toSet()
        if (main) {
            hooks += ToolPkgBundle.MAIN
            names += methods.sorted()
            capabilities += PluginCapabilityGateway.UI_INTERACTIVE
        }
        if (mentions("getToolExecutionContext") || mentions("getToolSessionId")) {
            since("getToolExecutionContext", ToolPkgApiCompatibility.CONTEXT_API_VERSION)
        }
        if (mentions("floatingWindows")) {
            since("floatingWindows", ToolPkgApiCompatibility.STANDALONE_API_VERSION)
            capabilities += OVERLAY
            capabilities += PluginCapabilityGateway.UI_INTERACTIVE
        }
        if (methods.any { it == "ChatMessageMenuItem" || it == "ChatRuntimeHook" } ||
            Regex("""\b(?:Tools\.)?Chat\s*\.\s*call\s*\(""").containsMatchIn(program)
        ) {
            since("Chat", ToolPkgApiCompatibility.CHAT_API_VERSION)
        }
        if ("AppLifecycleHook" in methods) {
            events += "onStartup"
            capabilities += LIFECYCLE
        }
        if ("ChatMessageHook" in methods || "MessageProcessingPlugin" in methods) {
            events += "onMessage"
            capabilities += PluginCapabilityGateway.EVENT_ON_MESSAGE
        }
        if ("ToolLifecycleHook" in methods) {
            events += "onToolCall"
            events += "onToolCallBefore"
            capabilities += PluginCapabilityGateway.EVENT_ON_TOOL_CALL
            capabilities += PluginCapabilityGateway.HOOK_TOOL_CALL_BEFORE
        }
        if ("SystemPromptComposeHook" in methods) {
            hooks += "system_prompt_compose"
            capabilities += PluginCapabilityGateway.HOOK_SYSTEM_PROMPT
        }
        if (methods.any { it in promptHooks }) {
            hooks += "prompt_finalize"
            capabilities += PROMPT
        }
        if (methods.any { it == "ChatRuntimeHook" || it == "ChatViewHook" }) capabilities += CHAT_EVENTS
        if ("ChatInputHook" in methods || "MessageProcessingPlugin" in methods) capabilities += INPUT
        if ("MessageProcessingPlugin" in methods && mentions("chatHistory")) capabilities += "chat.read"
        if ("ChatMessageMenuItem" in methods) capabilities += MESSAGE_MENU
        if ("InputMenuTogglePlugin" in methods) capabilities += TOGGLE
        if ("AiProvider" in methods) capabilities += PROVIDER
        if ("XmlRenderPlugin" in methods) capabilities += RENDER
        if ("SummaryGenerateHook" in methods) capabilities += SUMMARY
        request("""\b(?:getChatId|getToolSessionId|getToolExecutionContext|getCallerCardId|getCallerName)\b""", SESSION)
        if (methods.any { it in promptHooks || it == "SystemPromptComposeHook" || it == "ChatViewHook" } && mentions("chatId")) {
            capabilities += SESSION
        }
        request(
            """\b(?:fetch|Net|OkHttp|OkHttpClient|httpGet|httpPost|http_request|visit_web|download_file|multipart_request|uploadFile|XMLHttpRequest|WebSocket|startBrowser|start_browser|browser\w+)\b|\bFiles\s*\.\s*download\s*\(""",
            "network",
        )
        if ("network" in capabilities) {
            request(
                """\b(?:network\.local|localhost|127\.0\.0\.1|192\.168\.\d+|10\.\d+\.\d+\.\d+)\b|\bws://""",
                PluginCapabilityGateway.NETWORK_LOCAL,
            )
        }
        request("""\bToolPkg\s*\.\s*background\b""", PluginCapabilityGateway.RUNTIME_SERVICE)
        request(
            """\bSystem\s*(?:\??\.\s*terminal\b|(?:\?\.\s*)?\[\s*["']terminal["']\s*\])""",
            ToolPkgTerminal.CAPABILITY,
        )
        request("""\bopenFilePicker\b""", "resource.read", "resource.write", PluginCapabilityGateway.RUNTIME_LONG)
        request(
            """\b(?:open_file|share_file|multipart_request|uploadFile|grep_context|read_file_full|file_info|copy_file|move_file|edit_file)\b""",
            "resource.read",
        )
        request("""\b(?:create_file|edit_file|make_directory|create_directory|copy_file|move_file)\b""", "resource.write")
        request("""\b(?:readResource|readToolPkgResource)\b""", "resource.read", "resource.write")
        request("""\bresourceInfo\b""", "resource.read")
        request("""\bNativeInterface\s*\.\s*registerImageFromPath\b""", "resource.read")
        request(
            """\b(?:Files|readBinary|read_file_binary|zip_files|unzip_files|apply_file|find_files|grep_code|file_exists|read_file|list_files|read_file_part|getPluginConfigDir|getConfigDir)\b""",
            "resource.read",
        )
        request(
            """\b(?:writeBinary|deleteFile|write_file|write_file_binary|zip_files|unzip_files|apply_file|download_file|delete_file|mkdir|download|unzip|zip)\b|\bFiles\s*\.\s*(?:move|copy|apply|edit|create|write)\s*\(""",
            "resource.write",
        )
        request("""\b(?:Storage|storage|setState|localStorage|getSharedPreferences|ApiPreferences|Workflow)\b""", "storage")
        request("""\b(?:setEnv|setEnvs|setConfig|writeEnvironmentVariable)\b""", "config.write")
        request("""\b(?:getDeviceInfo|device_info|deviceInfo|BatteryManager)\b""", "device.info")
        request("""\b(?:getClipboard|clipboard_read|readClipboard)\b""", "clipboard.read")
        request("""\b(?:setClipboard|clipboard_write|writeClipboard)\b""", "clipboard.write")
        request("""\b(?:showToast|toast|sendNotification|send_notification)\b""", "notify")
        request(
            """\b(?:getMessages|getMessagesRange|get_chat_messages|ChatHistory)\b|\bChat\s*(?:\.|\[\s*['"])(?:findChat|listAll|listChats|listCharacterCards|agentStatus)\b""",
            "chat.read",
        )
        request(
            """\bChat\s*(?:\.|\[\s*['"])(?:startService|createNew|switchTo|updateTitle|deleteChat)\b""",
            ToolPkgChatBridge.MANAGE,
            SESSION,
            PluginCapabilityGateway.RUNTIME_LONG,
        )
        request(
            """\bChat\s*(?:\.|\[\s*['"])(?:sendMessage|sendMessageStreaming)\b""",
            ToolPkgChatBridge.SEND,
            SESSION,
            PluginCapabilityGateway.RUNTIME_LONG,
        )
        request("""\b(?:insertMessage|send_message_to_chat)\b""", PluginCapabilityGateway.APP_MESSAGES)
        request("""\bChat\s*(?:\.|\[\s*['"])call\b|\bcall_model\b""", "host.model.call")
        request("""\b(?:navigateTo|app_navigate)\b""", PluginCapabilityGateway.APP_NAVIGATE)
        request("""\b(?:Tasker|trigger_tasker_event)\b""", ToolPkgDeviceAccess.TASKER)
        request("""\b(?:FFmpeg|ffmpeg_info|ffmpeg_convert|music)\b""", ToolPkgDeviceAccess.MEDIA)
        request("""\b(?:FFmpeg|ffmpeg_convert|music)\b""", "resource.read")
        request("""\b(?:FFmpeg|ffmpeg_convert)\b""", "resource.write")
        request("""\b(?:getSetting|get_system_setting)\b""", "device.info")
        request("""\b(?:startApp|openSettings|open_app|open_system_setting|System\s*\.\s*intent)\b""", "host.tool.invoke")
        request(
            """\b(?:Tasker|trigger_tasker_event|FFmpeg\s*\.\s*convert|ffmpeg_convert|startApp|openSettings|open_app|open_system_setting|System\s*\.\s*intent)\b""",
            PluginCapabilityGateway.RUNTIME_LONG,
        )
        request("""\b(?:setThemeMode|setTheme)\b""", PluginCapabilityGateway.APP_THEME)
        request("""\bsetSetting\b""", PluginCapabilityGateway.APP_SETTINGS)
        request(
            """\b(?:bluetooth|request_bluetooth_permission|get_bluetooth_state|request_enable_bluetooth|list_bluetooth_bonded_devices|scan_bluetooth_devices|bluetooth_[a-z_]+)\b""",
            ToolPkgBluetoothBridge.CAPABILITY,
            PluginCapabilityGateway.RUNTIME_LONG,
        )
        capabilities += ToolPkgSettingsMethod.discover(program)
        if (SETTINGS_WRITE in capabilities || SETTINGS_TEST in capabilities) capabilities += PluginCapabilityGateway.RUNTIME_LONG
        if (mentions("EnhancedAIService") && mentions("callSuspend")) capabilities += "host.model.call"
        if (mentions("getModelConfigForFunction") || mentions("ToolPkgMessageProcessingCancellationRegistry") ||
            mentions("subTask") && mentions("EnhancedAIService")
        ) {
            hooks += SCOPED_SUBTASK
            capabilities += SESSION
            capabilities += "host.model.call"
            capabilities += PluginCapabilityGateway.RUNTIME_LONG
            if (mentions("subTask") || mentions("isSubTask")) capabilities += "host.tool.invoke"
        }
        if ("chat.read" in capabilities) capabilities += SESSION
        capabilities += ToolPkgMemoryPolicy.capabilitiesIn(program)
        request(
            """\b(?:toolCall|callTool|callToolAsync|callToolAsyncStreaming|Workflow|calc|captureScreenshot|browser\w+|visit|listApps|getAppUsageTime|getNotifications|getLocation)\b|Tools\.UI\b""",
            "host.tool.invoke",
        )
    }

    companion object {
        const val OVERLAY = "ui.overlay"
        const val SESSION = "toolpkg.context"
        const val LIFECYCLE = "toolpkg.lifecycle"
        const val MESSAGE_MENU = "toolpkg.messageMenu"
        const val CHAT_EVENTS = "toolpkg.chatEvents"
        const val INPUT = "toolpkg.input"
        const val PROMPT = "toolpkg.prompt"
        const val TOGGLE = "toolpkg.toggle"
        const val PROVIDER = "toolpkg.provider"
        const val RENDER = "toolpkg.render"
        const val SUMMARY = "toolpkg.summary"
        const val SCOPED_SUBTASK = "toolpkg.scopedSubtask"
        const val SUBTASK_TIMEOUT_MS = 120_000L
        val promptHooks = setOf(
            "PromptInputHook",
            "PromptHistoryHook",
            "PromptEstimateHistoryHook",
            "ToolPromptComposeHook",
            "PromptFinalizeHook",
            "PromptEstimateFinalizeHook",
        )
        val registrations = promptHooks + setOf(
            "ToolboxUiModule", "UiRoute", "NavigationEntry", "DesktopWidget", "ChatMessageMenuItem",
            "ChatInputHook", "AppLifecycleHook", "ChatMessageHook", "ToolLifecycleHook", "ChatViewHook",
            "ChatRuntimeHook", "InputMenuTogglePlugin", "SystemPromptComposeHook", "MessageProcessingPlugin",
            "AiProvider", "XmlRenderPlugin", "SummaryGenerateHook",
        )

        fun unsupported(feature: String): Nothing {
            val detail = feature.take(80).filterNot { it.isISOControl() }
            throw ToolPkgImportException(ToolPkgImportException.Problem.HOST_FEATURE, detail, "Unsupported ToolPkg feature: $detail")
        }
    }
}
