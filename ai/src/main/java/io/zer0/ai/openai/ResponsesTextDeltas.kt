package io.zer0.ai.openai

/** Reconcile final text snapshots with the exact prefixes already delivered. */
internal class ResponsesTextDeltas(private val emit: (String) -> Unit) {
    private val parts = mutableMapOf<Pair<Int, Int>, StringBuilder>()
    private val delivered = StringBuilder()

    fun delta(outputIndex: Int?, contentIndex: Int?, value: String?) {
        if (value.isNullOrEmpty()) return
        parts.getOrPut((outputIndex ?: 0) to (contentIndex ?: 0)) { StringBuilder() }.append(value)
        delivered.append(value)
        emit(value)
    }

    fun finishPart(outputIndex: Int?, contentIndex: Int?, snapshot: String?) {
        if (snapshot == null) return
        val prefix = parts[(outputIndex ?: 0) to (contentIndex ?: 0)]?.toString().orEmpty()
        if (snapshot.startsWith(prefix)) delta(outputIndex, contentIndex, snapshot.substring(prefix.length))
    }

    fun finishResponse(snapshot: String) {
        val prefix = delivered.toString()
        if (snapshot.startsWith(prefix) && snapshot.length > prefix.length) emit(snapshot.substring(prefix.length))
    }
}
