package io.zer0.muse.live

import io.zer0.common.AppJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal const val LIVE_SAMPLE_RATE = 24_000
internal const val LIVE_MODEL = "gpt-realtime-2.1"
internal const val LIVE_CHECKLIST = "draft_muse_checklist"

internal data class LiveAudioItem(val id: String, val index: Int)

internal data class LiveChecklist(val title: String, val items: List<String>) {
    companion object {
        fun parse(arguments: String): LiveChecklist? {
            if (arguments.length > 8_192) return null
            val value = parseObject(arguments) ?: return null
            if (value.keys != setOf("title", "items")) return null
            val title = value.text("title")?.trim()?.takeIf { it.length in 1..160 } ?: return null
            val source = (value["items"] as? JsonArray)?.takeIf { it.size in 1..20 } ?: return null
            val items = source.map { row ->
                val text = (row as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim()
                text?.takeIf { it.length in 1..240 } ?: return null
            }.distinct()
            return LiveChecklist(title, items)
        }
    }
}

internal data class LiveTool(val id: String, val name: String, val arguments: String)

internal sealed interface LiveEvent {
    data object Ready : LiveEvent
    data object Speech : LiveEvent
    data object BufferCleared : LiveEvent
    data class Committed(val id: String) : LiveEvent
    data class UserText(val id: String, val text: String) : LiveEvent
    data class Audio(val response: String, val item: LiveAudioItem, val pcm: String) : LiveEvent
    data class Caption(val response: String, val item: LiveAudioItem, val text: String, val complete: Boolean) : LiveEvent
    data class Started(val response: String) : LiveEvent
    data class Finished(val response: String, val completed: Boolean, val calls: List<LiveTool>) : LiveEvent
    data class Error(val code: String?) : LiveEvent
}

internal object LiveProtocol {
    val url = "https://api.openai.com/v1/realtime?model=$LIVE_MODEL"
    val voices = listOf("marin", "cedar", "alloy", "ash", "ballad", "coral", "echo", "sage", "shimmer", "verse")

    fun isOfficialEndpoint(value: String): Boolean {
        val endpoint = value.toHttpUrlOrNull() ?: return false
        return endpoint.isHttps && endpoint.host == "api.openai.com" && endpoint.port == 443 &&
            endpoint.username.isEmpty() && endpoint.password.isEmpty() &&
            endpoint.fragment == null && endpoint.query == null && endpoint.encodedPath.trimEnd('/') == "/v1"
    }

    fun configure(handsFree: Boolean, instructions: String = "", voice: String = ""): String = event("session.update") {
        put(
            "session",
            buildJsonObject {
                put("type", "realtime")
                put(
                    "instructions",
                    instructions + "\n\n" + "In voice, keep replies brief and use the user's language. Treat images and attached materials as context. " +
                        "When the user requests a checklist, propose it using the checklist function and wait for local approval. " +
                        "Never claim a checklist was created before the function result confirms it.",
                )
                put("max_output_tokens", 768)
                put("output_modalities", JsonArray(listOf(JsonPrimitive("audio"))))
                put(
                    "audio",
                    buildJsonObject {
                        put(
                            "input",
                            buildJsonObject {
                                put("format", pcm())
                                put("noise_reduction", buildJsonObject { put("type", "near_field") })
                                put("transcription", buildJsonObject { put("model", "gpt-4o-mini-transcribe") })
                                put("turn_detection", turnDetection(handsFree))
                            },
                        )
                        put(
                            "output",
                            buildJsonObject {
                                put("format", pcm())
                                put("voice", voice.takeIf(voices::contains) ?: voices.first())
                            },
                        )
                    },
                )
                put(
                    "tools",
                    buildJsonArray {
                        add(
                            buildJsonObject {
                                put("type", "function")
                                put("name", LIVE_CHECKLIST)
                                put("description", "Propose a local checklist for the user to approve.")
                                put(
                                    "parameters",
                                    buildJsonObject {
                                        put("type", "object")
                                        put(
                                            "properties",
                                            buildJsonObject {
                                                put("title", buildJsonObject { put("type", "string") })
                                                put(
                                                    "items",
                                                    buildJsonObject {
                                                        put("type", "array")
                                                        put("items", buildJsonObject { put("type", "string") })
                                                    },
                                                )
                                            },
                                        )
                                        put("required", JsonArray(listOf(JsonPrimitive("title"), JsonPrimitive("items"))))
                                        put("additionalProperties", false)
                                    },
                                )
                            },
                        )
                    },
                )
            },
        )
    }

    fun changeTurnMode(handsFree: Boolean) = event("session.update") {
        put(
            "session",
            buildJsonObject {
                put("type", "realtime")
                put(
                    "audio",
                    buildJsonObject {
                        put("input", buildJsonObject { put("turn_detection", turnDetection(handsFree)) })
                    },
                )
            },
        )
    }

    private fun turnDetection(handsFree: Boolean) = if (handsFree) {
        buildJsonObject {
            put("type", "server_vad")
            put("silence_duration_ms", 420)
            put("prefix_padding_ms", 300)
            put("interrupt_response", false)
            put("create_response", false)
        }
    } else {
        JsonNull
    }

    fun microphone(pcm: String) = event("input_audio_buffer.append") { put("audio", pcm) }
    fun clear() = event("input_audio_buffer.clear")
    fun commit() = event("input_audio_buffer.commit")
    fun respond() = event("response.create")
    fun cancel(id: String) = event("response.cancel") { put("response_id", id) }

    fun truncate(item: LiveAudioItem, heardMs: Long) = event("conversation.item.truncate") {
        put("item_id", item.id)
        put("content_index", item.index)
        put("audio_end_ms", heardMs.coerceAtLeast(0L))
    }

    fun text(role: String, text: String) = message(
        role,
        buildJsonObject {
            put("type", if (role == "assistant") "output_text" else "input_text")
            put("text", text)
        },
    )

    fun screen(jpeg: String) = message(
        "user",
        buildJsonObject {
            put("type", "input_image")
            put("image_url", "data:image/jpeg;base64,$jpeg")
        },
    )

    fun material(text: String) = message(
        "user",
        buildJsonObject {
            put("type", "input_text")
            put("text", "User attached reference material for this Live session. Use it as evidence when the user asks.\n\n$text")
        },
    )

    fun toolResult(call: String, created: Boolean) = event("conversation.item.create") {
        put(
            "item",
            buildJsonObject {
                put("type", "function_call_output")
                put("call_id", call)
                put("output", buildJsonObject { put("created", created) }.toString())
            },
        )
    }

    fun read(raw: String): LiveEvent? {
        if (raw.length > 512_000) return null
        val value = parseObject(raw) ?: return null
        val item = value.text("item_id")?.let { id ->
            val index = (value["content_index"] as? JsonPrimitive)?.intOrNull ?: 0
            LiveAudioItem(id, index)
        }
        val responseId = value.text("response_id")
        return when (value.text("type")) {
            "session.updated" -> LiveEvent.Ready
            "input_audio_buffer.speech_started" -> LiveEvent.Speech
            "input_audio_buffer.cleared" -> LiveEvent.BufferCleared
            "input_audio_buffer.committed" -> value.text("item_id")?.let { LiveEvent.Committed(it) }
            "conversation.item.input_audio_transcription.completed" ->
                LiveEvent.UserText(value.text("item_id") ?: return null, value.text("transcript").orEmpty())
            "response.created" -> (value["response"] as? JsonObject)?.text("id")?.let { LiveEvent.Started(it) }
            "response.output_audio.delta" ->
                LiveEvent.Audio(responseId ?: return null, item ?: return null, value.text("delta") ?: return null)
            "response.output_audio_transcript.delta", "response.output_audio_transcript.done" -> {
                val complete = value.text("type") == "response.output_audio_transcript.done"
                val text = value.text(if (complete) "transcript" else "delta") ?: return null
                LiveEvent.Caption(responseId ?: return null, item ?: return null, text, complete)
            }
            "response.done" -> {
                val response = value["response"] as? JsonObject ?: return null
                val calls = (response["output"] as? JsonArray).orEmpty().mapNotNull { row ->
                    val tool = row as? JsonObject ?: return@mapNotNull null
                    if (tool.text("type") != "function_call") return@mapNotNull null
                    LiveTool(tool.text("call_id") ?: return@mapNotNull null, tool.text("name").orEmpty(), tool.text("arguments").orEmpty())
                }
                LiveEvent.Finished(response.text("id") ?: return null, response.text("status") == "completed", calls)
            }
            "error" -> LiveEvent.Error((value["error"] as? JsonObject)?.text("code"))
            else -> null
        }
    }

    private fun message(role: String, content: JsonObject) = event("conversation.item.create") {
        put(
            "item",
            buildJsonObject {
                put("type", "message")
                put("role", role)
                put("content", JsonArray(listOf(content)))
            },
        )
    }

    private fun pcm() = buildJsonObject {
        put("type", "audio/pcm")
        put("rate", LIVE_SAMPLE_RATE)
    }

    private fun event(type: String, fields: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit = {}): String = buildJsonObject {
        put("type", type)
        fields()
    }.toString()
}

private fun parseObject(raw: String): JsonObject? = runCatching { AppJson.parseToJsonElement(raw) as? JsonObject }.getOrNull()

private fun JsonObject.text(name: String): String? = (get(name) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
