package io.zer0.muse.tools

import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.chat.PendingToolCallStore
import io.zer0.muse.data.AtomicFileStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.concurrent.ConcurrentHashMap

/**
 * Action fingerprints outlive individual recovery batches. The raw arguments, provider call
 * IDs and result text never enter this file. Only the dispatching attempt may close its row.
 */
internal object TaskActionJournal {
    internal enum class Phase { INTENT, DISPATCHED, UNKNOWN, RECEIVED }

    private const val LIMIT = "limited"
    private val lock = Mutex()

    // A new limit and executor entry compete for the same one-shot permission. Do not
    // hold the file mutex over a host callback, which may itself register a new limit.
    private val pendingEntry = ConcurrentHashMap<String, Claim>()

    fun enter(claim: Claim): Boolean = pendingEntry.remove(claim.owner, claim)

    internal data class Claim(val owner: String, val action: String, val attempt: String)

    suspend fun inspect(claim: Claim, limited: Boolean): String? {
        if (limited) pendingEntry.remove(claim.owner)
        return update(claim, write = limited) { rows ->
            if (limited) {
                pendingEntry.remove(claim.owner)
                rows[LIMIT] = "1"
            }
            blocked(rows, claim)
        }
    }

    suspend fun reserve(claim: Claim): String? = update(claim, write = true) { rows ->
        blocked(rows, claim) ?: run {
            // An INTENT has not crossed the dispatch barrier. Replacing it fences
            // even a still-running old attempt, since advance compares the attempt ID.
            rows.entries.removeAll { it.value.startsWith(Phase.INTENT.name + ":") }
            rows[claim.action] = claim.value(Phase.INTENT)
            null
        }
    }

    private fun blocked(rows: Map<String, String>, claim: Claim): String? = when {
        LIMIT in rows -> TaskActionPolicy.RESTRICTED
        rows.values.any { !it.startsWith("RECEIVED:") && !it.startsWith("INTENT:") } -> TaskActionPolicy.UNVERIFIED
        rows[claim.action]?.startsWith("RECEIVED:") == true -> TaskActionPolicy.ALREADY_SENT
        else -> null
    }

    suspend fun withdraw(claim: Claim): String? = update(claim, write = true) { rows ->
        pendingEntry.remove(claim.owner, claim)
        if (rows[claim.action] == claim.value(Phase.DISPATCHED) || rows[claim.action] == claim.value(Phase.INTENT)) {
            rows.remove(claim.action)
            null
        } else {
            TaskActionPolicy.UNVERIFIED
        }
    }

    suspend fun advance(claim: Claim, from: Phase, to: Phase): Boolean =
        update(claim, write = true) { rows ->
            if (rows[claim.action] != claim.value(from) || from == Phase.INTENT && LIMIT in rows) {
                TaskActionPolicy.UNVERIFIED
            } else {
                if (to == Phase.DISPATCHED) pendingEntry[claim.owner] = claim
                else pendingEntry.remove(claim.owner, claim)
                rows[claim.action] = claim.value(to)
                null
            }
        } == null

    private fun Claim.value(phase: Phase) = phase.name + ":" + attempt

    private suspend fun update(
        claim: Claim,
        write: Boolean,
        change: (MutableMap<String, String>) -> String?,
    ): String? =
        withContext(Dispatchers.IO) {
            lock.withLock {
                val result = resultOf {
                    val file = PendingToolCallStore.actionFile(claim.owner)
                    val cipher = PendingToolCallStore.persistenceCipher
                    val rows = if (!java.nio.file.Files.notExists(file.toPath())) {
                        val encrypted = file.readText()
                        val data = checkNotNull(cipher.decryptOrNull(encrypted))
                        check(data != encrypted && data.startsWith(claim.owner))
                        Json.parseToJsonElement(data.removePrefix(claim.owner)).jsonObject
                            .mapValues { it.value.jsonPrimitive.content }.toMutableMap()
                    } else {
                        mutableMapOf()
                    }
                    val refusal = change(rows)
                    if (write && (refusal == null || refusal == TaskActionPolicy.RESTRICTED)) {
                        val data = claim.owner + JsonObject(rows.mapValues { JsonPrimitive(it.value) })
                        val encrypted = cipher.encrypt(data)
                        check(encrypted.isNotBlank() && encrypted != data)
                        AtomicFileStore.writeText(file, encrypted)
                    }
                    refusal.orEmpty()
                }.onError { _, _ ->
                    Logger.w("TaskAction", "Unable to verify action record. Replay disabled.")
                }.getOrNull()
                (result ?: TaskActionPolicy.UNVERIFIED).ifEmpty { null }
            }
        }
}
