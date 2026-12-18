package io.zer0.muse.data.agentbot

import io.zer0.common.Hashing
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.InputStream
import java.time.YearMonth
import java.util.Currency

internal data class BotLiveDeliveryScope(
    val botId: String,
    val originSessionId: String,
    val requestMessageId: String,
    val taskId: String,
    val runId: String,
    val revision: Int,
    val spaceId: String,
    val generation: Long,
    val accountRef: String,
) {
    private fun ownerFields() = listOf(botId, originSessionId, requestMessageId, taskId, spaceId, accountRef)
    internal fun ownerKey() = botLiveDeliveryFingerprint(ownerFields())
    internal fun runFields() = ownerFields() + listOf(runId, revision.toString(), generation.toString())
    internal fun valid() = ownerFields().all(::botLiveDeliveryOpaque) && botLiveDeliveryOpaque(runId) &&
        revision > 0 && generation >= 0
}

internal data class BotLiveDeliveryPage(val origin: String, val pageId: String, val version: Long) {
    internal fun valid(): Boolean {
        if (origin.length > 320 || !botLiveDeliveryOpaque(pageId) || version < 0) return false
        val url = origin.toHttpUrlOrNull() ?: return false
        return url.isHttps && url.encodedPath == "/" && url.encodedQuery == null && url.fragment == null &&
            url.username.isEmpty() && url.password.isEmpty() && url.toString() == origin
    }

    internal fun fields() = listOf(origin, pageId, version.toString())
}

internal sealed interface BotLiveDeliverySource {
    data class PageExport(val page: BotLiveDeliveryPage, val transferId: String) : BotLiveDeliverySource
    data class PickedFile(val selectionId: String) : BotLiveDeliverySource
    data class PublicHttps(val page: BotLiveDeliveryPage, val url: String) : BotLiveDeliverySource

    fun fields(): List<String> = when (this) {
        is PageExport -> listOf("page", transferId) + page.fields()
        is PickedFile -> listOf("picked", selectionId)
        is PublicHttps -> listOf("https", url) + page.fields()
    }
}

@Serializable
internal enum class BotLiveDeliveryFormat(val extension: String, val mimeType: String, val maxBytes: Long) {
    CSV("csv", "text/csv", 8L * 1024 * 1024),
    TSV("tsv", "text/tab-separated-values", 8L * 1024 * 1024),
    TEXT("txt", "text/plain", 1024L * 1024),
    JSON("json", "application/json", 1024L * 1024),
}

internal data class BotLiveDeliverySalesScope(
    val month: YearMonth,
    val region: String,
    val currency: String,
) {
    internal fun valid() = month.year in 1..9999 && region.length in 1..120 &&
        region == botLiveDeliveryRegion(region) && region.none(Char::isISOControl) &&
        runCatching { Currency.getInstance(currency) }.isSuccess
}

internal sealed interface BotLiveDeliveryAction {
    data class Receive(
        val source: BotLiveDeliverySource,
        val format: BotLiveDeliveryFormat,
        val sales: BotLiveDeliverySalesScope? = null,
    ) : BotLiveDeliveryAction

    data class Compare(val leftId: String, val rightId: String) : BotLiveDeliveryAction

    fun fields(): List<String> = when (this) {
        is Receive -> listOf(
            "receive", format.name, sales?.month?.toString().orEmpty(),
            sales?.region.orEmpty(), sales?.currency.orEmpty(),
        ) + source.fields()
        is Compare -> listOf("compare", leftId, rightId)
    }
}

internal data class BotLiveDeliveryApproval(
    val scope: BotLiveDeliveryScope,
    val actionId: String,
    val action: BotLiveDeliveryAction,
    val expiresAtElapsedMs: Long,
) {
    val digest: String = botLiveDeliveryFingerprint(
        scope.runFields() + listOf(actionId, expiresAtElapsedMs.toString()) + action.fields(),
    )
    val deliveryId: String = botLiveDeliveryFingerprint(listOf(scope.ownerKey(), actionId))
}

/** Checks the exact native grant and holds the task control fence while running the synchronous operation. */
internal interface BotLiveDeliveryAuthority {
    suspend fun isCurrent(approval: BotLiveDeliveryApproval): Boolean

    suspend fun <T> withCurrent(approval: BotLiveDeliveryApproval, operation: () -> T): T?

    suspend fun <T> withReadAccess(scope: BotLiveDeliveryScope, deliveryId: String, operation: () -> T): T?
}

/** Begin dispatches only the recorded native source. A page adapter verifies the final origin and complete response. */
internal fun interface BotLiveDeliverySourceOpener {
    fun begin(source: BotLiveDeliverySource): BotLiveDeliveryTransfer?
}

internal interface BotLiveDeliveryTransfer {
    fun open(): BotLiveDeliveryBody

    /** Cancellation can race with open and reads, and must be idempotent. */
    fun cancel()
}

internal data class BotLiveDeliveryBody(val stream: InputStream, val expectedBytes: Long?)

@Serializable
internal enum class BotLiveDeliverySourceKind { PAGE_EXPORT, PICKED_FILE, PUBLIC_HTTPS, COMPARISON }

@Serializable
internal data class BotLiveDeliveryEvidence(
    val kind: BotLiveDeliverySourceKind,
    val approvedOrigin: String? = null,
    val sha256: String,
    val byteCount: Long,
    val verifiedAtMs: Long,
)

@Serializable
internal data class BotLiveDeliverySales(
    val month: String,
    val region: String,
    val currency: String,
    val rows: Int,
    val total: String,
)

@Serializable
internal data class BotLiveDeliveryComparisonSource(
    val deliveryId: String,
    val evidence: BotLiveDeliveryEvidence,
    val sales: BotLiveDeliverySales,
)

@Serializable
internal data class BotLiveDeliveryComparison(
    val left: BotLiveDeliveryComparisonSource,
    val right: BotLiveDeliveryComparisonSource,
    val rightMinusLeftRows: Int,
    val rightMinusLeftTotal: String,
)

@Serializable
internal data class BotLiveDeliveryReceipt(
    val deliveryId: String,
    val format: BotLiveDeliveryFormat,
    val evidence: BotLiveDeliveryEvidence,
    val sales: BotLiveDeliverySales? = null,
    val comparison: BotLiveDeliveryComparison? = null,
)

internal data class BotLiveDeliveryPreview(
    val receipt: BotLiveDeliveryReceipt,
    val text: String,
    val nextOffset: Int?,
) {
    val truncated: Boolean get() = nextOffset != null
}

internal enum class BotLiveDeliveryFailure {
    STALE_AUTHORIZATION,
    INVALID_ACTION,
    BUSY,
    CONFLICT,
    SOURCE_UNAVAILABLE,
    SOURCE_REJECTED,
    AUTHENTICATION_REQUIRED,
    TIMED_OUT,
    INTERRUPTED,
    TOO_LARGE,
    EMPTY_FILE,
    DISK_FULL,
    STORAGE_ERROR,
    INVALID_FORMAT,
    UNVERIFIED_SCOPE,
    SCOPE_MISMATCH,
    MISSING_FILE,
    INTEGRITY_MISMATCH,
    INCOMPARABLE,
}

internal sealed interface BotLiveDeliveryResult<out T> {
    data class Available<T>(val value: T, val reused: Boolean = false) : BotLiveDeliveryResult<T>
    data class Rejected(val reason: BotLiveDeliveryFailure) : BotLiveDeliveryResult<Nothing>
}

internal fun botLiveDeliveryFingerprint(fields: List<String>): String = Hashing.sha256Hex(fields.joinToString("") { "${it.length}:$it" })

internal fun botLiveDeliveryOpaque(value: String): Boolean = value.isNotBlank() && value.length <= 256 && value.none(Char::isISOControl)

internal fun botLiveDeliveryId(value: String): Boolean = value.length == 64 && value.all { it in '0'..'9' || it in 'a'..'f' }
