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

    suspend fun save(update: Ui107WebUpdate, stillAllowed: () -> Boolean): Boolean =
        appendUpdates(listOf(update), stillAllowed) >= 0

    /**
     * 按稳定 URL 去重追加多批资讯，保留按发布时间与核对时间倒序的稳定顺序，不覆盖同话题其他不同 URL 资讯。
     * 返回实际新增/更新条数；被拒绝写入返回 -1。
     */
    suspend fun appendUpdates(items: List<Ui107WebUpdate>, stillAllowed: () -> Boolean): Int = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (!stillAllowed()) return@withLock -1
            if (items.isEmpty()) return@withLock 0
            val current = readLocked()
            val merged = mergeWebUpdates(current.updates, items)
            val existingUrls = current.updates.mapTo(mutableSetOf()) { it.url }
            val added = items.count { it.url !in existingUrls }
            if (merged == current.updates) return@withLock 0
            if (writeLocked(current.copy(updates = merged), stillAllowed)) added else -1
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

private const val MAX_WEB_LEDGER_UPDATES = 200

internal fun mergeWebUpdates(
    existing: List<Ui107WebUpdate>,
    incoming: List<Ui107WebUpdate>,
): List<Ui107WebUpdate> {
    val byUrl = LinkedHashMap<String, Ui107WebUpdate>()
    for (item in existing) {
        val current = byUrl[item.url]
        if (current == null || item.checkedAt >= current.checkedAt) {
            byUrl[item.url] = item
        }
    }
    for (item in incoming) {
        val current = byUrl[item.url]
        if (current == null || item.checkedAt >= current.checkedAt) {
            byUrl[item.url] = item
        }
    }
    return byUrl.values
        .sortedWith(
            compareByDescending<Ui107WebUpdate> { it.publishedOn }
                .thenByDescending { it.checkedAt }
                .thenBy { it.url },
        )
        .take(MAX_WEB_LEDGER_UPDATES)
}
