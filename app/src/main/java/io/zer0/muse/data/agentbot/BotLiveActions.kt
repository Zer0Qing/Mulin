package io.zer0.muse.data.agentbot

import io.zer0.muse.computenode.BotLiveNodeControl
import io.zer0.muse.tools.BotLiveYield
import io.zer0.muse.tools.ToolDataPrivacy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.YearMonth
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

internal class BotLiveActions(val ledger: BotLiveLedger) {
    suspend fun dispatch(
        permit: BotLivePermit,
        name: String,
        callId: String,
        arguments: String,
        local: Boolean,
        invoke: suspend () -> String,
    ): String = when (BotLiveActionsPolicy.route(name, local)) {
        BotLiveActionRoute.READ -> interruptible(permit, web = false, invoke = invoke)
        BotLiveActionRoute.WEB_READ -> interruptible(permit, web = true) {
            safeWebResult(
                BotLiveNodeControl.routeBrowser(ledger, permit, name, callId, arguments) {
                    BotLiveWeb.dispatch(ledger, permit, name, callId, arguments)
                },
            )
        }
        BotLiveActionRoute.WEB_DOWNLOAD -> download(permit, name, callId, arguments)
        BotLiveActionRoute.TERMINAL_WITH_APPROVAL -> startTerminalWait(permit, callId, arguments, invoke)
        BotLiveActionRoute.BLOCKED -> "Error: This task has no authorized route for this action."
    }

    private suspend fun startTerminalWait(permit: BotLivePermit, callId: String, arguments: String, invoke: suspend () -> String): String {
        requireCurrent(permit, web = false)
        requireBotLiveActionAuthorization()
        val prepared = ledger.prepareTerminalReceipt(permit, callId, arguments)
            ?: return "Error: This command needs approval for the exact command in the original request."
        val call = BotLiveTerminalCall(ledger, prepared)
        try {
            withContext(call) {
                requireCurrent(permit, web = false)
                requireBotLiveActionAuthorization()
                invoke()
            }
        } finally {
            if (!call.accepted) withContext(NonCancellable) { ledger.markTerminalSubmissionUnverified(prepared) }
        }
        if (call.accepted) throw BotLiveYield("awaiting_terminal_result")
        throw BotLiveYield("terminal_receipt_unverified")
    }

    private suspend fun download(permit: BotLivePermit, name: String, callId: String, raw: String): String {
        requireCurrent(permit, web = true)
        if (BotLiveNodeControl.reservesBrowser(permit.binding.taskId)) {
            return "Error: File downloads are unavailable on the selected node."
        }
        requireBotLiveActionAuthorization()
        val arguments = BotLiveActionsPolicy.arguments(raw) ?: return INVALID_DOWNLOAD
        val region = BotLiveActionsPolicy.displayRegion(arguments) ?: return INVALID_DOWNLOAD
        val month = BotLiveActionsPolicy.downloadMonth(arguments) ?: return INVALID_DOWNLOAD
        val page = BotLiveActionsPolicy.downloadPage(arguments) ?: return INVALID_DOWNLOAD
        if (!BotLiveWeb.downloadAvailable(ledger, permit, raw)) return INVALID_DOWNLOAD
        val sources = ledger.readActionSources(permit) ?: throw BotLiveYield("action_scope_unavailable")
        val origin = BotLiveWebRoutes.sourceUrl(sources.firstOrNull()?.text.orEmpty())
            ?.newBuilder()?.encodedPath("/")?.build()?.toString() ?: return INVALID_DOWNLOAD
        // A new decision can lift a download hold for one exact page and report.
        if (!BotLiveActionsPolicy.permitsDownloadConfirmation(sources, arguments)) {
            return "Error: The current request limits this download."
        }
        val access = (BotLiveWeb.observe(permit.binding, permit.stateVersion).first() as? BotLiveWebStatus.Visible)?.access
            ?: return "Error: Open the approved task page first."
        val stamp = BotLiveActionPage(access.state, page)
        if (!stamp.current()) return "Error: The approved page changed. Inspect the current page first."
        val spec = BotLiveActionsPolicy.downloadSpec(origin, month, region)
        val prepared = ledger.prepareAction(permit, spec) ?: throw BotLiveYield("action_not_current")
        if (prepared.status != BotLiveActionStatus.PREPARED) {
            return "Error: This operation already has a receipt. Check its status in the task."
        }
        val pending = BotLivePendingAction(ledger, permit, prepared, origin, month, region, stamp)
        if (!BotLiveActionConfirmations.offer(pending)) return "Error: This operation already awaits confirmation."
        try {
            val allowed = withTimeoutOrNull(CONFIRM_TIMEOUT_MS) {
                interruptible(permit, web = true, pageCurrent = stamp::current) { pending.response.await() }
            }
            if (allowed != true) throw BotLiveYield("action_confirmation_ended")
        } finally {
            BotLiveActionConfirmations.remove(pending)
        }

        requireCurrent(permit, web = true)
        requireBotLiveActionAuthorization()
        if (ledger.readActionSources(permit) != sources) throw BotLiveYield("action_scope_stale")
        if (!stamp.current() || !BotLiveWeb.downloadAvailable(ledger, permit, raw)) throw BotLiveYield("action_page_stale")
        val sent = ledger.beginAction(permit, spec) ?: throw BotLiveYield("action_confirmation_stale")
        return executeDownload(sent, permit, name, callId, raw, pending)
    }

    private suspend fun executeDownload(
        sent: BotLiveActionReceipt,
        permit: BotLivePermit,
        name: String,
        callId: String,
        raw: String,
        pending: BotLivePendingAction,
    ): String {
        val evidence = BotLiveDownloadEvidence(sent, pending.origin, pending.month, pending.region) {
            pending.page.current() && current(permit, web = true)
        }
        var settled = false
        try {
            withTimeoutOrNull(DISPATCH_TIMEOUT_MS) {
                interruptible(permit, web = true, pageCurrent = pending.page::current, onStale = { ledger.markActionUnknown(sent) }) {
                    withContext(evidence) { BotLiveWeb.dispatch(ledger, permit, name, callId, raw) }
                }
            } ?: throw BotLiveYield("action_outcome_unknown")
            val delivery = evidence.delivery ?: throw BotLiveYield("action_outcome_unknown")
            if (!ledger.recordConsumedFileReceipt(permit, sent, callId, delivery)) throw BotLiveYield("action_outcome_unknown")
            settled = true
            requireCurrent(permit, web = true)
            return "Verified report saved. Delivery ID: ${delivery.deliveryId}"
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Once sent, the ledger preserves the uncertainty without logging tool parameters or errors.
            throw BotLiveYield("action_outcome_unknown")
        } finally {
            if (!settled) withContext(NonCancellable) { ledger.markActionUnknown(sent) }
        }
    }

    private suspend fun <T> interruptible(
        permit: BotLivePermit,
        web: Boolean,
        pageCurrent: () -> Boolean = { true },
        onStale: suspend () -> Unit = {},
        invoke: suspend () -> T,
    ): T = coroutineScope {
        val operation = async {
            requireCurrent(permit, web)
            if (web) requireBotLiveActionAuthorization()
            currentCoroutineContext().ensureActive()
            if (!pageCurrent()) throw BotLiveYield("action_page_stale")
            invoke()
        }
        val watcher = async {
            while (pageCurrent() && current(permit, web)) {
                if (web && !originalAuthorizationCurrent()) break
                delay(FENCE_POLL_MS)
            }
        }
        try {
            select<T> {
                operation.onAwait { it }
                watcher.onAwait {
                    onStale()
                    throw BotLiveYield("action_not_current")
                }
            }
        } finally {
            watcher.cancel()
            operation.cancel()
        }
    }

    private suspend fun requireCurrent(permit: BotLivePermit, web: Boolean) {
        if (!current(permit, web)) throw BotLiveYield("action_not_current")
    }

    private suspend fun current(permit: BotLivePermit, web: Boolean): Boolean =
        BotLiveFeatures.enabled(permit.binding.botId) && (!web || BotLiveFeatures.web(permit.binding.botId)) &&
            ledger.canExecute(permit)

    private fun safeWebResult(result: String): String {
        val structured = BotLiveActionsPolicy.arguments(result) ?: return "Error: No readable page result."
        val data = structured["data"] as? JsonPrimitive ?: return structured.toString()
        return JsonObject(structured + ("data" to JsonPrimitive(ToolDataPrivacy.redactText(data.content)))).toString()
    }

    private companion object {
        const val CONFIRM_TIMEOUT_MS = 120_000L
        const val DISPATCH_TIMEOUT_MS = 90_000L
        const val FENCE_POLL_MS = 200L
        const val INVALID_DOWNLOAD = "Error: Select the approved site, report month and region in this task."
    }
}

/** Carries the original Runner's policy into a suspended native confirmation and its eventual dispatch. */
internal suspend fun <T> withBotLiveActionAuthorization(recheck: suspend () -> Unit, execute: suspend () -> T): T =
    withContext(BotLiveActionAuthorization(recheck)) { execute() }

private suspend fun requireBotLiveActionAuthorization() {
    val authorization = currentCoroutineContext()[BotLiveActionAuthorization] ?: throw BotLiveYield("runner_policy_unavailable")
    authorization.recheck()
}

private suspend fun originalAuthorizationCurrent(): Boolean = try {
    requireBotLiveActionAuthorization()
    true
} catch (_: BotLiveYield) {
    // The watcher stops the active bridge operation when the original authorization changes.
    false
}

private class BotLiveActionAuthorization(val recheck: suspend () -> Unit) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<BotLiveActionAuthorization>
}

internal suspend fun currentBotLiveDownload(): BotLiveActionReceipt? {
    val context = currentCoroutineContext()
    context.ensureActive()
    val evidence = context[BotLiveDownloadEvidence] ?: return null
    return evidence.sent.takeIf { evidence.current() && originalAuthorizationCurrent() }
}

internal suspend fun attestBotLiveDownload(receipt: BotLiveDeliveryReceipt): Boolean =
    currentCoroutineContext()[BotLiveDownloadEvidence]?.attest(receipt) == true

private class BotLiveDownloadEvidence(
    val sent: BotLiveActionReceipt,
    private val origin: String,
    private val month: YearMonth,
    private val region: String,
    val current: suspend () -> Boolean,
) : AbstractCoroutineContextElement(Key) {
    @Volatile var delivery: BotLiveDeliveryReceipt? = null
        private set

    @Synchronized
    fun attest(receipt: BotLiveDeliveryReceipt): Boolean {
        val sales = receipt.sales ?: return false
        val evidence = receipt.evidence
        if (receipt.comparison != null || sales.month != month.toString() ||
            BotLiveActionsPolicy.comparableRegion(sales.region) != region || evidence.approvedOrigin != origin ||
            !botLiveDeliveryId(receipt.deliveryId) || !botLiveDeliveryId(evidence.sha256) || evidence.byteCount <= 0L ||
            evidence.kind !in setOf(BotLiveDeliverySourceKind.PAGE_EXPORT, BotLiveDeliverySourceKind.PUBLIC_HTTPS)
        ) {
            return false
        }
        if (delivery != null) return delivery == receipt
        delivery = receipt
        return true
    }

    companion object Key : CoroutineContext.Key<BotLiveDownloadEvidence>
}
