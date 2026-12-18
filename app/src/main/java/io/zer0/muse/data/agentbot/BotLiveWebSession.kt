package io.zer0.muse.data.agentbot

import android.os.SystemClock
import android.view.ViewGroup
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.tools.BotLiveBrowserAuthority
import io.zer0.muse.tools.BotLiveBrowserBinding
import io.zer0.muse.tools.BotLiveBrowserBlock
import io.zer0.muse.tools.BotLiveBrowserCommand
import io.zer0.muse.tools.BotLiveBrowserGrant
import io.zer0.muse.tools.BotLiveBrowserHandBack
import io.zer0.muse.tools.BotLiveBrowserOpen
import io.zer0.muse.tools.BotLiveBrowserPhase
import io.zer0.muse.tools.BotLiveBrowserResult
import io.zer0.muse.tools.BotLiveBrowserSession
import io.zer0.muse.tools.BotLiveBrowserTarget
import io.zer0.muse.tools.BotLiveBrowserUiAccess
import io.zer0.muse.ui.common.SsrfGuard
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import okhttp3.HttpUrl
import java.util.UUID

internal sealed interface BotLiveWebStatus {
    data object NeedsAddress : BotLiveWebStatus
    data class Confirm(val id: String, val host: String, val account: Boolean) : BotLiveWebStatus
    data object Denied : BotLiveWebStatus
    data class Visible(val access: BotLiveBrowserUiAccess) : BotLiveWebStatus
    data class ManualOnly(val host: String, val canOpen: Boolean) : BotLiveWebStatus
    data object Closed : BotLiveWebStatus
}

/** The grant lives only for this native receipt, execution and isolated profile. */
internal class BotLiveWebSession(
    val permit: BotLivePermit,
    val grant: BotLiveBrowserGrant,
    private val featureEnabled: () -> Boolean,
    private val current: suspend (BotLivePermit) -> Boolean,
    private val closeProfile: (BotLiveBrowserBinding) -> Unit,
    private val canOpenExternal: suspend (HttpUrl) -> Boolean = { !SsrfGuard.isBlockedAsync(it.toString()) },
    private val controlScope: CoroutineScope? = null,
    private val queueControl: suspend (BotLiveBinding, Long, BotLiveCommandKind, String) -> Boolean = { _, _, _, _ -> false },
    private val humanCurrent: suspend (BotLiveBinding, Long, Long) -> Boolean = { _, _, _ -> false },
) {
    private val ticket = UUID.randomUUID().toString()
    private fun browserBinding(binding: BotLiveBinding) = binding.let {
        BotLiveBrowserBinding(
            it.botId, it.originSessionId, it.requestMessageId, it.taskId, it.runId, it.revision, it.spaceId,
            it.generation, grant.accountCheck?.accountScopeId ?: "public",
        )
    }

    @Volatile private var bound = browserBinding(permit.binding)

    @Volatile private var control: BotLiveWebControl = BotLiveWebControl.Automatic(permit)
    private var enterAfterTakeover = false
    val pageId = UUID.randomUUID().toString()
    private val modelReady = CompletableDeferred<Boolean>()
    private val manualCompleted = CompletableDeferred<Unit>()
    private val status = MutableStateFlow<BotLiveWebStatus>(
        BotLiveWebStatus.Confirm(ticket, grant.landing.host, grant.accountCheck != null),
    )
    val ui: StateFlow<BotLiveWebStatus> = status
    private var browser: BotLiveBrowserSession? = null
    private var systemLanding: HttpUrl? = null

    @Volatile private var allowed = false

    @Volatile private var closed = false
    private var awaitingReturn = false
    private val nativeMutation = MutableStateFlow(false)
    private var verifiedGeneration: Long? = null

    val authority = BotLiveBrowserAuthority { candidate, permission ->
        candidate == bound && locallyCurrent() && allowed && control.allows(permission)
    }

    fun locallyCurrent(): Boolean = !closed && !ProcessWriteGate.restoring &&
        ProcessWriteGate.generation == bound.writeGeneration && featureEnabled() &&
        SystemClock.elapsedRealtime() < grant.expiresAtElapsedMs

    private fun activePermit(): BotLivePermit? = (control as? BotLiveWebControl.Automatic)?.permit

    suspend fun stillCurrent(expected: BotLivePermit? = activePermit()): Boolean = expected != null &&
        activePermit() == expected && locallyCurrent() && current(expected) && activePermit() == expected && locallyCurrent()

    private suspend fun uiCurrent(): Boolean = when (val selected = control) {
        is BotLiveWebControl.Human -> locallyCurrent() && humanCurrent(selected.binding, selected.version, selected.sequence) &&
            control == selected && locallyCurrent()
        is BotLiveWebControl.Automatic -> stillCurrent(selected.permit)
        is BotLiveWebControl.Stopping, is BotLiveWebControl.Taking, is BotLiveWebControl.Holding, is BotLiveWebControl.Verified,
        is BotLiveWebControl.Returning,
        -> false
    }

    fun observeState(state: BotLiveState): Boolean {
        val previous = control
        val next = previous.observe(state) ?: return false
        if (next != previous) {
            control = next
            when (next) {
                is BotLiveWebControl.Stopping, is BotLiveWebControl.Holding -> browser?.protect()
                is BotLiveWebControl.Human -> {
                    if (previous is BotLiveWebControl.Returning || previous is BotLiveWebControl.Verified) browser?.protect()
                    tryEnterHuman()
                }
                is BotLiveWebControl.Automatic, is BotLiveWebControl.Taking, is BotLiveWebControl.Verified,
                is BotLiveWebControl.Returning,
                -> Unit
            }
        }
        return true
    }

    fun prepareControl(claim: BotLiveCommandClaim, state: BotLiveState): Boolean? {
        val active = browser ?: return null
        if (!locallyCurrent() || !allowed || active.isClosed) return false
        val next = control.prepare(claim, state)
        if (next == null) {
            if (claim.command.kind == BotLiveCommandKind.RETURN) {
                val holding = control.observe(state)
                if (holding is BotLiveWebControl.Holding) {
                    control = holding
                    active.protect()
                }
            }
            return false
        }
        if (next is BotLiveWebControl.Taking) active.protect()
        if (next is BotLiveWebControl.Returning && !active.isVerifiedPageAt(next.verified.pageGeneration)) return false
        if (!active.isDrained()) return false
        control = next
        return true
    }

    suspend fun acceptPermit(permit: BotLivePermit, state: BotLiveState): Boolean {
        if (stillCurrent(permit)) return true
        val active = browser ?: return false
        val returning = control as? BotLiveWebControl.Returning ?: return false
        if (!returning.canRebind(permit, state) || !locallyCurrent() || !current(permit) || control != returning) return false
        val next = browserBinding(permit.binding)
        if (!active.rebindVerifiedPage(bound, next, returning.verified.pageGeneration)) return false
        bound = next
        control = BotLiveWebControl.Automatic(permit)
        return stillCurrent(permit)
    }

    fun awaitingRebind(): Boolean = control is BotLiveWebControl.Returning

    private fun tryEnterHuman() {
        val active = browser ?: return
        if (enterAfterTakeover && control is BotLiveWebControl.Human && locallyCurrent() &&
            active.ui.requestTakeover(active.ui.state.value.pageGeneration)
        ) {
            enterAfterTakeover = false
        }
    }

    suspend fun decide(
        expected: BotLiveWebStatus.Confirm,
        approve: Boolean,
        open: (BotLiveBrowserBinding, BotLiveBrowserGrant, BotLiveBrowserAuthority) -> BotLiveBrowserOpen,
    ): Boolean {
        if (expected.id != ticket || status.value != expected || !stillCurrent() || status.value != expected) return false
        if (!approve) {
            status.value = BotLiveWebStatus.Denied
            modelReady.complete(false)
            return true
        }
        allowed = true
        when (val opened = open(bound, grant, authority)) {
            is BotLiveBrowserOpen.Opened -> {
                browser = opened.session
                status.value = BotLiveWebStatus.Visible(ValidatedAccess(opened.session.ui))
                modelReady.complete(true)
            }
            is BotLiveBrowserOpen.SystemBrowser -> {
                systemLanding = opened.trustedLanding
                status.value = BotLiveWebStatus.ManualOnly(grant.landing.host, canOpen = true)
            }
            BotLiveBrowserOpen.Rejected -> {
                allowed = false
                status.value = BotLiveWebStatus.ManualOnly(grant.landing.host, canOpen = false)
                modelReady.complete(false)
            }
        }
        return true
    }

    suspend fun external(launch: (HttpUrl) -> Boolean): Boolean {
        if (!stillCurrent() || !allowed) return false
        val url = systemLanding ?: return false
        if (!canOpenExternal(url) || !stillCurrent() || !allowed || modelReady.isCompleted) return false
        return launch(url).also { launched -> if (launched) finishManualPath() }
    }

    suspend fun external(expected: BotLiveBrowserUiAccess, url: HttpUrl, launch: (HttpUrl) -> Boolean): Boolean {
        if (!uiCurrent() || !allowed || url != grant.trustedFallback || !canOpenExternal(url) || !uiCurrent() ||
            !allowed || (status.value as? BotLiveWebStatus.Visible)?.access !== expected ||
            expected.state.value.phase != BotLiveBrowserPhase.SYSTEM_BROWSER || manualCompleted.isCompleted
        ) {
            return false
        }
        return launch(url).also { launched -> if (launched) finishManualPath() }
    }

    suspend fun useManualResult() {
        if (!uiCurrent()) return
        val active = browser
        if (status.value !is BotLiveWebStatus.ManualOnly && active?.ui?.state?.value?.phase !in manualResultPhases) return
        active?.useSystemBrowser()
        finishManualPath()
    }

    suspend fun waitUntilOpened(): Boolean {
        if (!modelReady.await()) return false
        return stillCurrent()
    }

    suspend fun awaitAutomation(expected: BotLivePermit? = activePermit()): Boolean {
        if (!stillCurrent(expected)) return false
        if (status.value is BotLiveWebStatus.Confirm && !waitUntilOpened()) return false
        val access = browser?.ui ?: return false
        val phase = combine(access.state, nativeMutation) { state, busy -> state.phase.takeUnless { busy } }
            .first { it != null && it !in userPhases }
        if (phase == BotLiveBrowserPhase.SYSTEM_BROWSER) manualCompleted.await()
        return phase == BotLiveBrowserPhase.AUTOMATIC && stillCurrent(expected)
    }

    suspend fun execute(command: BotLiveBrowserCommand, expected: BotLivePermit? = activePermit()): BotLiveBrowserResult {
        if (!awaitAutomation(expected) || !stillCurrent(expected)) return BotLiveBrowserResult.Blocked(BotLiveBrowserBlock.STALE)
        val active = browser ?: return BotLiveBrowserResult.Blocked(BotLiveBrowserBlock.UNAVAILABLE)
        val mapped = when (command) {
            is BotLiveBrowserCommand.Click -> if (grant.targets[command.target] is BotLiveBrowserTarget.Filter) {
                BotLiveBrowserCommand.ApplyFilter(command.target)
            } else {
                command
            }
            is BotLiveBrowserCommand.Navigate, is BotLiveBrowserCommand.Read, is BotLiveBrowserCommand.Fill,
            is BotLiveBrowserCommand.ApplyFilter,
            -> command
        }
        return active.tools.execute(active.ui.state.value.pageGeneration, mapped).let {
            if (stillCurrent(expected)) it else BotLiveBrowserResult.Blocked(BotLiveBrowserBlock.STALE)
        }
    }

    suspend fun snapshot(expected: BotLivePermit? = activePermit()): BotLiveBrowserResult {
        if (!awaitAutomation(expected)) return BotLiveBrowserResult.Blocked(BotLiveBrowserBlock.STALE)
        val state = browser?.ui?.state?.value ?: return BotLiveBrowserResult.Blocked(BotLiveBrowserBlock.UNAVAILABLE)
        if (!state.hasPreview) return BotLiveBrowserResult.Blocked(BotLiveBrowserBlock.UNVERIFIED)
        return BotLiveBrowserResult.Ready(state.pageGeneration)
    }

    fun publicPage(pageGeneration: Long): HttpUrl? = browser?.publicPage(pageGeneration)

    fun publicDownloadUrl(pageGeneration: Long, url: String): HttpUrl? = browser?.publicDownloadUrl(pageGeneration, url)

    fun isCurrentPage(permit: BotLivePermit, generation: Long): Boolean = locallyCurrent() && allowed &&
        activePermit() == permit && browser?.ui?.state?.value?.let {
            it.phase == BotLiveBrowserPhase.AUTOMATIC && it.hasPreview && it.pageGeneration == generation
        } == true

    fun matchesView(binding: BotLiveBinding, version: Long): Boolean = when (val mode = control) {
        is BotLiveWebControl.Automatic -> mode.permit.binding == binding && mode.permit.stateVersion == version
        is BotLiveWebControl.Human -> mode.binding == binding && mode.version == version
        is BotLiveWebControl.Stopping, is BotLiveWebControl.Taking, is BotLiveWebControl.Holding, is BotLiveWebControl.Verified,
        is BotLiveWebControl.Returning,
        -> false
    }

    suspend fun awaitVerifiedReturn(): Boolean {
        val active = browser ?: return false
        awaitingReturn = true
        return try {
            awaitAutomation() && verifiedGeneration == active.ui.state.value.pageGeneration
        } finally {
            awaitingReturn = false
        }
    }

    fun close() {
        closed = true
        allowed = false
        if (browser != null) closeProfile(bound)
        status.value = BotLiveWebStatus.Closed
        modelReady.complete(false)
        manualCompleted.complete(Unit)
    }

    fun fence() {
        allowed = false
        closed = true
    }

    private fun finishManualPath() {
        modelReady.complete(false)
        manualCompleted.complete(Unit)
    }

    private inner class ValidatedAccess(private val access: BotLiveBrowserUiAccess) : BotLiveBrowserUiAccess by access {
        override fun attach(container: ViewGroup, pageGeneration: Long): Boolean =
            access.attach(container, pageGeneration).also { attached -> if (attached) tryEnterHuman() }

        override fun requestTakeover(pageGeneration: Long): Boolean {
            if (nativeMutation.value || !locallyCurrent() || !allowed || access.state.value.pageGeneration != pageGeneration) return false
            val lifecycle = controlScope
            if (lifecycle != null) {
                when (val mode = control) {
                    is BotLiveWebControl.Automatic -> {
                        if (enterAfterTakeover) return false
                        enterAfterTakeover = true
                        lifecycle.launch {
                            if (!stillCurrent(mode.permit) || !queueControl(
                                    mode.permit.binding, mode.permit.stateVersion,
                                    BotLiveCommandKind.TAKEOVER, UUID.randomUUID().toString(),
                                )
                            ) {
                                enterAfterTakeover = false
                            }
                        }
                        return true
                    }
                    is BotLiveWebControl.Human -> {
                        lifecycle.launch {
                            if (uiCurrent() && control == mode && access.requestTakeover(pageGeneration)) verifiedGeneration = null
                        }
                        return true
                    }
                    is BotLiveWebControl.Stopping, is BotLiveWebControl.Taking, is BotLiveWebControl.Holding, is BotLiveWebControl.Verified,
                    is BotLiveWebControl.Returning,
                    -> return false
                }
            }
            if (!access.requestTakeover(pageGeneration)) return false
            verifiedGeneration = null
            return true
        }

        override fun resumePublic(pageGeneration: Long): Boolean = !awaitingReturn && !nativeMutation.value &&
            locallyCurrent() && allowed && activePermit() != null && access.resumePublic(pageGeneration)

        override suspend fun handBack(pageGeneration: Long): BotLiveBrowserHandBack {
            val stale = BotLiveBrowserHandBack.Blocked(BotLiveBrowserBlock.STALE)
            if (nativeMutation.value) return stale
            nativeMutation.value = true
            return try {
                if (!uiCurrent() || !allowed) return stale
                val result = access.handBack(pageGeneration)
                if (!uiCurrent()) return stale
                if (result is BotLiveBrowserHandBack.AccountVerified) {
                    val state = access.state.value
                    if (state.phase != BotLiveBrowserPhase.AUTOMATIC || state.pageGeneration != result.pageGeneration) return stale
                    verifiedGeneration = result.pageGeneration
                    if (controlScope != null) {
                        val human = control as? BotLiveWebControl.Human ?: return stale
                        val actionId = UUID.randomUUID().toString()
                        val verified = BotLiveWebControl.Verified(human, actionId, result.pageGeneration)
                        control = verified
                        if (!queueControl(human.binding, human.version, BotLiveCommandKind.RETURN, actionId)) {
                            if (control == verified) {
                                browser?.protect()
                                control = human
                            }
                            return stale
                        }
                    }
                }
                result
            } finally {
                nativeMutation.value = false
            }
        }

        override fun trustedSystemBrowser(pageGeneration: Long): HttpUrl? =
            if (locallyCurrent() && allowed) access.trustedSystemBrowser(pageGeneration) else null
    }

    private companion object {
        val userPhases = setOf(
            BotLiveBrowserPhase.DRAINING,
            BotLiveBrowserPhase.NEEDS_HUMAN,
            BotLiveBrowserPhase.HUMAN,
            BotLiveBrowserPhase.RECHECKING,
            BotLiveBrowserPhase.PAUSED,
        )
        val manualResultPhases = setOf(
            BotLiveBrowserPhase.PAUSED,
            BotLiveBrowserPhase.NEEDS_HUMAN,
            BotLiveBrowserPhase.SYSTEM_BROWSER,
        )
    }
}
