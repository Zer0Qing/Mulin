package io.zer0.muse.data.plugin

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.UUID
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * One user-selected page. The Android binding confines this state to Main and owns
 * the actual controls and the approval buttons.
 */
internal class ToolPkgNativeTarget(
    val identity: ToolPkgIdentity,
    private val packageName: String,
    private val activityName: String,
    private val isVisible: () -> Boolean,
    private val controls: () -> List<Control>,
    private val click: (Int) -> Boolean,
    private val scroll: (Int) -> Boolean,
) {
    data class Control(val index: Int, val label: String)
    enum class Operation { READ, CLICK, UP, DOWN }
    data class Prompt(val operation: Operation, val control: Control?)
    private data class Pending(val prompt: Prompt, val answer: CompletableDeferred<Boolean>)
    private data class Observation(
        val invocation: String,
        val version: String,
        val controls: Map<String, Control>,
    )

    class Origin(val target: ToolPkgNativeTarget) : AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<Origin>
    }

    private var stopped = false
    private var revision = 0L
    private var observation: Observation? = null
    private var pending: Pending? = null
    private val promptState = MutableStateFlow<Prompt?>(null)
    val prompt = promptState.asStateFlow()

    fun answer(expected: Prompt, approved: Boolean) {
        val active = pending ?: return
        if (active.prompt === expected) active.answer.complete(approved && current())
    }

    fun invalidate() {
        revision++
        observation = null
        pending?.answer?.complete(false)
    }

    fun stop() {
        stopped = true
        invalidate()
    }

    fun current() = !stopped && isVisible()

    fun end(invocation: String) {
        if (observation?.invocation == invocation) observation = null
    }

    suspend fun perform(invocation: String, request: JsonObject, recheck: suspend () -> Unit): JsonObject {
        require(current()) { "Native test page is no longer visible" }
        check(pending == null) { "A UI approval is already pending" }
        val operation = when (request.string("op")) {
            "read" -> Operation.READ
            "click" -> Operation.CLICK
            "up" -> Operation.UP
            "down" -> Operation.DOWN
            else -> error("Unsupported UI operation")
        }
        val keys = when (operation) {
            Operation.READ -> setOf("op")
            Operation.CLICK -> setOf("op", "version", "node")
            Operation.UP, Operation.DOWN -> setOf("op", "version")
        }
        require(request.keys == keys) { "Invalid UI request fields" }
        val seen = observation
        val observedRevision = revision
        val visible = controls()
        require(visible.isNotEmpty()) { "The selected test controls are outside the viewport" }
        val target = if (operation == Operation.READ) null else {
            require(seen != null && seen.invocation == invocation && seen.version == request.string("version") &&
                seen.controls.values.toList() == visible) { "UI observation is stale or belongs to a different call" }
            if (operation == Operation.CLICK) {
                requireNotNull(seen.controls[request.string("node")]) { "UI node was not observed in this page" }
            } else null // Scrolling is bound to the observed viewport.
        }
        observation = null
        val record = Pending(Prompt(operation, target), CompletableDeferred())
        pending = record
        promptState.value = record.prompt
        try {
            check(withTimeoutOrNull(APPROVAL_MS) { record.answer.await() } == true) { "UI operation was not approved" }
            recheck()
            currentCoroutineContext().ensureActive()
            check(current() && revision == observedRevision && observation == null) { "UI observation was invalidated" }
            check(controls() == visible) { "Visible test controls changed during approval" }
            return when (operation) {
                Operation.READ -> observe(invocation, visible)
                Operation.CLICK -> {
                    val selected = requireNotNull(target)
                    check(click(selected.index)) { "The visible control could not be activated" }
                    receipt("click", selected.label, selected.index)
                }
                Operation.UP, Operation.DOWN -> {
                    val direction = if (operation == Operation.UP) -1 else 1
                    check(scroll(direction)) { "The viewport cannot scroll farther in that direction" }
                    receipt("scroll", operation.name.lowercase(), null)
                }
            }
        } finally {
            pending = null
            promptState.value = null
        }
    }

    private fun observe(invocation: String, visible: List<Control>): JsonObject {
        val handles = visible.associateBy { UUID.randomUUID().toString() }
        val version = UUID.randomUUID().toString()
        observation = Observation(invocation, version, handles)
        return buildJsonObject {
            put("version", version)
            put("packageName", packageName)
            put("activityName", activityName)
            put("uiElements", buildJsonObject {
                put("className", "List")
                put("children", JsonArray(handles.map { (handle, control) ->
                    buildJsonObject {
                        put("className", "Button")
                        put("text", control.label)
                        put("resourceId", resourceId(control.index))
                        put("isClickable", true)
                        put("handle", handle)
                    }
                }))
            })
        }
    }

    private fun receipt(kind: String, description: String, index: Int?): JsonObject = buildJsonObject {
        put("actionType", kind)
        put("actionDescription", description)
        put("observationValid", false)
        if (index != null) put("elementId", resourceId(index))
    }

    private fun resourceId(index: Int) = "mulin:id/test_control_${index + 1}"

    private companion object {
        const val APPROVAL_MS = 15_000L
    }
}
