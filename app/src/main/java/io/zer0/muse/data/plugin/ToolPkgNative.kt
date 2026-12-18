package io.zer0.muse.data.plugin

import io.zer0.muse.tools.script.SkillBridge.HandleResult
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal object ToolPkgNative {
    private val restrictedTools = setOf(
        "get_page_info", "capture_screenshot", "click_element", "tap", "long_press",
        "set_input_text", "press_key", "swipe", "scroll", "combined_operation", "run_ui_subagent",
        "device_shell", "execute_shell", "execute_adb", "execute_intent", "send_broadcast",
        "execute_terminal", "execute_in_terminal_session_streaming", "execute_hidden_terminal_command",
        "get_terminal_session_screen", "execute_sandbox_script_direct", "run_node", "run_python",
        "browser_run_code", "browser_evaluate", "get_foreground_app", "install_app", "uninstall_app", "stop_app",
    )
    val navigationTools = setOf("open_app", "open_system_setting")

    fun checkTool(name: String, usesDeviceInteraction: Boolean) {
        require(name !in restrictedTools && (!usesDeviceInteraction || name in navigationTools)) {
            "ToolPkg cannot use raw device interaction or script execution tools"
        }
    }

    fun publicHostApp(packageName: String, versionName: String, versionCode: Int) = buildJsonObject {
        put("packageName", packageName)
        put("versionName", versionName)
        put("versionCode", versionCode)
    }

    class Progress {
        private val events = mutableListOf<JsonPrimitive>()

        @Synchronized
        fun record(value: String) {
            if (events.size < MAX_EVENTS) events.add(JsonPrimitive(value.take(MAX_EVENT_CHARS)))
        }

        @Synchronized
        fun attach(response: HandleResult): HandleResult = when (response) {
            is HandleResult.Output -> HandleResult.Output(
                buildJsonObject {
                    put("output", response.json)
                    put("intermediate", JsonArray(events.toList()))
                }.toString(),
            )
            is HandleResult.Failure, HandleResult.NotBridge -> response
        }

        private companion object {
            const val MAX_EVENTS = 16
            const val MAX_EVENT_CHARS = 1024
        }
    }
}
