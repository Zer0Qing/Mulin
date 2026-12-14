package io.zer0.ai.openai

import io.zer0.ai.core.ChatStreamEvent

/** Track one logical call across item, arguments and final response events. */
internal class ResponsesFunctionCalls(private val emit: (ChatStreamEvent.ToolCallDelta) -> Unit) {
    private val byItem = mutableMapOf<String, Call>()
    private val byCall = mutableMapOf<String, Call>()
    private var nextIndex = 0
    private var inconsistent = false

    private class Call(val index: Int) {
        var id: String? = null
        var name: String? = null
        val buffer = StringBuilder()
        var sent = false
        var finalArguments: String? = null
        var incomplete = false
    }

    fun item(item: ResponsesOutputItem, finished: Boolean) {
        if (item.type != "function_call") return
        val callId = item.callId?.takeIf { it.isNotBlank() }
        val itemId = item.id?.takeIf { it.isNotBlank() } ?: callId
        if (itemId == null) {
            inconsistent = true
            return
        }
        val existing = callId?.let(byCall::get)
        val call = byItem.getOrPut(itemId) { existing ?: Call(nextIndex++) }
        if (existing != null && call !== existing) {
            inconsistent = true
            return
        }
        if (callId != null) {
            if (call.id != null && call.id != callId) inconsistent = true
            call.id = callId
            byCall[callId] = call
        }
        item.name?.takeIf { it.isNotBlank() }?.let {
            if (call.name != null && call.name != it) inconsistent = true
            call.name = it
        }
        if (item.status in setOf("incomplete", "failed", "cancelled")) call.incomplete = true
        if (finished && item.arguments != null) {
            snapshot(call, item.arguments)
        } else {
            sendBuffered(call)
        }
    }

    fun arguments(itemId: String?, fragment: String?, finished: Boolean) {
        if (fragment == null) return
        if (itemId.isNullOrBlank()) {
            inconsistent = true
            return
        }
        val call = byItem.getOrPut(itemId) { Call(nextIndex++) }
        if (finished) {
            snapshot(call, fragment)
            return
        }
        if (fragment.isEmpty() || call.finalArguments != null) return
        call.buffer.append(fragment)
        if (call.sent) {
            emit(ChatStreamEvent.ToolCallDelta(call.index, argumentsDelta = fragment))
        } else {
            sendBuffered(call)
        }
    }

    private fun snapshot(call: Call, arguments: String) {
        if (call.sent && call.finalArguments == arguments) return
        call.finalArguments = arguments
        val changed = call.buffer.toString() != arguments
        if (changed) {
            call.buffer.clear()
            call.buffer.append(arguments)
        }
        if (changed || !call.sent) sendBuffered(call, snapshot = true)
    }

    private fun sendBuffered(call: Call, snapshot: Boolean = false) {
        val id = call.id ?: return
        val name = call.name ?: return
        if (call.incomplete || inconsistent || call.buffer.isEmpty() || (call.sent && !snapshot)) return
        emit(ChatStreamEvent.ToolCallDelta(call.index, id, name, call.buffer.toString(), isSnapshot = snapshot))
        call.sent = true
    }

    fun complete(): Boolean = !inconsistent && byItem.values.distinct().all { call ->
        call.sent && !call.incomplete && isToolArgumentObject(call.buffer.toString())
    }

    fun hasCalls(): Boolean = inconsistent || byItem.isNotEmpty()
}
