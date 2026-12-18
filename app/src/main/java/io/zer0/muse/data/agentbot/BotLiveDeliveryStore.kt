package io.zer0.muse.data.agentbot

import android.content.Context
import android.os.SystemClock
import android.system.ErrnoException
import android.system.OsConstants
import io.zer0.common.Hashing
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.math.BigDecimal
import java.net.SocketTimeoutException
import java.nio.charset.CharacterCodingException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.time.YearMonth
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal class BotLiveDeliveryStore(
    private val root: File,
    private val authority: BotLiveDeliveryAuthority,
    private val sourceOpener: BotLiveDeliverySourceOpener,
    private val elapsedMs: () -> Long = SystemClock::elapsedRealtime,
    private val wallMs: () -> Long = System::currentTimeMillis,
    private val usableBytes: (File) -> Long = { it.usableSpace },
) {
    constructor(context: Context, authority: BotLiveDeliveryAuthority, sourceOpener: BotLiveDeliverySourceOpener) :
        this(File(context.noBackupFilesDir, "bot-live-delivery"), authority, sourceOpener)

    suspend fun deliver(approval: BotLiveDeliveryApproval): BotLiveDeliveryResult<BotLiveDeliveryReceipt> = onDisk {
        validate(approval)
        checkCurrent(approval)
        val owner = File(root, approval.scope.ownerKey())
        val target = File(owner, approval.deliveryId)
        val slot = target.absolutePath
        if (!activeSlots.add(slot)) rejectBotLiveDelivery(BotLiveDeliveryFailure.BUSY)
        try {
            if (Files.exists(target.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                val entry = readEntry(target, approval.deliveryId)
                if (entry.approvalDigest != approval.digest) rejectBotLiveDelivery(BotLiveDeliveryFailure.CONFLICT)
                checkIntegrity(target, entry.receipt)
                currentOperation(approval) {
                    BotLiveDeliveryResult.Available(entry.receipt, reused = true)
                }
            } else {
                publish(approval, owner, target)
            }
        } finally {
            activeSlots.remove(slot)
        }
    }

    suspend fun open(scope: BotLiveDeliveryScope, deliveryId: String, offset: Int = 0): BotLiveDeliveryResult<BotLiveDeliveryPreview> =
        onDisk {
            if (!scope.valid() || !botLiveDeliveryId(deliveryId) || offset < 0) {
                rejectBotLiveDelivery(BotLiveDeliveryFailure.INVALID_ACTION)
            }
            readOperation(scope, deliveryId) { Unit }
            val target = File(File(root, scope.ownerKey()), deliveryId)
            val receipt = readEntry(target, deliveryId).receipt
            val file = checkIntegrity(target, receipt)
            if (offset > receipt.evidence.byteCount) rejectBotLiveDelivery(BotLiveDeliveryFailure.INVALID_ACTION)
            val preview = BotLiveDeliveryVerification.preview(file, receipt, offset)
            readOperation(scope, deliveryId) { BotLiveDeliveryResult.Available(preview) }
        }

    private suspend fun publish(
        approval: BotLiveDeliveryApproval,
        owner: File,
        target: File,
    ): BotLiveDeliveryResult.Available<BotLiveDeliveryReceipt> {
        Files.createDirectories(owner.toPath())
        pruneAbandonedStages(owner)
        val stage = Files.createTempDirectory(owner.toPath(), STAGING_PREFIX).toFile()
        activeStages.add(stage.absolutePath)
        try {
            val receipt = when (val action = approval.action) {
                is BotLiveDeliveryAction.Receive -> receive(approval, action, stage)
                is BotLiveDeliveryAction.Compare -> compare(approval, action, owner, stage)
            }
            writeSynced(File(stage, RECEIPT_NAME), receiptJson.encodeToString(Entry(approval.digest, receipt)))
            return currentOperation(approval) {
                if (Files.exists(target.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                    rejectBotLiveDelivery(BotLiveDeliveryFailure.CONFLICT)
                }
                // Publishing the directory exposes the verified bytes and their receipt in the same move.
                Files.move(stage.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
                BotLiveDeliveryResult.Available(receipt)
            }
        } finally {
            if (stage.exists() && !stage.deleteRecursively()) {
                Logger.w(LOG_TAG, "Could not remove private delivery staging")
            }
            activeStages.remove(stage.absolutePath)
        }
    }

    private suspend fun receive(
        approval: BotLiveDeliveryApproval,
        action: BotLiveDeliveryAction.Receive,
        stage: File,
    ): BotLiveDeliveryReceipt {
        val payload = payload(stage, action.format)
        val context = currentCoroutineContext()
        copySource(approval, action, payload)
        checkCurrent(approval)
        val sales = BotLiveDeliveryVerification.verify(payload, action.format, action.sales, context::ensureActive)
        val (kind, origin) = when (val source = action.source) {
            is BotLiveDeliverySource.PageExport -> BotLiveDeliverySourceKind.PAGE_EXPORT to source.page.origin
            is BotLiveDeliverySource.PickedFile -> BotLiveDeliverySourceKind.PICKED_FILE to null
            is BotLiveDeliverySource.PublicHttps -> BotLiveDeliverySourceKind.PUBLIC_HTTPS to source.page.origin
        }
        return BotLiveDeliveryReceipt(
            approval.deliveryId,
            action.format,
            evidence(payload, kind, origin),
            sales = sales,
        )
    }

    private suspend fun compare(
        approval: BotLiveDeliveryApproval,
        action: BotLiveDeliveryAction.Compare,
        owner: File,
        stage: File,
    ): BotLiveDeliveryReceipt {
        val left = recalculate(owner, action.leftId)
        checkCurrent(approval)
        val right = recalculate(owner, action.rightId)
        if (left.sales.currency != right.sales.currency) rejectBotLiveDelivery(BotLiveDeliveryFailure.INCOMPARABLE)
        val comparison = BotLiveDeliveryComparison(
            left,
            right,
            right.sales.rows - left.sales.rows,
            BigDecimal(right.sales.total).subtract(BigDecimal(left.sales.total)).toPlainString(),
        )
        val format = BotLiveDeliveryFormat.JSON
        val payload = payload(stage, format)
        writeSynced(payload, receiptJson.encodeToString(comparison))
        return BotLiveDeliveryReceipt(
            approval.deliveryId,
            format,
            evidence(payload, BotLiveDeliverySourceKind.COMPARISON, null),
            comparison = comparison,
        )
    }

    private suspend fun recalculate(owner: File, id: String): BotLiveDeliveryComparisonSource {
        val context = currentCoroutineContext()
        val source = File(owner, id)
        val receipt = readEntry(source, id).receipt
        val original = receipt.sales ?: rejectBotLiveDelivery(BotLiveDeliveryFailure.INCOMPARABLE)
        val file = checkIntegrity(source, receipt)
        val month = runCatching { YearMonth.parse(original.month) }.getOrNull()
            ?: rejectBotLiveDelivery(BotLiveDeliveryFailure.INTEGRITY_MISMATCH)
        val scope = BotLiveDeliverySalesScope(month, original.region, original.currency)
        if (!scope.valid()) rejectBotLiveDelivery(BotLiveDeliveryFailure.INTEGRITY_MISMATCH)
        val sales = BotLiveDeliveryVerification.verify(file, receipt.format, scope, context::ensureActive)
        if (sales == null || sales != original) rejectBotLiveDelivery(BotLiveDeliveryFailure.INTEGRITY_MISMATCH)
        return BotLiveDeliveryComparisonSource(id, receipt.evidence, sales)
    }

    private suspend fun copySource(approval: BotLiveDeliveryApproval, action: BotLiveDeliveryAction.Receive, destination: File) {
        var started: BotLiveDeliveryTransfer? = null
        try {
            val transfer = currentOperation(approval) {
                val source = action.source
                val handle = if (source is BotLiveDeliverySource.PublicHttps) {
                    BotLiveDeliveryHttps.begin(source)
                } else {
                    sourceOpener.begin(source) ?: rejectBotLiveDelivery(BotLiveDeliveryFailure.SOURCE_UNAVAILABLE)
                }
                handle.also { started = it }
            }
            copyTransfer(approval, action, transfer, destination)
        } finally {
            started?.cancel()
        }
    }

    private suspend fun copyTransfer(
        approval: BotLiveDeliveryApproval,
        action: BotLiveDeliveryAction.Receive,
        transfer: BotLiveDeliveryTransfer,
        destination: File,
    ) = coroutineScope {
        val abortReason = AtomicReference<BotLiveDeliveryFailure?>()
        val deadline = elapsedMs() + TRANSFER_TIMEOUT_MS
        val watcher = launch {
            while (true) {
                delay(AUTHORITY_POLL_MS)
                val failure = when {
                    !locallyCurrent(approval) -> BotLiveDeliveryFailure.STALE_AUTHORIZATION
                    elapsedMs() >= deadline -> BotLiveDeliveryFailure.TIMED_OUT
                    withTimeoutOrNull(AUTHORITY_RECHECK_TIMEOUT_MS) { authority.isCurrent(approval) } != true ->
                        BotLiveDeliveryFailure.STALE_AUTHORIZATION
                    else -> continue
                }
                abortReason.set(failure)
                transfer.cancel()
                return@launch
            }
        }
        try {
            suspendCancellableCoroutine<Unit> { continuation ->
                continuation.invokeOnCancellation { transfer.cancel() }
                try {
                    copyBody(openSource(transfer), action, destination) {
                        abortReason.get()?.let(::rejectBotLiveDelivery)
                        if (!continuation.isActive) throw CancellationException()
                        if (!locallyCurrent(approval)) rejectBotLiveDelivery(BotLiveDeliveryFailure.STALE_AUTHORIZATION)
                    }
                    abortReason.get()?.let(::rejectBotLiveDelivery)
                    continuation.resume(Unit)
                } catch (failure: Exception) {
                    val reason = abortReason.get()
                    continuation.resumeWithException(if (reason == null) failure else BotLiveDeliveryRejected(reason))
                }
            }
        } finally {
            watcher.cancel()
        }
    }

    private fun copyBody(body: BotLiveDeliveryBody, action: BotLiveDeliveryAction.Receive, destination: File, checkActive: () -> Unit) =
        body.stream.use { stream ->
            val expected = body.expectedBytes
            if (expected == null && action.source !is BotLiveDeliverySource.PickedFile) {
                rejectBotLiveDelivery(BotLiveDeliveryFailure.INTERRUPTED)
            }
            val limit = action.format.maxBytes
            if (expected != null && expected <= 0L) rejectBotLiveDelivery(BotLiveDeliveryFailure.EMPTY_FILE)
            if (expected != null && expected > limit) rejectBotLiveDelivery(BotLiveDeliveryFailure.TOO_LARGE)
            val requiredFree = (expected ?: COPY_BUFFER.toLong()) + STORAGE_RESERVE
            if (destination.parentFile?.let(usableBytes)?.let { it < requiredFree } == true) {
                rejectBotLiveDelivery(BotLiveDeliveryFailure.DISK_FULL)
            }
            FileOutputStream(destination).use { output ->
                var count = 0L
                val buffer = ByteArray(COPY_BUFFER)
                while (true) {
                    checkActive()
                    val read = readSource(stream, buffer)
                    if (read < 0) break
                    if (read == 0) rejectBotLiveDelivery(BotLiveDeliveryFailure.INTERRUPTED)
                    count += read
                    if (count > limit) rejectBotLiveDelivery(BotLiveDeliveryFailure.TOO_LARGE)
                    if (expected != null && count > expected) rejectBotLiveDelivery(BotLiveDeliveryFailure.INTERRUPTED)
                    checkActive()
                    output.write(buffer, 0, read)
                }
                if (expected != null && count != expected) rejectBotLiveDelivery(BotLiveDeliveryFailure.INTERRUPTED)
                if (count == 0L) rejectBotLiveDelivery(BotLiveDeliveryFailure.EMPTY_FILE)
                output.fd.sync()
            }
        }

    private fun openSource(transfer: BotLiveDeliveryTransfer): BotLiveDeliveryBody = try {
        transfer.open()
    } catch (failure: BotLiveDeliveryRejected) {
        throw failure
    } catch (_: SecurityException) {
        rejectBotLiveDelivery(BotLiveDeliveryFailure.SOURCE_UNAVAILABLE)
    } catch (_: IOException) {
        rejectBotLiveDelivery(BotLiveDeliveryFailure.INTERRUPTED)
    }

    private fun readSource(stream: InputStream, buffer: ByteArray): Int = try {
        stream.read(buffer)
    } catch (_: SocketTimeoutException) {
        rejectBotLiveDelivery(BotLiveDeliveryFailure.TIMED_OUT)
    } catch (_: IOException) {
        rejectBotLiveDelivery(BotLiveDeliveryFailure.INTERRUPTED)
    }

    private fun validate(approval: BotLiveDeliveryApproval) {
        val validAction = when (val action = approval.action) {
            is BotLiveDeliveryAction.Receive -> action.valid()
            is BotLiveDeliveryAction.Compare -> botLiveDeliveryId(action.leftId) &&
                botLiveDeliveryId(action.rightId) && action.leftId != action.rightId
        }
        if (!validAction || !approval.scope.valid() || !botLiveDeliveryOpaque(approval.actionId)) {
            rejectBotLiveDelivery(BotLiveDeliveryFailure.INVALID_ACTION)
        }
    }

    private fun BotLiveDeliveryAction.Receive.valid(): Boolean {
        if (sales != null && (!sales.valid() || format !in setOf(BotLiveDeliveryFormat.CSV, BotLiveDeliveryFormat.TSV))) {
            return false
        }
        return when (val input = source) {
            is BotLiveDeliverySource.PageExport -> input.page.valid() && botLiveDeliveryOpaque(input.transferId)
            is BotLiveDeliverySource.PickedFile -> botLiveDeliveryOpaque(input.selectionId)
            is BotLiveDeliverySource.PublicHttps -> BotLiveDeliveryHttps.approvedUrl(input) != null
        }
    }

    private suspend fun checkCurrent(approval: BotLiveDeliveryApproval) {
        currentCoroutineContext().ensureActive()
        if (!locallyCurrent(approval) || !authority.isCurrent(approval) || !locallyCurrent(approval)) {
            rejectBotLiveDelivery(BotLiveDeliveryFailure.STALE_AUTHORIZATION)
        }
    }

    private suspend fun <T> currentOperation(approval: BotLiveDeliveryApproval, operation: () -> T): T {
        val context = currentCoroutineContext()
        context.ensureActive()
        if (!locallyCurrent(approval)) rejectBotLiveDelivery(BotLiveDeliveryFailure.STALE_AUTHORIZATION)
        return authority.withCurrent(approval) {
            synchronized(ProcessWriteGate) {
                context.ensureActive()
                if (!locallyCurrent(approval)) rejectBotLiveDelivery(BotLiveDeliveryFailure.STALE_AUTHORIZATION)
                operation()
            }
        } ?: rejectBotLiveDelivery(BotLiveDeliveryFailure.STALE_AUTHORIZATION)
    }

    private suspend fun <T> readOperation(scope: BotLiveDeliveryScope, id: String, operation: () -> T): T {
        val context = currentCoroutineContext()
        context.ensureActive()
        if (!generationMatches(scope)) rejectBotLiveDelivery(BotLiveDeliveryFailure.STALE_AUTHORIZATION)
        return authority.withReadAccess(scope, id) {
            synchronized(ProcessWriteGate) {
                context.ensureActive()
                if (!generationMatches(scope)) rejectBotLiveDelivery(BotLiveDeliveryFailure.STALE_AUTHORIZATION)
                operation()
            }
        } ?: rejectBotLiveDelivery(BotLiveDeliveryFailure.STALE_AUTHORIZATION)
    }

    private fun locallyCurrent(approval: BotLiveDeliveryApproval): Boolean =
        elapsedMs() < approval.expiresAtElapsedMs && generationMatches(approval.scope)

    private fun generationMatches(scope: BotLiveDeliveryScope): Boolean =
        !ProcessWriteGate.restoring && ProcessWriteGate.generation == scope.generation

    private fun readEntry(folder: File, id: String): Entry {
        if (!Files.isDirectory(folder.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            rejectBotLiveDelivery(BotLiveDeliveryFailure.MISSING_FILE)
        }
        val file = File(folder, RECEIPT_NAME)
        if (!Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS) || file.length() !in 1..MAX_RECEIPT_BYTES) {
            rejectBotLiveDelivery(BotLiveDeliveryFailure.INTEGRITY_MISMATCH)
        }
        val entry = runCatching { receiptJson.decodeFromString<Entry>(file.readText(Charsets.UTF_8)) }.getOrNull()
        if (entry == null || entry.receipt.deliveryId != id || !botLiveDeliveryId(entry.approvalDigest)) {
            rejectBotLiveDelivery(BotLiveDeliveryFailure.INTEGRITY_MISMATCH)
        }
        return entry
    }

    private fun checkIntegrity(folder: File, receipt: BotLiveDeliveryReceipt): File {
        val file = payload(folder, receipt.format)
        if (!Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            rejectBotLiveDelivery(BotLiveDeliveryFailure.MISSING_FILE)
        }
        if (receipt.evidence.byteCount !in 1..receipt.format.maxBytes || file.length() != receipt.evidence.byteCount ||
            Hashing.sha256Hex(file) != receipt.evidence.sha256
        ) {
            rejectBotLiveDelivery(BotLiveDeliveryFailure.INTEGRITY_MISMATCH)
        }
        return file
    }

    private fun evidence(file: File, kind: BotLiveDeliverySourceKind, origin: String?) = BotLiveDeliveryEvidence(
        kind,
        origin,
        Hashing.sha256Hex(file),
        file.length(),
        wallMs(),
    )

    private fun pruneAbandonedStages(owner: File) {
        val cutoff = wallMs() - STAGING_RETENTION_MS
        owner.listFiles { file ->
            file.name.startsWith(STAGING_PREFIX) && file.lastModified() in 1L until cutoff &&
                file.absolutePath !in activeStages
        }?.forEach { file ->
            if (!file.deleteRecursively() && file.exists()) Logger.w(LOG_TAG, "Could not remove an abandoned delivery")
        }
    }

    private fun writeSynced(file: File, text: String) {
        FileOutputStream(file).use { output ->
            output.write(text.encodeToByteArray())
            output.fd.sync()
        }
    }

    private fun payload(directory: File, format: BotLiveDeliveryFormat): File = File(directory, "payload." + format.extension)

    private suspend fun <T> onDisk(operation: suspend () -> BotLiveDeliveryResult<T>): BotLiveDeliveryResult<T> =
        withContext(Dispatchers.IO) {
            try {
                operation()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: BotLiveDeliveryRejected) {
                BotLiveDeliveryResult.Rejected(failure.reason)
            } catch (_: CharacterCodingException) {
                BotLiveDeliveryResult.Rejected(BotLiveDeliveryFailure.INVALID_FORMAT)
            } catch (failure: IOException) {
                val isDiskFull = generateSequence<Throwable>(failure) { it.cause }.any {
                    (it as? ErrnoException)?.errno == OsConstants.ENOSPC ||
                        it.message?.contains("ENOSPC", ignoreCase = true) == true ||
                        it.message?.contains("No space left on device", ignoreCase = true) == true
                }
                BotLiveDeliveryResult.Rejected(
                    if (isDiskFull) BotLiveDeliveryFailure.DISK_FULL else BotLiveDeliveryFailure.STORAGE_ERROR,
                )
            }
        }

    @Serializable
    private data class Entry(val approvalDigest: String, val receipt: BotLiveDeliveryReceipt)

    private companion object {
        const val LOG_TAG = "BotLiveDelivery"
        const val COPY_BUFFER = 64 * 1024
        const val MAX_RECEIPT_BYTES = 64 * 1024L
        const val STORAGE_RESERVE = 128 * 1024L
        const val AUTHORITY_POLL_MS = 250L
        const val AUTHORITY_RECHECK_TIMEOUT_MS = 2_000L
        const val TRANSFER_TIMEOUT_MS = 2 * 60_000L
        const val STAGING_RETENTION_MS = 60 * 60_000L
        const val STAGING_PREFIX = ".pending-"
        const val RECEIPT_NAME = "receipt.json"
        val receiptJson = Json { prettyPrint = true }
        val activeSlots = ConcurrentHashMap.newKeySet<String>()
        val activeStages = ConcurrentHashMap.newKeySet<String>()
    }
}
