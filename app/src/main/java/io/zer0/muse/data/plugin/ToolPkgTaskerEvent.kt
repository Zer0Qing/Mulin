package io.zer0.muse.data.plugin

import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

internal data class ToolPkgTaskerEvent(val type: String, val arguments: Map<String, String>) {
    companion object {
        const val TEST = "mulin.test"
        private val keys = listOf("arg1", "arg2", "arg3", "arg4", "arg5", "args_json")

        fun parse(params: JsonObject): ToolPkgTaskerEvent {
            params.onlyDeviceFields("task_type", *keys.toTypedArray())
            val name = requireNotNull(params.deviceString("task_type")) { "Tasker event name required" }.trim()
            require(name.length in 1..96 && name.none { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() }) {
                "Invalid Tasker event name"
            }
            val args = keys.mapNotNull { key ->
                val value = params.deviceString(key) ?: return@mapNotNull null
                require(value.length <= if (key == "args_json") 1024 else 200) { "Tasker argument is too long" }
                require(value.none { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() }) {
                    "Tasker arguments must use one line"
                }
                if (key == "args_json") {
                    val json = Json.parseToJsonElement(value)
                    require(json is JsonObject || json is JsonArray) { "Use a JSON object or array" }
                }
                key to value
            }.toMap()
            return ToolPkgTaskerEvent(name, args)
        }
    }
}

internal class ToolPkgTaskerReceipt(private val requestId: String) {
    private val completion = CompletableDeferred<Unit>()
    suspend fun await() = completion.await()
    fun accept(id: String?): Boolean = id == requestId && completion.complete(Unit)
}
