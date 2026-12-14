package io.zer0.muse.ui.agentbot

import android.os.SystemClock
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.SupportSQLiteStatement
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import java.util.ArrayDeque
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

internal class BotLiveTimingDatabase(private val readFollowUpSpace: Boolean) : SupportSQLiteOpenHelper.Factory {
    internal class Target(val session: String, val role: String, val body: String) {
        val commit = AtomicReference<Commit>()
        val duplicateCommits = AtomicInteger()
        val rejectBeforeCommit = AtomicBoolean()
        val followUpStart = AtomicLong()
        val followUpEnd = AtomicLong()
        val followUpFinished = CountDownLatch(1)
    }

    internal class Commit(val messageId: String, val at: Long)

    private class Pending(val target: Target, val messageId: String) {
        fun record(at: Long) {
            if (!target.commit.compareAndSet(null, Commit(messageId, at))) target.duplicateCommits.incrementAndGet()
        }
    }

    private class Transaction {
        var successful = false
        var childRolledBack = false
        val writes = mutableListOf<Pending>()
    }

    val target = AtomicReference<Target>()

    suspend fun observeFollowUp(messageId: String, readSpace: suspend () -> String) {
        val active = target.get()?.takeIf { it.commit.get()?.messageId == messageId }
        active?.followUpStart?.set(SystemClock.elapsedRealtimeNanos())
        try {
            if (readFollowUpSpace) readSpace()
        } finally {
            active?.followUpEnd?.set(SystemClock.elapsedRealtimeNanos())
            active?.followUpFinished?.countDown()
        }
    }

    override fun create(configuration: SupportSQLiteOpenHelper.Configuration): SupportSQLiteOpenHelper {
        val helper = FrameworkSQLiteOpenHelperFactory().create(configuration)
        return object : SupportSQLiteOpenHelper by helper {
            override val writableDatabase: SupportSQLiteDatabase get() = TimedConnection(helper.writableDatabase)
            override val readableDatabase: SupportSQLiteDatabase get() = TimedConnection(helper.readableDatabase)
        }
    }

    // Room may obtain multiple wrapper instances for the same thread-bound transaction.
    private val transactions = ThreadLocal.withInitial { ArrayDeque<Transaction>() }
    private fun transactionStack() = checkNotNull(transactions.get())

    private inner class TimedConnection(private val database: SupportSQLiteDatabase) : SupportSQLiteDatabase by database {
        override fun beginTransaction() {
            database.beginTransaction()
            transactionStack().addLast(Transaction())
        }

        override fun beginTransactionNonExclusive() {
            database.beginTransactionNonExclusive()
            transactionStack().addLast(Transaction())
        }

        override fun beginTransactionReadOnly() {
            database.beginTransactionReadOnly()
            transactionStack().addLast(Transaction())
        }

        override fun setTransactionSuccessful() {
            database.setTransactionSuccessful()
            transactionStack().peekLast()?.successful = true
        }

        override fun endTransaction() {
            val stack = transactionStack()
            val ended = stack.pollLast()
            database.endTransaction()
            if (ended == null) return
            val parent = stack.peekLast()
            if (!ended.successful || ended.childRolledBack) {
                if (parent != null) parent.childRolledBack = true
                return
            }
            if (parent != null) {
                parent.writes.addAll(ended.writes)
            } else if (ended.writes.isNotEmpty() && !database.inTransaction()) {
                val at = SystemClock.elapsedRealtimeNanos()
                ended.writes.forEach { it.record(at) }
            }
        }

        override fun compileStatement(sql: String): SupportSQLiteStatement {
            val statement = database.compileStatement(sql)
            // Track the generated message insert by named columns, leaving other SQL on the stock path.
            val insert = MESSAGE_INSERT.find(sql) ?: return statement
            val columns = insert.groupValues[1].split(',').map { it.trim().trim('`', '"') }
            val idColumn = columns.indexOf("id") + 1
            val sessionColumn = columns.indexOf("sessionId") + 1
            val roleColumn = columns.indexOf("role") + 1
            val bodyColumn = columns.indexOf("content") + 1
            if (minOf(idColumn, sessionColumn, roleColumn, bodyColumn) == 0) return statement
            return object : SupportSQLiteStatement by statement {
                private var id: String? = null
                private var session: String? = null
                private var role: String? = null
                private var body: String? = null

                override fun bindString(index: Int, value: String) {
                    statement.bindString(index, value)
                    when (index) {
                        idColumn -> id = value
                        sessionColumn -> session = value
                        roleColumn -> role = value
                        bodyColumn -> body = value
                    }
                }

                override fun clearBindings() {
                    statement.clearBindings()
                    id = null
                    session = null
                    role = null
                    body = null
                }

                private fun observeSuccessfulWrite() {
                    val active = target.get() ?: return
                    val messageId = id ?: return
                    if (session != active.session || role != active.role || body != active.body) return
                    check(!active.rejectBeforeCommit.getAndSet(false)) { "Injected failure before the input transaction committed" }
                    // Only an outer Room commit can satisfy the timing sample.
                    transactionStack().peekLast()?.writes?.add(Pending(active, messageId))
                }

                override fun execute() {
                    statement.execute()
                    observeSuccessfulWrite()
                }

                override fun executeInsert(): Long = statement.executeInsert().also { rowId ->
                    if (rowId != -1L) observeSuccessfulWrite()
                }

                override fun executeUpdateDelete(): Int = statement.executeUpdateDelete().also { changed ->
                    if (changed == 1) observeSuccessfulWrite()
                }
            }
        }
    }

    private companion object {
        val MESSAGE_INSERT = Regex("^INSERT(?: OR \\w+)? INTO [`\"]?messages[`\"]?\\s*\\(([^)]+)\\)", RegexOption.IGNORE_CASE)
    }
}
