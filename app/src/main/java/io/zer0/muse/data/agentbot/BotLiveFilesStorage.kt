package io.zer0.muse.data.agentbot

import android.app.KeyguardManager
import android.content.Context
import android.os.SystemClock
import androidx.room.withTransaction
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.session.MuseDb
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

internal data class BotLiveFilesFence(
    val binding: BotLiveBinding,
    val version: Long,
    val controlSequence: Long,
) {
    val scope = binding.run {
        BotLiveDeliveryScope(
            botId, originSessionId, requestMessageId, taskId, runId, revision, spaceId,
            generation, "native-task-files",
        )
    }
}

internal fun BotLiveState.fileFence() = BotLiveFilesFence(binding, stateVersion, controlSequence)

internal data class BotLiveFileHistory(val receipts: List<BotLiveDeliveryReceipt>, val hasMore: Boolean)

internal class BotLiveFilesStorage(
    private val fence: BotLiveFilesFence,
    private val expected: BotLiveDeliveryApproval? = null,
    private val permit: BotLivePermit? = null,
    private val sent: BotLiveActionReceipt? = null,
    private val isSourceCurrent: () -> Boolean = { true },
    opener: BotLiveDeliverySourceOpener = BotLiveDeliverySourceOpener { null },
) : BotLiveDeliveryAuthority {
    private val context: Context get() = BotLiveEnvironment.app
    private val index get() = File(context.noBackupFilesDir, "bot-live-files-index/${fence.scope.ownerKey()}/${fence.scope.generation}")
    val store = BotLiveDeliveryStore(context, this, opener)

    suspend fun <T> access(write: Boolean, operation: () -> T): T? = withContext(Dispatchers.IO) {
        if (!locallyCurrent(write)) return@withContext null
        if (write && sent != null && currentBotLiveDownload() != sent) return@withContext null
        botLiveFilesSafely {
            MuseDb.get(context).withTransaction {
                val ledger = BotLiveEnvironment.repository.liveLedger ?: return@withTransaction null
                if (!BotLiveEnvironment.isCurrent(fence.binding)) return@withTransaction null
                val state = ledger.get(fence.binding.taskId) ?: return@withTransaction null
                if (state.binding != fence.binding || state.revoked || state.fileFence() != fence) {
                    return@withTransaction null
                }
                if (write) {
                    if (permit != null) {
                        if (sent == null || !state.allowsFileWork() || state.unresolvedActions != 1 ||
                            !ledger.canExecute(permit) || sent !in ledger.unresolvedActions(permit.binding)
                        ) {
                            return@withTransaction null
                        }
                    } else if (!state.allowsNativeFiles() &&
                        !(state.allowsFileReview() && expected?.action.isLocalReview())
                    ) {
                        return@withTransaction null
                    }
                }
                synchronized(ProcessWriteGate) {
                    if (!locallyCurrent(write)) return@synchronized null
                    operation()
                }
            }
        }
    }

    private fun locallyCurrent(write: Boolean): Boolean {
        if (ProcessWriteGate.restoring || ProcessWriteGate.generation != fence.binding.generation ||
            fence.binding.runId.isBlank() || context.getSystemService(KeyguardManager::class.java)?.isDeviceLocked != false
        ) {
            return false
        }
        if (!write) return true
        if (!BotLiveFeatures.enabled(fence.binding.botId)) return false
        return isSourceCurrent() && (expected == null || expected.expiresAtElapsedMs > SystemClock.elapsedRealtime()) &&
            (
                permit == null || (
                    BotLiveFeatures.web(fence.binding.botId) && sent != null &&
                        sent.approvalExpiresAt > System.currentTimeMillis()
                    )
                )
    }

    override suspend fun isCurrent(approval: BotLiveDeliveryApproval): Boolean =
        approval == expected && access(write = true) { true } == true

    override suspend fun <T> withCurrent(approval: BotLiveDeliveryApproval, operation: () -> T): T? =
        if (approval == expected) access(write = true, operation) else null

    override suspend fun <T> withReadAccess(scope: BotLiveDeliveryScope, deliveryId: String, operation: () -> T): T? =
        if (scope == fence.scope && botLiveDeliveryId(deliveryId)) {
            access(write = false) {
                if (File(index, deliveryId).isFile) operation() else null
            }
        } else {
            null
        }

    suspend fun deliver(approval: BotLiveDeliveryApproval): BotLiveDeliveryResult<BotLiveDeliveryReceipt> {
        if (approval != expected || !botLiveDeliveryId(approval.deliveryId)) return rejectedStale()
        if (!isCurrent(approval)) return rejectedStale()
        val existing = store.open(fence.scope, approval.deliveryId)
        if (existing is BotLiveDeliveryResult.Available) {
            if (!isCurrent(approval)) return rejectedStale()
            return BotLiveDeliveryResult.Available(existing.value.receipt, reused = true)
        }
        val indexed = access(write = true) {
            try {
                if (!index.isDirectory && !index.mkdirs() && !index.isDirectory) return@access false
                val entry = File(index, approval.deliveryId)
                entry.isFile || entry.createNewFile() || entry.isFile
            } catch (_: IOException) {
                Logger.w("BotLiveFiles", "Could not reserve a private result entry")
                false
            }
        }
        if (indexed == false) return BotLiveDeliveryResult.Rejected(BotLiveDeliveryFailure.STORAGE_ERROR)
        if (indexed == null) return rejectedStale()
        return store.deliver(approval)
    }

    suspend fun list(limit: Int): BotLiveFileHistory {
        val ids = access(write = false) {
            index.listFiles().orEmpty().filter { it.isFile && botLiveDeliveryId(it.name) }
                .sortedByDescending(File::lastModified).map(File::getName)
        }.orEmpty()
        val records = buildList<BotLiveDeliveryReceipt> {
            for (id in ids) {
                when (val result = store.open(fence.scope, id)) {
                    is BotLiveDeliveryResult.Available -> add(result.value.receipt)
                    is BotLiveDeliveryResult.Rejected -> Unit
                }
                if (size > limit) break
            }
        }
        return BotLiveFileHistory(records.take(limit), records.size > limit)
    }

    suspend fun open(id: String, offset: Int): BotLiveDeliveryResult<BotLiveDeliveryPreview> = store.open(fence.scope, id, offset)
}

internal fun BotLiveState.allowsFileWork(): Boolean = binding.runId.isNotBlank() && !hasPendingControl && !revoked &&
    phase in setOf(BotLivePhase.RUNNING, BotLivePhase.PAUSED, BotLivePhase.RECOVERY, BotLivePhase.NEEDS_CONFIRMATION)

internal fun BotLiveState.allowsNativeFiles(): Boolean = allowsFileWork() && (unresolvedActions == 0 || phase == BotLivePhase.RECOVERY)

internal fun BotLiveState.allowsFileReview(): Boolean = allowsNativeFiles() || (
    phase == BotLivePhase.FINISHED && !revoked && !hasPendingControl &&
        unresolvedActions == 0 && binding.runId.isNotBlank()
    )

private fun BotLiveDeliveryAction?.isLocalReview(): Boolean = when (this) {
    is BotLiveDeliveryAction.Compare -> true
    is BotLiveDeliveryAction.Receive ->
        format == BotLiveDeliveryFormat.JSON && sales == null &&
            (source as? BotLiveDeliverySource.PageExport)?.page?.pageId == "public-findings"
    null -> false
}

internal fun rejectedStale() = BotLiveDeliveryResult.Rejected(BotLiveDeliveryFailure.STALE_AUTHORIZATION)

internal suspend fun <T> botLiveFilesSafely(operation: suspend () -> T): T? = try {
    operation()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (rejected: BotLiveDeliveryRejected) {
    throw rejected
} catch (_: Exception) {
    Logger.w("BotLiveFiles", "Private task file operation was unable to finish")
    null
}
