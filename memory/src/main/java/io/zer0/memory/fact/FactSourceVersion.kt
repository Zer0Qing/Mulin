package io.zer0.memory.fact

import androidx.room.withTransaction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** One clock per store partition. Tickets are never shared between captures. */
internal class FactSourceVersion {
    private var revision = 0L
    private var pending = 0

    @Synchronized
    fun current(): Long = if (pending == 0) revision else revision.inv()

    @Synchronized
    fun capture(): Ticket = Ticket(revision)

    inner class Ticket(private var expected: Long) {
        fun valid(own: Boolean): Boolean = synchronized(this@FactSourceVersion) {
            if (pending != 0 || expected != revision) return false
            if (own) checking.get()?.add(this)
            true
        }

        fun belongsTo(clock: FactSourceVersion): Boolean = clock === this@FactSourceVersion

        fun advance(clock: FactSourceVersion) {
            if (clock === this@FactSourceVersion && expected == revision) expected++
        }
    }

    @Synchronized
    fun beginCommit() {
        pending++
    }

    @Synchronized
    fun finishCommit(participants: Set<Ticket>, committed: Boolean) {
        if (committed) {
            participants.forEach { it.advance(this) }
            revision++
        }
        pending--
    }

    /** A shared read source never confers ownership of another assistant's row. */
    fun authorizes(allowed: () -> Boolean): Boolean {
        val tickets = participants(allowed) ?: return false
        if (tickets.any { !it.belongsTo(this) }) return false
        checking.get()?.addAll(tickets)
        return true
    }

    companion object {
        // Authorization is a synchronous composite predicate. Observe only the tickets
        // consulted by this invocation, never a suspending block or an entire thread.
        private val checking = ThreadLocal<MutableSet<Ticket>>()

        fun participants(allowed: () -> Boolean): Set<Ticket>? {
            val previous = checking.get()
            val tickets = mutableSetOf<Ticket>()
            checking.set(tickets)
            return try {
                tickets.takeIf { allowed() }
            } finally {
                if (previous == null) checking.remove() else checking.set(previous)
            }
        }
    }
}

/** Nested Room writes share the outer commit. Nothing escapes on rollback. */
internal class FactCommit(val store: FactStore) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<FactCommit>

    val clocks = mutableSetOf<FactSourceVersion>()
    val afterCommit = mutableListOf<() -> Unit>()
    var participants: Set<FactSourceVersion.Ticket> = emptySet()
}

internal suspend fun <T> FactStore.committing(block: suspend () -> T): T {
    val caller = currentCoroutineContext()
    val parent = caller[FactCommit]
    if (parent != null) {
        check(parent.store === this)
        return db.withTransaction { block() }
    }
    val changes = FactCommit(this)
    // Do not deliver the SQLite result to a possibly paused caller before publication.
    // During the commit itself, fail closed without waiting for that caller or advancing on rollback.
    return withContext(NonCancellable + Dispatchers.IO) {
        var pending = false
        var committed = false
        val result = try {
            db.withTransaction {
                withContext(changes + checkNotNull(caller[kotlinx.coroutines.Job])) {
                    val value = block()
                    caller.ensureActive()
                    changes.clocks.forEach { it.beginCommit() }
                    pending = true
                    value
                }
            }.also { committed = true }
        } finally {
            if (pending) changes.clocks.forEach { it.finishCommit(changes.participants, committed) }
        }
        changes.afterCommit.forEach { it() }
        result
    }
}
