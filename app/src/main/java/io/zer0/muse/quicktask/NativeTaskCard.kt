package io.zer0.muse.quicktask

import io.zer0.common.AppJson
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.time.LocalDateTime

internal enum class NativeTaskKind(val action: QuickTaskAction?) {
    MATERIAL(null),
    CHECKLIST(QuickTaskAction.CHECKLIST),
    CALENDAR(QuickTaskAction.CALENDAR),
}

internal data class NativeTaskProposal(
    val componentId: String,
    val kind: NativeTaskKind,
    val title: String,
    val body: String,
    val draft: QuickTaskDraft,
    val requiresApproval: Boolean,
) {
    val materialText: String
        get() = listOf(title, body, draft.whenText, draft.endText, draft.location)
            .plus(draft.items).filter(String::isNotBlank).joinToString("\n")

    fun origin(messageId: String, surfaceId: String): QuickTaskCardOrigin = QuickTaskCardOrigin(
        key = quickTaskDigest("$messageId\n$surfaceId\n$componentId".encodeToByteArray()),
        revision = quickTaskDigest(
            "$kind\n$requiresApproval\n${AppJson.encodeToString(QuickTaskDraft.serializer(), draft)}\n$body".encodeToByteArray(),
        ),
    )
}

internal sealed interface NativeTaskNode {
    data class Text(val value: String) : NativeTaskNode
    data class Group(val children: List<NativeTaskNode>, val layout: Layout) : NativeTaskNode {
        enum class Layout { COLUMN, ROW, CARD }
    }
    data class Proposal(val value: NativeTaskProposal) : NativeTaskNode
    data object Unavailable : NativeTaskNode
}

internal data class NativeTaskSurface(val id: String, val root: NativeTaskNode)

internal sealed interface NativeTaskCardResult {
    data class Ready(val surfaces: List<NativeTaskSurface>) : NativeTaskCardResult
    data object Unsupported : NativeTaskCardResult
    data object Invalid : NativeTaskCardResult
}

internal object NativeTaskCard {
    const val LANGUAGE = "a2ui"
    const val CATALOG = "muse://task-cards/v1"
    private const val BASIC_CATALOG = "https://a2ui.org/specification/v1_0/catalogs/basic/catalog.json"
    private const val MAX_INPUT = 32_768
    private const val MAX_MESSAGES = 48
    private const val MAX_COMPONENTS = 48
    private const val MAX_SURFACES = 6
    private const val MAX_DEPTH = 24
    private val surfaceIdentifier = Regex("^[A-Za-z0-9_][A-Za-z0-9_.:-]{0,63}$")
    private val componentIdentifier = Regex("^[\\p{L}_][\\p{L}\\p{M}\\p{Nd}_]{0,63}$")
    private val invalidPointerEscape = Regex("~(?![01])")

    val prompt = """
        For a material to save, a preparation checklist, or a calendar draft for the user to review,
        you can offer one native task card. Output the following JSON structure in a fenced ```a2ui block.
        {"version":"1.0","createSurface":{"surfaceId":"task","catalogId":"$CATALOG","components":[{"id":"root","component":"Checklist","title":"Preparation","items":["Check the venue"]}]}}
        Other root components: Material with title and body; CalendarReview with title, start and optional end
        (local YYYY-MM-DDTHH:mm) and location; Approval with kind material, checklist, or calendar and the same fields.
        Use the user's language for titles and content. Creating the card proposes content for review.
        Leave unknown dates in the conversation. Report a draft as saved only after the user confirms in the app.
    """.trimIndent()

    fun parse(input: String): NativeTaskCardResult {
        if (input.length !in 1..MAX_INPUT || !hasBoundedDepth(input)) return NativeTaskCardResult.Invalid
        return try {
            val surfaces = linkedMapOf<String, Surface>()
            val messages = envelopes(input)
            if (messages.size !in 1..MAX_MESSAGES) return NativeTaskCardResult.Invalid
            for (message in messages) {
                val envelope = message as? JsonObject ?: return NativeTaskCardResult.Invalid
                if (envelope.text("version") != "1.0") return NativeTaskCardResult.Unsupported
                val operation = envelope.entries.singleOrNull { it.key != "version" }
                    ?: return NativeTaskCardResult.Invalid
                if (operation.key !in setOf("createSurface", "updateComponents", "updateDataModel", "deleteSurface")) {
                    return NativeTaskCardResult.Unsupported
                }
                val payload = operation.value as? JsonObject ?: return NativeTaskCardResult.Invalid
                val id = requireNotNull(payload.text("surfaceId")?.takeIf(surfaceIdentifier::matches))
                when (operation.key) {
                    "createSurface" -> {
                        require(id !in surfaces && surfaces.size < MAX_SURFACES)
                        val catalog = payload["catalogId"]?.let { requireNotNull(it.asText()) }
                        if ((catalog != null && catalog !in setOf(BASIC_CATALOG, CATALOG)) ||
                            (payload["sendDataModel"] != null && payload["sendDataModel"] != JsonPrimitive(false))
                        ) {
                            return NativeTaskCardResult.Unsupported
                        }
                        val data = payload["dataModel"]?.let { requireNotNull(it as? JsonObject) } ?: JsonObject(emptyMap())
                        val surface = Surface(catalog, data)
                        payload["components"]?.let(surface::update)
                        surfaces[id] = surface
                    }
                    "updateComponents" -> requireNotNull(surfaces[id]).update(requireNotNull(payload["components"]))
                    "updateDataModel" -> {
                        val surface = requireNotNull(surfaces[id])
                        val path = pointer(payload.text("path") ?: "/")
                        surface.data = requireNotNull(
                            replaceData(surface.data, path, 0, requireNotNull(payload["value"])) as? JsonObject,
                        )
                    }
                    "deleteSurface" -> requireNotNull(surfaces.remove(id))
                    else -> return NativeTaskCardResult.Unsupported
                }
            }
            NativeTaskCardResult.Ready(
                surfaces.map { (id, surface) ->
                    NativeTaskSurface(id, surface.node("root", mutableSetOf()))
                },
            )
        } catch (error: IllegalArgumentException) {
            NativeTaskCardResult.Invalid
        }
    }

    private fun envelopes(input: String): List<JsonElement> {
        val whole = try {
            Json.parseToJsonElement(input)
        } catch (error: IllegalArgumentException) {
            // A line-delimited stream can have several valid messages with no outer array.
            return input.lineSequence().filter(String::isNotBlank).take(MAX_MESSAGES + 1).map(Json::parseToJsonElement).toList()
        }
        return if (whole is JsonArray) whole else listOf(whole)
    }

    private class Surface(val catalog: String?, var data: JsonObject) {
        val components = linkedMapOf<String, JsonObject>()

        fun update(value: JsonElement) {
            val batch = requireNotNull(value as? JsonArray)
            require(batch.size <= MAX_COMPONENTS)
            val ids = mutableSetOf<String>()
            for (element in batch) {
                val component = requireNotNull(element as? JsonObject)
                val id = requireNotNull(component.text("id")?.takeIf(componentIdentifier::matches))
                require(ids.add(id))
                components[id] = component
            }
            require(components.size <= MAX_COMPONENTS)
        }

        fun node(id: String, visited: MutableSet<String>, depth: Int = 0): NativeTaskNode {
            if (depth >= MAX_DEPTH || !visited.add(id)) return NativeTaskNode.Unavailable
            val component = components[id] ?: return NativeTaskNode.Unavailable
            val catalogId = if (component["@catalogId"] == null) catalog else component.text("@catalogId")
            if (catalogId !in setOf(BASIC_CATALOG, CATALOG) || component["@checks"] != null ||
                (component["@accessibility"] as? JsonObject)?.get("hidden") == JsonPrimitive(true) ||
                component["disabled"] != null && resolve(component["disabled"]) != JsonPrimitive(false) ||
                component["enabled"] != null && resolve(component["enabled"]) != JsonPrimitive(true)
            ) {
                return NativeTaskNode.Unavailable
            }
            return when (component.text("component")) {
                "Text" -> string(component["text"], 2_400)?.let { NativeTaskNode.Text(it) } ?: NativeTaskNode.Unavailable
                "Column" -> children(component["children"], visited, depth, NativeTaskNode.Group.Layout.COLUMN)
                "Row" -> children(component["children"], visited, depth, NativeTaskNode.Group.Layout.ROW)
                "Card" -> {
                    val child = component.text("child") ?: return NativeTaskNode.Unavailable
                    NativeTaskNode.Group(listOf(node(child, visited, depth + 1)), NativeTaskNode.Group.Layout.CARD)
                }
                "Button" -> if (catalogId == CATALOG) button(id, component) else NativeTaskNode.Unavailable
                "Material", "Checklist", "CalendarReview", "Approval" -> {
                    if (catalogId != CATALOG) return NativeTaskNode.Unavailable
                    val approval = component.text("component") == "Approval"
                    val kind = when (component.text("component")) {
                        "Material" -> NativeTaskKind.MATERIAL
                        "Checklist" -> NativeTaskKind.CHECKLIST
                        "CalendarReview" -> NativeTaskKind.CALENDAR
                        else -> kind(component.text("kind")) ?: return NativeTaskNode.Unavailable
                    }
                    proposal(id, kind, component, approval)
                }
                else -> NativeTaskNode.Unavailable
            }
        }

        private fun children(
            value: JsonElement?,
            visited: MutableSet<String>,
            depth: Int,
            layout: NativeTaskNode.Group.Layout,
        ): NativeTaskNode {
            val ids = value as? JsonArray ?: return NativeTaskNode.Unavailable
            if (ids.size !in 1..MAX_COMPONENTS) return NativeTaskNode.Unavailable
            return NativeTaskNode.Group(
                ids.map { entry ->
                    val id = entry.asText() ?: return@map NativeTaskNode.Unavailable
                    node(id, visited, depth + 1)
                },
                layout,
            )
        }

        private fun button(id: String, component: JsonObject): NativeTaskNode {
            val action = component["action"] as? JsonObject ?: return NativeTaskNode.Unavailable
            val event = action["event"] as? JsonObject ?: return NativeTaskNode.Unavailable
            if (action.size != 1) return NativeTaskNode.Unavailable
            val context = event["context"] as? JsonObject ?: return NativeTaskNode.Unavailable
            val name = event.text("name")
            val kind = when (name) {
                "save_material" -> NativeTaskKind.MATERIAL
                "save_checklist" -> NativeTaskKind.CHECKLIST
                "review_calendar" -> NativeTaskKind.CALENDAR
                "approve_draft" -> kind(string(context["kind"], 24)) ?: return NativeTaskNode.Unavailable
                else -> return NativeTaskNode.Unavailable
            }
            return proposal(id, kind, context, name == "approve_draft")
        }

        private fun proposal(id: String, kind: NativeTaskKind, fields: JsonObject, approval: Boolean): NativeTaskNode {
            val title = string(fields["title"], 160) ?: return NativeTaskNode.Unavailable
            val body = string(fields["body"], 2_400).orEmpty()
            val draft = when (kind) {
                NativeTaskKind.MATERIAL -> {
                    if (body.isEmpty()) return NativeTaskNode.Unavailable
                    QuickTaskDraft(title = title)
                }
                NativeTaskKind.CHECKLIST -> {
                    val rows = resolve(fields["items"]) as? JsonArray ?: return NativeTaskNode.Unavailable
                    if (rows.size !in 1..QuickTaskDrafts.MAX_ITEMS) return NativeTaskNode.Unavailable
                    val items = rows.map { string(it, QuickTaskDrafts.ITEM_LIMIT) ?: return NativeTaskNode.Unavailable }
                    QuickTaskDraft(title = title, items = items.distinct())
                }
                NativeTaskKind.CALENDAR -> {
                    val start = localDateTime(string(fields["start"], 24)) ?: return NativeTaskNode.Unavailable
                    val end = if (fields["end"] == null || fields["end"] == JsonNull) {
                        null
                    } else {
                        localDateTime(string(fields["end"], 24))?.takeIf { it > start } ?: return NativeTaskNode.Unavailable
                    }
                    QuickTaskDraft(
                        title = title,
                        whenText = start.toString(),
                        endText = end?.toString().orEmpty(),
                        location = string(fields["location"], 240).orEmpty(),
                    )
                }
            }
            val candidate = NativeTaskProposal(id, kind, title, body, draft, approval)
            return if (candidate.materialText.length <= QuickTaskDrafts.SOURCE_LIMIT) {
                NativeTaskNode.Proposal(candidate)
            } else {
                NativeTaskNode.Unavailable
            }
        }

        private fun string(value: JsonElement?, limit: Int): String? = resolve(value).asText()?.trim()?.takeIf {
            it.length in 1..limit && it.none { char -> char.isISOControl() && char != '\n' && char != '\t' }
        }

        private fun resolve(value: JsonElement?): JsonElement? {
            if (value !is JsonObject) return value
            val path = value.text("@path")
            if (value.size != 1 || path == null || !path.startsWith('/')) return null
            var parent: JsonElement? = data
            for (key in pointer(path)) {
                parent = when (val container = parent) {
                    is JsonObject -> container[key]
                    is JsonArray -> key.toIntOrNull()?.let(container::getOrNull)
                    else -> return null
                }
            }
            return parent
        }
    }

    private fun kind(value: String?): NativeTaskKind? = when (value) {
        "material" -> NativeTaskKind.MATERIAL
        "checklist" -> NativeTaskKind.CHECKLIST
        "calendar" -> NativeTaskKind.CALENDAR
        else -> null
    }

    private fun localDateTime(text: String?): LocalDateTime? {
        if (text == null) return null
        return try {
            LocalDateTime.parse(text.replace(' ', 'T'))
        } catch (error: java.time.format.DateTimeParseException) {
            null
        }
    }

    private fun pointer(path: String): List<String> {
        if (path == "/" || path.isEmpty()) return emptyList()
        require(path.startsWith('/') && path.length <= 512)
        val keys = path.substring(1).split('/')
        require(keys.size <= MAX_DEPTH)
        require(keys.none(invalidPointerEscape::containsMatchIn))
        return keys.map { it.replace("~1", "/").replace("~0", "~") }
    }

    private fun replaceData(parent: JsonElement?, keys: List<String>, position: Int, value: JsonElement): JsonElement {
        if (position == keys.size) return value
        val key = keys[position]
        if (parent is JsonArray) {
            val index = requireNotNull(key.toIntOrNull()).also { require(it in parent.indices) }
            return JsonArray(parent.toMutableList().apply { this[index] = replaceData(parent[index], keys, position + 1, value) })
        }
        require(parent == null || parent is JsonObject)
        val entries = parent.orEmpty().toMutableMap()
        if (value == JsonNull && position == keys.lastIndex) {
            entries.remove(key)
        } else {
            entries[key] = replaceData(entries[key], keys, position + 1, value)
        }
        return JsonObject(entries)
    }

    private fun JsonObject.text(key: String): String? = get(key).asText()

    private fun JsonElement?.asText(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

    private fun hasBoundedDepth(value: String): Boolean {
        var depth = 0
        var quoted = false
        var escaped = false
        for (char in value) {
            when {
                escaped -> escaped = false
                quoted && char == '\\' -> escaped = true
                char == '"' -> quoted = !quoted
                quoted -> Unit
                char == '{' || char == '[' -> if (++depth > MAX_DEPTH) return false
                char == '}' || char == ']' -> if (--depth < 0) return false
            }
        }
        return depth == 0 && !quoted
    }
}
