package io.zer0.muse.data.agentbot

import android.net.Uri
import android.os.SystemClock
import android.provider.OpenableColumns
import io.zer0.ai.core.MessageRole
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.time.Instant
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

internal data class BotLiveFilesPublicReport(
    val sales: BotLiveDeliverySalesScope,
    val format: BotLiveDeliveryFormat,
    val spec: BotLiveActionSpec,
)

internal data class BotLiveFileActivity(
    val fence: BotLiveFilesFence,
    val failure: BotLiveDeliveryFailure? = null,
    val busy: Boolean = false,
    val deliveryId: String? = null,
)

internal data class BotLiveFilesPickedReport(val name: String?, val format: BotLiveDeliveryFormat?)

internal object BotLiveFiles {
    private class ApprovedPage(
        val permit: BotLivePermit,
        val page: BotLiveDeliveryPage,
        val url: String,
        val expiresAt: Long,
        val approvedReportUrls: Set<String>,
        val stillCurrent: () -> Boolean,
    ) {
        fun isCurrent() = SystemClock.elapsedRealtime() < expiresAt && stillCurrent()
    }

    private class ReportOffer(val source: BotLiveFilesPublicReport) : AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<ReportOffer>
    }

    private val lock = java.util.concurrent.locks.ReentrantLock()
    private val pages = LinkedHashMap<String, ApprovedPage>()
    private val findings = LinkedHashMap<BotLiveFilesFence, List<BotLiveFilesFinding>>()
    private val downloads = java.util.concurrent.ConcurrentHashMap<BotLiveFilesFence, Job>()
    private val mutableActivities = MutableStateFlow<Map<String, BotLiveFileActivity>>(emptyMap())
    val activities = mutableActivities.asStateFlow()

    suspend fun expectedScope(fence: BotLiveFilesFence): BotLiveFilesScope? {
        if (BotLiveFilesStorage(fence).access(write = false) { true } != true) return null
        val binding = fence.binding
        val ledger = BotLiveEnvironment.repository.liveLedger ?: return null
        val original = BotLiveEnvironment.sessions.getMessageById(binding.requestMessageId)?.takeIf {
            it.sessionId == binding.originSessionId && it.role == MessageRole.USER.name &&
                it.deletedAt == null && it.voiceUri == null
        } ?: return null
        val amendments = ledger.appliedAmendments(binding) ?: return null
        val messages = buildList {
            add(original)
            for (amendment in amendments.sortedBy { it.sequence }) {
                val message = ledger.amendmentSource(binding, amendment.sequence) ?: return null
                if (message.voiceUri != null || message.deletedAt != null ||
                    message.role != MessageRole.USER.name || message.sessionId != binding.originSessionId
                ) {
                    return null
                }
                add(message)
            }
        }
        if (ledger.get(binding.taskId)?.fileFence() != fence) return null
        return BotLiveFilesScope.from(messages.map { BotLiveActionSource(it.content, it.createdAt) })
    }

    suspend fun list(fence: BotLiveFilesFence, limit: Int) = BotLiveFilesStorage(fence).list(limit)

    suspend fun open(fence: BotLiveFilesFence, id: String, offset: Int = 0) = BotLiveFilesStorage(fence).open(id, offset)

    suspend fun describePick(uri: Uri): BotLiveFilesPickedReport? = withContext(Dispatchers.IO) {
        if (uri.scheme != "content") return@withContext null
        val resolver = BotLiveEnvironment.app.contentResolver
        val format = botLiveFilesSafely { botLivePickedReport(uri, resolver.getType(uri)) }
        val name = botLiveFilesSafely {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                val column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (column < 0) return@use null
                cursor.getString(column)?.filterNot {
                    it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt()
                }?.take(150)?.takeIf(String::isNotBlank)
            }
        }
        BotLiveFilesPickedReport(name, format)
    }

    suspend fun importReport(
        fence: BotLiveFilesFence,
        uri: Uri,
        format: BotLiveDeliveryFormat,
        sales: BotLiveDeliverySalesScope,
    ): BotLiveDeliveryResult<BotLiveDeliveryReceipt> {
        if (uri.scheme != "content") return BotLiveDeliveryResult.Rejected(BotLiveDeliveryFailure.SOURCE_REJECTED)
        val actualFormat = withContext(Dispatchers.IO) {
            botLiveFilesSafely { botLivePickedReport(uri, BotLiveEnvironment.app.contentResolver.getType(uri)) }
        }
        if (actualFormat != null && actualFormat != format) {
            return BotLiveDeliveryResult.Rejected(BotLiveDeliveryFailure.SOURCE_REJECTED)
        }
        val scope = expectedScope(fence) ?: return rejectedStale()
        if (!scope.accepts(sales)) return BotLiveDeliveryResult.Rejected(BotLiveDeliveryFailure.SCOPE_MISMATCH)
        val selection = botLiveDeliveryFingerprint(listOf(uri.toString()))
        val input = BotLiveDeliverySource.PickedFile(selection)
        val action = BotLiveDeliveryAction.Receive(input, format, sales)
        return perform(
            fence,
            localApproval(fence, action),
            BotLiveDeliverySourceOpener { source ->
                if (source == input) BotLiveDeliveryPickedFile(BotLiveEnvironment.app.contentResolver, uri) else null
            },
        )
    }

    suspend fun compare(fence: BotLiveFilesFence, leftId: String, rightId: String): BotLiveDeliveryResult<BotLiveDeliveryReceipt> {
        if (!botLiveDeliveryId(leftId) || !botLiveDeliveryId(rightId) || leftId == rightId) {
            return BotLiveDeliveryResult.Rejected(BotLiveDeliveryFailure.INCOMPARABLE)
        }
        val storage = BotLiveFilesStorage(fence)
        for (id in listOf(leftId, rightId)) {
            val file = when (val result = storage.open(id, 0)) {
                is BotLiveDeliveryResult.Available -> result.value
                is BotLiveDeliveryResult.Rejected -> return result
            }
            if (file.receipt.sales == null) return BotLiveDeliveryResult.Rejected(BotLiveDeliveryFailure.INCOMPARABLE)
        }
        val action = BotLiveDeliveryAction.Compare(leftId, rightId)
        return perform(fence, localApproval(fence, action), BotLiveDeliverySourceOpener { null })
    }

    suspend fun registerPublicPage(
        permit: BotLivePermit,
        page: BotLiveDeliveryPage,
        pageUrl: String,
        expiresAtElapsedMs: Long,
        isCurrent: () -> Boolean,
    ): Boolean = registerPublicPage(permit, page, pageUrl, expiresAtElapsedMs, emptySet(), isCurrent)

    suspend fun registerPublicPage(
        permit: BotLivePermit,
        page: BotLiveDeliveryPage,
        pageUrl: String,
        expiresAtElapsedMs: Long,
        approvedReportUrls: Set<String>,
        isCurrent: () -> Boolean,
    ): Boolean {
        val ledger = BotLiveEnvironment.repository.liveLedger ?: return false
        val origin = botWebsiteOrigin(pageUrl, allowPageParameters = false)?.url
        if (!page.valid() || origin != page.origin || BotLiveWebRoutes.safeUrl(pageUrl)?.toString() != pageUrl ||
            SystemClock.elapsedRealtime() >= expiresAtElapsedMs || !isCurrent() ||
            !BotLiveEnvironment.isCurrent(permit.binding) || !ledger.canExecute(permit) ||
            !BotLiveFeatures.enabled(permit.binding.botId) || !BotLiveFeatures.web(permit.binding.botId)
        ) {
            return false
        }
        if (approvedReportUrls.size > MAX_FINDINGS || approvedReportUrls.any { url ->
                BotLiveDeliveryHttps.approvedUrl(BotLiveDeliverySource.PublicHttps(page, url)) == null
            }
        ) {
            return false
        }
        val registration = ApprovedPage(permit, page, pageUrl, expiresAtElapsedMs, approvedReportUrls.toSet(), isCurrent)
        lock.lock()
        try {
            pages.entries.removeAll { it.value.expiresAt <= SystemClock.elapsedRealtime() }
            if (pages.size >= MAX_TRACKED_TASKS) pages.remove(pages.keys.first())
            pages[permit.binding.taskId] = registration
        } finally {
            lock.unlock()
        }
        return true
    }

    suspend fun recordPublicFinding(permit: BotLivePermit, pageId: String, pageVersion: Long, locator: String, text: String): Boolean {
        val registered = pageFor(permit, pageId, pageVersion) ?: return false
        val ledger = BotLiveEnvironment.repository.liveLedger ?: return false
        if (!BotLiveEnvironment.isCurrent(permit.binding) || !ledger.canExecute(permit) ||
            !BotLiveFeatures.enabled(permit.binding.botId) || !BotLiveFeatures.web(permit.binding.botId)
        ) {
            return false
        }
        val capture = BotLiveFilesFinding.capture(registered.url, locator, text, Instant.now().toString()) ?: return false
        val fence = BotLiveFilesFence(permit.binding, permit.stateVersion, permit.controlSequence)
        val stored = BotLiveFilesStorage(fence).access(write = true) {
            lock.lock()
            try {
                if (pages[permit.binding.taskId] !== registered || !registered.isCurrent()) return@access false
                if (findings.size >= MAX_TRACKED_TASKS && fence !in findings) findings.remove(findings.keys.first())
                val existing = findings[fence].orEmpty()
                findings[fence] = (existing.filterNot { it.sameLocation(capture) } + capture).takeLast(MAX_FINDINGS)
                true
            } finally {
                lock.unlock()
            }
        } == true
        if (stored) setActivity(BotLiveFileActivity(fence))
        return stored
    }

    suspend fun findings(fence: BotLiveFilesFence): List<BotLiveFilesFinding> {
        val archive = BotLiveEnvironment.repository.liveLedger?.get(fence.binding.taskId)?.let {
            it.fileFence() == fence && it.phase == BotLivePhase.FINISHED
        } == true
        return BotLiveFilesStorage(fence).access(write = false) {
            lock.lock()
            try {
                val key = if (archive) {
                    findings.keys.filter {
                        it.binding == fence.binding && it.controlSequence == fence.controlSequence &&
                            it.version <= fence.version
                    }.maxByOrNull { it.version }
                } else {
                    fence
                }
                key?.let { findings[it] }.orEmpty()
            } finally {
                lock.unlock()
            }
        }.orEmpty()
    }

    suspend fun saveFindings(
        fence: BotLiveFilesFence,
        keyword: String,
        selected: Set<BotLiveFilesFinding>,
    ): BotLiveDeliveryResult<BotLiveDeliveryReceipt> {
        val current = findings(fence)
        val matches = BotLiveFilesFinding.filter(current, keyword)
        if (selected.isEmpty() || !matches.containsAll(selected)) {
            return BotLiveDeliveryResult.Rejected(BotLiveDeliveryFailure.SOURCE_REJECTED)
        }
        val kept = matches.filter { it in selected }
        val firstOrigin = botWebsiteOrigin(kept.first().url, allowPageParameters = false)?.url ?: return rejectedStale()
        val payload = BotLiveFilesFinding.encode(kept, keyword)
        val sourceId = botLiveDeliveryFingerprint(listOf(payload))
        val source = BotLiveDeliverySource.PageExport(BotLiveDeliveryPage(firstOrigin, "public-findings", fence.version), sourceId)
        val action = BotLiveDeliveryAction.Receive(source, BotLiveDeliveryFormat.JSON)
        val bytes = payload.toByteArray(Charsets.UTF_8)
        val approval = localApproval(fence, action)
        return BotLiveFilesStorage(
            fence,
            approval,
            isSourceCurrent = { BotLiveFeatures.web(fence.binding.botId) },
            opener = BotLiveDeliverySourceOpener { candidate ->
                if (candidate != source) null else BotLiveFilesBytes(bytes)
            },
        ).deliver(approval)
    }

    suspend fun offerPublicReport(
        permit: BotLivePermit,
        url: String,
        pageId: String,
        pageVersion: Long,
        source: BotLiveFilesPublicReport,
    ): Boolean = withContext(ReportOffer(source)) { offer(permit, url, pageId, pageVersion) }

    suspend fun offer(permit: BotLivePermit, url: String, pageId: String, pageVersion: Long): Boolean {
        val fence = BotLiveFilesFence(permit.binding, permit.stateVersion, permit.controlSequence)
        val report = currentCoroutineContext()[ReportOffer]?.source ?: return blocked(fence)
        val sent = currentBotLiveDownload() ?: return blocked(fence)
        val registered = pageFor(permit, pageId, pageVersion) ?: return blocked(fence)
        val input = BotLiveDeliverySource.PublicHttps(registered.page, url)
        val original = BotLiveEnvironment.sessions.getMessageById(permit.binding.requestMessageId)
        val originalUrl = original?.takeIf {
            it.sessionId == permit.binding.originSessionId && it.role == MessageRole.USER.name &&
                it.deletedAt == null && it.voiceUri == null
        }?.content?.let(BotLiveWebRoutes::sourceUrl)?.toString()
        val origin = originalUrl?.let { botWebsiteOrigin(it, allowPageParameters = false)?.url }
        if (origin != input.page.origin || !approvedPublicReportUrl(url, originalUrl, registered.approvedReportUrls) ||
            !publicReportMatches(fence, report, sent, input) ||
            expectedScope(fence)?.accepts(report.sales) != true
        ) {
            return blocked(fence)
        }
        val expires = minOf(
            registered.expiresAt,
            SystemClock.elapsedRealtime() + GRANT_MS,
            SystemClock.elapsedRealtime() + (sent.approvalExpiresAt - System.currentTimeMillis()).coerceAtLeast(0L),
        )
        val approval = BotLiveDeliveryApproval(
            fence.scope,
            sent.actionId,
            BotLiveDeliveryAction.Receive(input, report.format, report.sales),
            expires,
        )
        val storage = BotLiveFilesStorage(
            fence,
            approval,
            permit,
            sent,
            {
                pageFor(permit, pageId, pageVersion) === registered
            },
            BotLiveDeliverySourceOpener { source ->
                if (source == input) BotLiveDeliveryHttps.begin(input) else null
            },
        )
        val job = currentCoroutineContext()[Job] ?: return blocked(fence)
        if (downloads.putIfAbsent(fence, job) != null) return false
        setActivity(BotLiveFileActivity(fence, busy = true))
        try {
            return when (val result = storage.deliver(approval)) {
                is BotLiveDeliveryResult.Rejected -> blocked(fence, result.reason)
                is BotLiveDeliveryResult.Available -> {
                    if (!storage.isCurrent(approval) || !attestBotLiveDownload(result.value)) return blocked(fence)
                    setActivity(BotLiveFileActivity(fence, deliveryId = result.value.deliveryId))
                    true
                }
            }
        } finally {
            downloads.remove(fence, job)
            if (activities.value[fence.binding.taskId]?.let { it.fence == fence && it.busy } == true) {
                blocked(fence, BotLiveDeliveryFailure.INTERRUPTED)
            }
        }
    }

    fun stopDownload(fence: BotLiveFilesFence) {
        downloads[fence]?.cancel()
    }

    private fun blocked(fence: BotLiveFilesFence, failure: BotLiveDeliveryFailure = BotLiveDeliveryFailure.SOURCE_REJECTED): Boolean {
        setActivity(BotLiveFileActivity(fence, failure))
        return false
    }

    private fun pageFor(permit: BotLivePermit, pageId: String, pageVersion: Long): ApprovedPage? {
        lock.lock()
        return try {
            pages[permit.binding.taskId]?.takeIf {
                it.permit == permit && it.page.pageId == pageId &&
                    it.page.version == pageVersion && it.isCurrent()
            }
        } finally {
            lock.unlock()
        }
    }

    private fun setActivity(activity: BotLiveFileActivity) {
        val task = activity.fence.binding.taskId
        mutableActivities.update { prior ->
            val retained = if (prior.size >= MAX_TRACKED_TASKS && task !in prior) prior - prior.keys.first() else prior
            retained + (task to activity)
        }
    }

    private suspend fun perform(
        fence: BotLiveFilesFence,
        approval: BotLiveDeliveryApproval,
        opener: BotLiveDeliverySourceOpener,
    ): BotLiveDeliveryResult<BotLiveDeliveryReceipt> = BotLiveFilesStorage(fence, approval, opener = opener).deliver(approval)

    private fun localApproval(fence: BotLiveFilesFence, action: BotLiveDeliveryAction): BotLiveDeliveryApproval {
        val key = botLiveDeliveryFingerprint(
            fence.scope.runFields() +
                listOf(fence.version.toString(), fence.controlSequence.toString()) + action.fields(),
        )
        return BotLiveDeliveryApproval(fence.scope, "native-$key", action, SystemClock.elapsedRealtime() + GRANT_MS)
    }

    private const val GRANT_MS = 120_000L
    private const val MAX_TRACKED_TASKS = 16
    private const val MAX_FINDINGS = 16
}

internal fun publicReportMatches(
    fence: BotLiveFilesFence,
    report: BotLiveFilesPublicReport,
    sent: BotLiveActionReceipt,
    source: BotLiveDeliverySource.PublicHttps,
): Boolean {
    val binding = fence.binding
    val region = BotLiveActionsPolicy.comparableRegion(report.sales.region) ?: return false
    val approvedSpec = BotLiveActionsPolicy.downloadSpec(source.page.origin, report.sales.month, region)
    return sent.taskId == binding.taskId && sent.runId == binding.runId && sent.revision == binding.revision &&
        sent.generation == binding.generation && sent.stateVersion == fence.version &&
        sent.controlSequence == fence.controlSequence && sent.kind == BotLiveActionKind.DOWNLOAD &&
        sent.status == BotLiveActionStatus.SENT && !sent.approvalId.isNullOrBlank() &&
        sent.approvalId == sent.confirmationId && report.spec == approvedSpec && report.spec.kind == sent.kind &&
        report.spec.actionDigest == sent.actionDigest && report.spec.actionId == sent.actionId &&
        BotLiveDeliveryHttps.approvedUrl(source) != null && report.sales.valid() &&
        report.format in setOf(BotLiveDeliveryFormat.CSV, BotLiveDeliveryFormat.TSV)
}

internal fun approvedPublicReportUrl(url: String, originalUrl: String?, registered: Set<String>): Boolean =
    url == originalUrl || url in registered
