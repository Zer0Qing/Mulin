package io.zer0.muse.backup

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** Per import. Reserve completion for successful commit and recovery checks. */
internal class RestoreProgress(private val update: (Int) -> Unit) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<RestoreProgress>

    var expected = 0L
    private var last = -1

    fun part(records: Long, start: Int, end: Int) {
        if (expected > 0L) report(start + (records.coerceAtMost(expected) * (end - start) / expected).toInt())
    }

    fun report(percent: Int) {
        if (percent <= last) return
        last = percent
        update(percent)
    }
}
