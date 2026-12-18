package io.zer0.muse.data.plugin

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal class ToolPkgWindows {
    data class Permission(val owner: String, val identity: String, val label: String)

    data class Window(
        val owner: String,
        val identity: String,
        val label: String,
        val id: String,
        val screen: JsonObject,
        val options: JsonObject,
        val revision: Int,
        val visible: Boolean = true,
        val system: Boolean = false,
        val instance: Int = revision,
        val contentRevision: Int = revision,
        val source: String? = null,
    ) {
        fun info() = buildJsonObject {
            put("id", id)
            put("route", screen.string("route"))
            put("visible", visible)
            put("options", options)
        }
    }

    private val state = MutableStateFlow<List<Window>>(emptyList())
    val windows = state.asStateFlow()
    private var serial = 0
    private var active = false
    private val grants = MutableStateFlow<Set<Permission>>(emptySet())
    val systemGrants = grants.asStateFlow()
    private val prompt = MutableStateFlow<Permission?>(null)
    val permissionRequest = prompt.asStateFlow()
    var systemAvailable: () -> Boolean = { false }
    var present: (List<Window>) -> Unit = {}

    fun request(permission: Permission) {
        check(active) { "Open Mulin before requesting overlay access" }
        check(prompt.compareAndSet(null, permission)) { "An overlay request is already open" }
    }

    fun dismiss(permission: Permission) {
        prompt.compareAndSet(permission, null)
    }

    fun authorize(permission: Permission) {
        check(systemAvailable()) { "Android overlay permission required" }
        grants.value += permission
        dismiss(permission)
    }

    fun revoke(permission: Permission) {
        grants.value -= permission
        retain { !it.system || it.owner != permission.owner || it.identity != permission.identity }
    }

    fun retainPermissions(allowed: (Permission) -> Boolean) {
        grants.value = grants.value.filter(allowed).toSet()
        retain { item -> !item.system || grants.value.any { it.owner == item.owner && it.identity == item.identity } }
    }

    @Synchronized
    fun attach(value: Boolean) {
        active = value
    }

    @Synchronized
    fun retain(allowed: (Window) -> Boolean) {
        val next = state.value.filter(allowed)
        if (next != state.value) publish(next)
    }

    @Synchronized
    fun close(item: Window) {
        retain { it.instance != item.instance }
    }

    @Synchronized
    fun update(item: Window, screen: JsonObject): Boolean {
        val current = state.value.firstOrNull { it.instance == item.instance && it.visible } ?: return false
        if (current.contentRevision != item.contentRevision) return false
        if (screen.bool("closed")) {
            close(current)
        } else {
            replace(current.copy(screen = validated(screen), revision = ++serial, contentRevision = serial))
        }
        return true
    }

    @Synchronized
    fun active(item: Window): Boolean = state.value.any {
        it.instance == item.instance && it.visible && it.contentRevision == item.contentRevision
    }

    private fun replace(item: Window): JsonElement {
        val list = state.value
        val key = list.indexOfFirst { it.owner == item.owner && it.identity == item.identity && it.id == item.id && it.source == item.source }
        publish(if (key < 0) list + item else list.toMutableList().apply { this[key] = item })
        return item.info()
    }

    private fun publish(next: List<Window>) {
        check(next.count { it.system && it.visible } <= 2) { "Only two system floating windows can be shown at once" }
        val previous = state.value
        try {
            present(next)
        } catch (failure: RuntimeException) {
            try {
                present(previous)
            } catch (rollback: RuntimeException) {
                failure.addSuppressed(rollback)
                state.value = previous.filterNot { it.system }
                present(emptyList())
            }
            throw failure
        }
        state.value = next
    }

    @Synchronized
    fun drag(item: Window, x: Int, y: Int) {
        val current = state.value.firstOrNull { it.instance == item.instance } ?: return
        val options = JsonObject(current.options + mapOf("x" to JsonPrimitive(x), "y" to JsonPrimitive(y)))
        replace(current.copy(options = options, revision = ++serial))
    }

    private fun validated(screen: JsonObject): JsonObject {
        require(!screen.string("route").isNullOrBlank() && screen["tree"] is JsonObject && screen["state"] is JsonObject)
        require(screen.toString().length <= 256 * 1024)
        return screen
    }

    private fun settings(args: JsonObject, previous: JsonObject? = null): JsonObject = buildJsonObject {
        previous?.forEach { (key, value) -> put(key, value) }
        (args["options"] as? JsonObject)?.forEach { (key, value) ->
            when (key) {
                "width", "height", "x", "y" -> {
                    val v = requireNotNull((value as? JsonPrimitive)?.content?.toDoubleOrNull()).also { require(it.isFinite()) }
                    if (key in setOf("width", "height")) require(v in 16.0..4096.0)
                    put(key, v.coerceIn(-4096.0, 4096.0).toInt())
                }
                "focusable", "draggable", "alwaysOnTop" -> {
                    require(value == JsonPrimitive(true) || value == JsonPrimitive(false))
                    put(key, value)
                }
                "clickThrough" -> require(value == JsonPrimitive(false)) { "Click-through unavailable" }
                else -> error("Unsupported window option: $key")
            }
        }
    }

    @Synchronized
    fun handle(permission: Permission, args: JsonObject, uiEvent: Boolean, source: String? = null): JsonElement {
        val (owner, identity, label) = permission
        val system = permission in grants.value && systemAvailable()
        if (!system && permission in grants.value) revoke(permission)
        val owned = state.value.filter { it.owner == owner && it.identity == identity }
        val mine = owned.filter { it.source == source }
        val action = args.string("action")
        when (action) {
            "capabilities" -> return buildJsonObject {
                put("scope", if (system) "system" else "application")
                put("systemOverlay", system)
                put("applicationOverlay", true)
                put("supported", true)
                put("permissionGranted", system)
                put("positioning", true)
                put("alwaysOnTop", true)
                put("focusable", true)
                put("clickThrough", false)
            }
            "requestPermission" -> {
                if (!system) {
                    check(uiEvent) { "Request overlay access from a plugin page" }
                    request(permission)
                }
                return JsonPrimitive(system)
            }
            "list" -> return buildJsonArray { mine.forEach { add(it.info()) } }
        }
        val id = requireNotNull(args.string("id")).trim()
        require(id.length in 1..128 && id.none(Char::isISOControl))
        val old = mine.singleOrNull { it.id == id }
        if (action == "open") {
            check(active) { "Open Mulin before displaying a window" }
            require(old == null && owned.size < 4 && state.value.size < 8) { "Duplicate id or too many windows" }
            val options = settings(
                args,
                buildJsonObject {
                    put("alwaysOnTop", true)
                    put("focusable", false)
                    put("draggable", false)
                    put("clickThrough", false)
                },
            )
            return replace(
                Window(
                    owner, identity, label, id, validated(requireNotNull(args["screen"] as? JsonObject)),
                    options, ++serial, system = system && options.bool("alwaysOnTop"), source = source,
                ),
            )
        }
        requireNotNull(old) { "Unknown window" }
        return when (action) {
            "snapshot" -> JsonObject(old.screen + ("revision" to JsonPrimitive(old.revision)))
            "update" -> {
                check(old.revision == args.int("revision")) { "Window changed" }
                val screen = validated(requireNotNull(args["screen"] as? JsonObject))
                check(old.screen["route"] == screen["route"] && old.screen["page"] == screen["page"])
                val options = settings(args, old.options)
                replace(
                    old.copy(
                        options = options,
                        screen = screen,
                        revision = ++serial,
                        contentRevision = serial,
                        system = system && options.bool("alwaysOnTop"),
                    ),
                )
            }
            "show", "hide" -> {
                val visible = action == "show"
                if (old.visible == visible) {
                    old.info()
                } else {
                    replace(old.copy(visible = visible, revision = ++serial, contentRevision = serial))
                }
            }
            "close" -> {
                close(old)
                JsonPrimitive(true)
            }
            else -> error("Unknown window operation")
        }
    }
}
