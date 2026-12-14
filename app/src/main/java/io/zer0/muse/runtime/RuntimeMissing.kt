package io.zer0.muse.runtime

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * 工具层「缺运行环境」的结构化错误。
 *
 * 为什么不用一句人话：宿主需要靠这个错误码插安装卡片、并把该次调用从「失败计数」里摘出去。
 * 模型看到的是一段能照做的话，宿主看到的是可判定的字段。
 */
object RuntimeMissing {

    /** 错误码。工具编排层按它识别。 */
    const val CODE = "runtime_missing"

    class RequiresInstallException : IllegalStateException(CODE)

    /**
     * 生成结构化错误 JSON。
     *
     * @param installable 当前 ABI 有没有可下载的包（没有的话只能引导用户换设备或换源）
     */
    fun toJson(
        id: RuntimeId = RuntimeId.UBUNTU_NODE,
        downloadBytes: Long = 0,
        installedBytes: Long = 0,
        installable: Boolean = true,
        requiresPython: Boolean = false,
    ): String = buildJsonObject {
        put("error", JsonPrimitive(CODE))
        put("runtime", JsonPrimitive(id.manifestKey))
        put("installable", JsonPrimitive(installable))
        put("download_bytes", JsonPrimitive(downloadBytes))
        put("installed_bytes", JsonPrimitive(installedBytes))
        // 模型看到的是 message 里的人话；宿主只认 error 字段。两者同源，避免各写一份。
        if (requiresPython) put("requires_python", JsonPrimitive(true))
        val requirement = if (requiresPython) "官方 r2 不含 Python，请选择包含 Python 3 的版本。" else ""
        put("message", JsonPrimitive(guidance(id) + requirement))
    }.toString()

    /** 只按 JSON 字段识别错误码，也支持被 JSON 字符串包裹的工具输出。 */
    fun isRuntimeMissingPayload(output: String, pythonOnly: Boolean = false): Boolean {
        val root = runCatching { Json.parseToJsonElement(output) }.getOrNull()
        if (root != null && containsRuntimeMissing(root, pythonOnly)) return true
        return containsEmbeddedRuntimeMissing(output, pythonOnly)
    }

    private fun containsRuntimeMissing(element: JsonElement, pythonOnly: Boolean): Boolean = when (element) {
        is JsonObject -> {
            val missing = (element["error"] as? JsonPrimitive)?.contentOrNull == CODE
            val python = (element["requires_python"] as? JsonPrimitive)?.contentOrNull == "true"
            (missing && (!pythonOnly || python)) || element.values.any { containsRuntimeMissing(it, pythonOnly) }
        }
        is JsonArray -> element.any { containsRuntimeMissing(it, pythonOnly) }
        is JsonPrimitive -> {
            if (!element.isString) {
                false
            } else {
                val nested = element.contentOrNull
                nested?.let { runCatching { containsRuntimeMissing(Json.parseToJsonElement(it), pythonOnly) }.getOrDefault(false) }
                    ?: false
            }
        }
    }

    private fun containsEmbeddedRuntimeMissing(text: String, pythonOnly: Boolean): Boolean {
        var start = -1
        var depth = 0
        var inString = false
        var escaped = false
        text.forEachIndexed { index, character ->
            if (start < 0) {
                if (character == '{' || character == '[') {
                    start = index
                    depth = 1
                }
                return@forEachIndexed
            }
            if (inString) {
                when {
                    escaped -> escaped = false
                    character == '\\' -> escaped = true
                    character == '"' -> inString = false
                }
                return@forEachIndexed
            }
            when (character) {
                '"' -> inString = true
                '{', '[' -> depth++
                '}', ']' -> {
                    depth--
                    if (depth == 0) {
                        val embedded = runCatching {
                            Json.parseToJsonElement(text.substring(start, index + 1))
                        }.getOrNull()
                        if (embedded != null && containsRuntimeMissing(embedded, pythonOnly)) return true
                        start = -1
                    }
                }
            }
        }
        return false
    }

    /** 给模型的引导语：一句话说清缺什么、装完能干什么、去哪装。 */
    fun guidance(id: RuntimeId = RuntimeId.UBUNTU_NODE): String = "本机「${id.displayName}」尚未就绪。" +
        "可用 runtime_selfcheck 查看当前版本和安装记录，也可到「设置 → 连接与工具 → 本机运行环境」查看进度。"
}
