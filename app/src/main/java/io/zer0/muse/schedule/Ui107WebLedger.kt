package io.zer0.muse.schedule

import android.util.AtomicFile
import io.zer0.common.Hashing
import io.zer0.common.Logger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileNotFoundException
import java.time.LocalDate

@Serializable
internal data class Ui107WebAutoGrant(val scope: Ui107WebScope, val grant: String, val binding: String)

@Serializable
internal data class Ui107WebLedgerState(
    val day: String = "",
    val attempts: Set<String> = emptySet(),
    val updates: List<Ui107WebUpdate> = emptyList(),
    val automatic: List<Ui107WebAutoGrant> = emptyList(),
    val scheduledSlots: Set<String> = emptySet(),
)

internal enum class Ui107WebReservation { RESERVED, ALREADY_CHECKED, DAILY_LIMIT }

internal fun Ui107WebLedgerState.reserve(day: LocalDate, scope: Ui107WebScope): Pair<Ui107WebReservation, Ui107WebLedgerState> {
    val stamp = maxOf(this.day, day.toString())
    val attemptsToday = if (this.day == stamp) attempts else emptySet()
    val key = Hashing.sha256Hex(Json.encodeToString(Ui107WebScope.serializer(), scope))
    return when {
        key in attemptsToday -> Ui107WebReservation.ALREADY_CHECKED to this
        attemptsToday.size >= 2 -> Ui107WebReservation.DAILY_LIMIT to this
        else -> Ui107WebReservation.RESERVED to copy(day = stamp, attempts = attemptsToday + key)
    }
}

internal class Ui107WebLedger(file: File) {
    private val disk = AtomicFile(file)
    private val mutex = Mutex()
    private val mutable = MutableStateFlow<Ui107WebLedgerState?>(null)
    val state = mutable.asStateFlow()

    suspend fun load(): Ui107WebLedgerState = withContext(Dispatchers.IO) {
        mutex.withLock { readLocked() }
    }

    suspend fun reserve(day: LocalDate, scope: Ui107WebScope, stillAllowed: () -> Boolean): Ui107WebReservation? =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val current = readLocked()
                if (!stillAllowed()) return@withLock null
                val (result, next) = current.reserve(day, scope)
                if (result == Ui107WebReservation.RESERVED && !writeLocked(next, stillAllowed)) return@withLock null
                result
            }
        }

    suspend fun save(update: Ui107WebUpdate, stillAllowed: () -> Boolean): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (!stillAllowed()) return@withLock false
            val current = readLocked()
            writeLocked(current.copy(updates = current.updates.filterNot { it.scope == update.scope } + update), stillAllowed)
        }
    }

    suspend fun removeSource(scope: Ui107WebScope, grant: String, url: String, stillAllowed: () -> Boolean) =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val current = readLocked()
                val remaining = current.updates.filterNot { it.scope == scope && it.grant == grant && it.url == url }
                if (remaining.size != current.updates.size && stillAllowed()) {
                    writeLocked(current.copy(updates = remaining), stillAllowed)
                }
            }
        }

    suspend fun setAutomatic(scope: Ui107WebScope, grant: Ui107WebAutoGrant?, stillAllowed: () -> Boolean): Boolean =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val current = readLocked()
                if (!stillAllowed()) return@withLock false
                val next = current.copy(automatic = current.automatic.filterNot { it.scope == scope } + listOfNotNull(grant))
                writeLocked(next, stillAllowed)
            }
        }

    suspend fun claimSlot(day: LocalDate, key: String, stillAllowed: () -> Boolean): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val current = readLocked()
            if (!stillAllowed() || key in current.scheduledSlots) return@withLock false
            val today = current.scheduledSlots.filter { it.substringBefore('#') == day.toString() }.toSet()
            writeLocked(current.copy(scheduledSlots = today + key), stillAllowed)
        }
    }

    suspend fun prune(valid: (Ui107WebScope, String) -> Boolean, now: Long) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val current = readLocked()
            val updates = current.updates.filter { valid(it.scope, it.grant) && Ui107WebEvidence.isVisible(it, now) }
            val automatic = current.automatic.filter { valid(it.scope, it.grant) }
            val next = current.copy(updates = updates, automatic = automatic)
            if (next != current) writeLocked(next)
        }
    }

    private fun readLocked(): Ui107WebLedgerState {
        mutable.value?.let { return it }
        val snapshot = try {
            Json.decodeFromString(Ui107WebLedgerState.serializer(), disk.readFully().decodeToString())
        } catch (missing: FileNotFoundException) {
            if (disk.baseFile.exists()) throw missing
            Ui107WebLedgerState()
        }
        return snapshot.also { mutable.value = it }
    }

    private fun writeLocked(next: Ui107WebLedgerState, stillAllowed: () -> Boolean = { true }): Boolean {
        val stream = disk.startWrite()
        try {
            val encoded = Json.encodeToString(Ui107WebLedgerState.serializer(), next).encodeToByteArray()
            stream.write(encoded)
            stream.fd.sync()
            if (!stillAllowed()) {
                disk.failWrite(stream)
                return false
            }
            disk.finishWrite(stream)
            check(disk.readFully().contentEquals(encoded)) { "Public update transaction did not persist" }
            mutable.value = next
            return true
        } catch (error: Exception) {
            disk.failWrite(stream)
            Logger.w("Ui107WebFeed", "Could not commit the public update cache")
            throw error
        }
    }
}
