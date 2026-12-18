package io.zer0.muse.data.plugin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtensionCapabilityAuditContractTest {

    @Test
    fun `fiveAxisStatus tracks operational readiness and distinguishes failure states`() {
        val healthy = ExtensionFiveAxisStatus(
            installed = true,
            connected = true,
            visibleToAssistant = true,
            permitted = true,
            lastSucceededAt = 1_700_000_000_000L,
        )
        assertTrue(healthy.isOperational)
        assertEquals(1_700_000_000_000L, healthy.lastSucceededAt)
        assertEquals(ExtensionAvailabilityState.ENABLED, healthy.deriveAvailability())
        assertEquals(
            ExtensionAvailabilityState.MISSING_DEPENDENCY,
            healthy.deriveAvailability(hasMissingDependency = true),
        )
        assertEquals(
            ExtensionAvailabilityState.ISOLATED,
            healthy.deriveAvailability(isolated = true),
        )

        val unpermitted = healthy.copy(permitted = false)
        assertFalse(unpermitted.isOperational)
        assertEquals(ExtensionAvailabilityState.MISSING_PERMISSION, unpermitted.deriveAvailability())

        val disconnected = healthy.copy(connected = false)
        assertFalse(disconnected.isOperational)
        assertEquals(ExtensionAvailabilityState.DISCONNECTED, disconnected.deriveAvailability())

        val hidden = healthy.copy(visibleToAssistant = false)
        assertFalse(hidden.isOperational)
        assertEquals(ExtensionAvailabilityState.DISABLED, hidden.deriveAvailability())

        val uninstalled = healthy.copy(installed = false)
        assertFalse(uninstalled.isOperational)
        assertEquals(ExtensionAvailabilityState.DISABLED, uninstalled.deriveAvailability())
    }

    @Test
    fun `filterExtensionCatalog distinguishes same-name plugin skill and mcp entries`() {
        val operational = ExtensionFiveAxisStatus(
            installed = true,
            connected = true,
            visibleToAssistant = true,
            permitted = true,
            lastSucceededAt = 100L,
        )
        val entries = listOf(
            ExtensionCatalogEntry(
                entryId = "plugin.search",
                displayName = "WebSearch",
                kind = ExtensionCatalogKind.PLUGIN,
                sourceKind = ExtensionSourceKind.LOCAL_PACKAGE,
                sourceEnabled = true,
                status = operational,
            ),
            ExtensionCatalogEntry(
                entryId = "skill.search",
                displayName = "WebSearch",
                kind = ExtensionCatalogKind.SKILL,
                sourceKind = ExtensionSourceKind.PROJECT_WORKSPACE,
                sourceEnabled = true,
                status = operational,
            ),
            ExtensionCatalogEntry(
                entryId = "mcp.search",
                displayName = "WebSearch",
                kind = ExtensionCatalogKind.MCP,
                sourceKind = ExtensionSourceKind.REMOTE_CONNECTOR,
                sourceEnabled = true,
                status = operational,
            ),
        )

        val all = filterExtensionCatalog(entries)
        assertEquals(3, all.size)
        assertEquals(
            listOf(ExtensionCatalogKind.PLUGIN, ExtensionCatalogKind.SKILL, ExtensionCatalogKind.MCP),
            all.map { it.kind },
        )

        val skillsOnly = filterExtensionCatalog(entries, kind = ExtensionCatalogKind.SKILL)
        assertEquals(listOf("skill.search"), skillsOnly.map { it.entryId })
    }

    @Test
    fun `filterExtensionCatalog disabling market hides remote market items without disabling local packages`() {
        val installedLocal = ExtensionCatalogEntry(
            entryId = "local.pkg",
            displayName = "LocalPack",
            kind = ExtensionCatalogKind.PLUGIN,
            sourceKind = ExtensionSourceKind.LOCAL_PACKAGE,
            sourceEnabled = true,
            status = ExtensionFiveAxisStatus(true, true, true, true, 50L),
        )
        val installedMarket = ExtensionCatalogEntry(
            entryId = "market.installed",
            displayName = "InstalledMarket",
            kind = ExtensionCatalogKind.PLUGIN,
            sourceKind = ExtensionSourceKind.MARKET,
            sourceEnabled = true,
            status = ExtensionFiveAxisStatus(true, true, true, true, 60L),
        )
        val uninstalledMarket = ExtensionCatalogEntry(
            entryId = "market.remote",
            displayName = "RemoteCatalogOnly",
            kind = ExtensionCatalogKind.PLUGIN,
            sourceKind = ExtensionSourceKind.MARKET,
            sourceEnabled = true,
            status = ExtensionFiveAxisStatus(false, false, true, false, null),
        )

        val filtered = filterExtensionCatalog(
            entries = listOf(installedLocal, installedMarket, uninstalledMarket),
            marketSourceEnabled = false,
        )
        assertEquals(listOf("market.installed", "local.pkg"), filtered.map { it.entryId })
    }

    @Test
    fun `filterExtensionCatalog isolates per-assistant visibility without cross-talk`() {
        val status = ExtensionFiveAxisStatus(true, true, true, true, 200L)
        val skillA = ExtensionCatalogEntry(
            entryId = "skill.a",
            displayName = "SkillA",
            kind = ExtensionCatalogKind.SKILL,
            sourceKind = ExtensionSourceKind.LOCAL_PACKAGE,
            sourceEnabled = true,
            status = status,
            assistantScopes = setOf("assistant-1"),
        )
        val skillB = ExtensionCatalogEntry(
            entryId = "skill.b",
            displayName = "SkillB",
            kind = ExtensionCatalogKind.SKILL,
            sourceKind = ExtensionSourceKind.LOCAL_PACKAGE,
            sourceEnabled = true,
            status = status,
            assistantScopes = setOf("assistant-2"),
        )
        val globalSkill = ExtensionCatalogEntry(
            entryId = "skill.global",
            displayName = "SkillGlobal",
            kind = ExtensionCatalogKind.SKILL,
            sourceKind = ExtensionSourceKind.BUILT_IN,
            sourceEnabled = true,
            status = status,
            assistantScopes = emptySet(),
        )

        val forFirst = filterExtensionCatalog(listOf(skillA, skillB, globalSkill), assistantId = "assistant-1")
        val forSecond = filterExtensionCatalog(listOf(skillA, skillB, globalSkill), assistantId = "assistant-2")
        assertEquals(listOf("skill.a", "skill.global"), forFirst.map { it.entryId })
        assertEquals(listOf("skill.b", "skill.global"), forSecond.map { it.entryId })
    }

    @Test
    fun `analyzeExtensionUpgrade holds active version when new permissions require approval`() {
        val plan = analyzeExtensionUpgrade(
            ExtensionUpgradeRequest(
                extensionId = "ext.calendar",
                activeVersion = "1.2.0",
                candidateVersion = "1.3.0",
                currentlyApprovedPermissions = setOf("calendar.read", "ui.card"),
                candidateRequestedPermissions = setOf("calendar.read", "calendar.write", "network.http"),
                userApprovedNewPermissions = false,
            ),
        )

        assertEquals(ExtensionUpgradeStage.REQUIRES_PERMISSION_APPROVAL, plan.stage)
        assertEquals("1.2.0", plan.activeVersionAfterEval)
        assertEquals("1.3.0", plan.pendingCandidateVersion)
        assertEquals(setOf("calendar.write", "network.http"), plan.newlyRequestedPermissions)
        assertEquals(setOf("calendar.read"), plan.retainedPermissions)
        assertEquals(setOf("ui.card"), plan.droppedPermissions)
        assertNull(plan.rollbackReason)
    }

    @Test
    fun `analyzeExtensionUpgrade applies candidate once new permissions are approved or unchanged`() {
        val approved = analyzeExtensionUpgrade(
            ExtensionUpgradeRequest(
                extensionId = "ext.calendar",
                activeVersion = "1.2.0",
                candidateVersion = "1.3.0",
                currentlyApprovedPermissions = setOf("calendar.read"),
                candidateRequestedPermissions = setOf("calendar.read", "calendar.write"),
                userApprovedNewPermissions = true,
            ),
        )
        assertEquals(ExtensionUpgradeStage.READY_AUTO_APPLY, approved.stage)
        assertEquals("1.3.0", approved.activeVersionAfterEval)
        assertNull(approved.pendingCandidateVersion)

        val samePerms = analyzeExtensionUpgrade(
            ExtensionUpgradeRequest(
                extensionId = "ext.calendar",
                activeVersion = "1.3.0",
                candidateVersion = "1.3.1",
                currentlyApprovedPermissions = setOf("calendar.read", "calendar.write"),
                candidateRequestedPermissions = setOf("calendar.read"),
                userApprovedNewPermissions = false,
            ),
        )
        assertEquals(ExtensionUpgradeStage.READY_AUTO_APPLY, samePerms.stage)
        assertEquals("1.3.1", samePerms.activeVersionAfterEval)
        assertTrue(samePerms.newlyRequestedPermissions.isEmpty())
    }

    @Test
    fun `analyzeExtensionUpgrade rolls back atomically on digest unpack or self-check failure`() {
        val failureStatuses = listOf(
            UpgradeSelfCheckStatus.DIGEST_MISMATCH,
            UpgradeSelfCheckStatus.UNPACK_INTERRUPTED,
            UpgradeSelfCheckStatus.SELF_CHECK_FAILED,
        )
        failureStatuses.forEach { failure ->
            val plan = analyzeExtensionUpgrade(
                ExtensionUpgradeRequest(
                    extensionId = "ext.runtime",
                    activeVersion = "2.0.0",
                    candidateVersion = "2.1.0",
                    currentlyApprovedPermissions = setOf("storage.read"),
                    candidateRequestedPermissions = setOf("storage.read"),
                    userApprovedNewPermissions = true,
                    selfCheckStatus = failure,
                ),
            )
            assertEquals(ExtensionUpgradeStage.ROLLED_BACK_TO_PREVIOUS, plan.stage)
            assertEquals("2.0.0", plan.activeVersionAfterEval)
            assertNull(plan.pendingCandidateVersion)
            assertEquals(failure, plan.rollbackReason)
        }
    }

    @Test
    fun `isolationGuard isolates only faulty extension after consecutive faults`() {
        var clock = 10_000L
        val guard = ExtensionIsolationGuard(faultThreshold = 3, cooldownMs = 30_000L, nowMs = { clock })

        val badTicket = guard.issueRunTicket("ext.bad", "session-1")
        val goodTicket = guard.issueRunTicket("ext.good", "session-1")
        assertNotNull(badTicket)
        assertNotNull(goodTicket)

        guard.recordFault("ext.bad", ExtensionFaultKind.TIMEOUT)
        guard.recordFault("ext.bad", ExtensionFaultKind.CRASH)
        assertFalse(guard.snapshot("ext.bad").isolated)

        val tripped = guard.recordFault("ext.bad", ExtensionFaultKind.TIMEOUT)
        assertTrue(tripped.isolated)
        assertEquals(3, tripped.consecutiveFaults)
        assertEquals(ExtensionFaultKind.TIMEOUT, tripped.lastFaultKind)
        assertEquals(40_000L, tripped.isolatedUntilMs)

        // Faulty extension cannot issue new tickets and its old ticket is rejected.
        assertNull(guard.issueRunTicket("ext.bad", "session-1"))
        val badValidation = guard.validateTicket(checkNotNull(badTicket))
        assertEquals(TicketValidationResult.Rejected(TicketInvalidationReason.CIRCUIT_OPEN), badValidation)

        // Healthy extension stays completely unaffected.
        assertFalse(guard.snapshot("ext.good").isolated)
        assertEquals(TicketValidationResult.Valid, guard.validateTicket(checkNotNull(goodTicket)))
        assertNotNull(guard.issueRunTicket("ext.good", "session-2"))
    }

    @Test
    fun `isolationGuard invalidates tickets on disable unload revoke and keeps old tickets dead after restore`() {
        val guard = ExtensionIsolationGuard(nowMs = { 5_000L })

        val disabledTicket = checkNotNull(guard.issueRunTicket("ext.a", "sess-1"))
        guard.invalidateOnLifecycleChange("ext.a", TicketInvalidationReason.DISABLED)
        assertEquals(
            TicketValidationResult.Rejected(TicketInvalidationReason.DISABLED),
            guard.validateTicket(disabledTicket),
        )
        assertNull(guard.issueRunTicket("ext.a", "sess-1"))

        guard.restoreExtension("ext.a")
        // Re-enabling issues a fresh generation; tickets from before disable must stay invalid.
        assertEquals(
            TicketValidationResult.Rejected(TicketInvalidationReason.DISABLED),
            guard.validateTicket(disabledTicket),
        )
        val freshTicket = checkNotNull(guard.issueRunTicket("ext.a", "sess-1"))
        assertEquals(TicketValidationResult.Valid, guard.validateTicket(freshTicket))

        guard.invalidateOnLifecycleChange("ext.a", TicketInvalidationReason.UNLOADED)
        assertEquals(
            TicketValidationResult.Rejected(TicketInvalidationReason.UNLOADED),
            guard.validateTicket(freshTicket),
        )
    }

    @Test
    fun `isolationGuard clears extension memory derivations on revoke and blocks subsequent writes`() {
        val guard = ExtensionIsolationGuard(nowMs = { 1_000L })

        assertTrue(
            guard.registerMemoryDerivation(
                ExtensionMemoryDerivation("m-1", "ext.alpha", "alpha fact 1", 1_000L),
            ),
        )
        assertTrue(
            guard.registerMemoryDerivation(
                ExtensionMemoryDerivation("m-2", "ext.alpha", "alpha fact 2", 1_010L),
            ),
        )
        assertTrue(
            guard.registerMemoryDerivation(
                ExtensionMemoryDerivation("m-3", "ext.beta", "beta fact 1", 1_020L),
            ),
        )

        val clearedCount = guard.invalidateOnLifecycleChange("ext.alpha", TicketInvalidationReason.REVOKED)
        assertEquals(2, clearedCount)
        assertTrue(guard.listMemoryDerivations("ext.alpha").isEmpty())
        assertEquals(1, guard.listMemoryDerivations("ext.beta").size)

        // Revoked extension cannot contribute further memory derivations.
        assertFalse(
            guard.registerMemoryDerivation(
                ExtensionMemoryDerivation("m-4", "ext.alpha", "after revoke", 1_050L),
            ),
        )
    }

    @Test
    fun `isolationGuard recovers after cooldown expiry and resets streak on success`() {
        var clock = 1_000L
        val guard = ExtensionIsolationGuard(faultThreshold = 2, cooldownMs = 5_000L, nowMs = { clock })

        guard.recordFault("ext.flaky", ExtensionFaultKind.CRASH)
        guard.recordFault("ext.flaky", ExtensionFaultKind.CRASH)
        assertTrue(guard.snapshot("ext.flaky").isolated)
        assertNull(guard.issueRunTicket("ext.flaky", "sess-1"))

        clock = 6_000L
        assertFalse(guard.snapshot("ext.flaky").isolated)
        val probeTicket = guard.issueRunTicket("ext.flaky", "sess-1")
        assertNotNull(probeTicket)

        val recovered = guard.recordSuccess("ext.flaky")
        assertEquals(0, recovered.consecutiveFaults)
        assertFalse(recovered.isolated)
        assertNull(recovered.lastFaultKind)
    }

    @Test
    fun `resolvePluginSlashCommand disambiguates same-name commands by source extension`() {
        val bindings = listOf(
            SlashCommandBinding("summarize", "ext.zeta", "Zeta Notes", "runSummarize"),
            SlashCommandBinding("summarize", "ext.alpha", "Alpha Reader", "summarizePage"),
        )

        val ambiguous = resolvePluginSlashCommand("/summarize", bindings)
        val candidates = when (ambiguous) {
            is SlashCommandResolution.Ambiguous -> ambiguous.candidates
            is SlashCommandResolution.Resolved, is SlashCommandResolution.NotFound ->
                error("Expected ambiguous command resolution, got $ambiguous")
        }
        assertEquals(listOf("ext.alpha", "ext.zeta"), candidates.map { it.extensionId })

        val chosen = resolvePluginSlashCommand(
            rawCommand = "/SUMMARIZE",
            bindings = bindings,
            preferredExtensionId = "ext.zeta",
        )
        assertEquals(
            SlashCommandResolution.Resolved(bindings.first()),
            chosen,
        )
    }

    @Test
    fun `resolvePluginSlashCommand releases commands on uninstall and prevents silent hijack`() {
        val afterUninstall = listOf(
            SlashCommandBinding("export", "ext.alpha", "Alpha", "exportAlpha", installed = false, enabled = true),
            SlashCommandBinding("export", "ext.beta", "Beta", "exportBeta", installed = true, enabled = true),
        )

        // Unqualified call resolves cleanly to the remaining installed extension.
        val resolved = resolvePluginSlashCommand("/export", afterUninstall)
        assertEquals(SlashCommandResolution.Resolved(afterUninstall[1]), resolved)

        // Explicit target pointing to the uninstalled extension must not silently route to ext.beta.
        val targeted = resolvePluginSlashCommand(
            rawCommand = "/export",
            bindings = afterUninstall,
            preferredExtensionId = "ext.alpha",
        )
        assertEquals(SlashCommandResolution.NotFound("export"), targeted)

        // Disabling the last extension releases the command completely.
        val allDisabled = afterUninstall.map { it.copy(enabled = false) }
        assertEquals(SlashCommandResolution.NotFound("export"), resolvePluginSlashCommand("/export", allDisabled))
    }

    @Test
    fun `validateInteractiveCardUpdate blocks cross-session rebind spoofing stale revision and revocation`() {
        val identity = InteractiveCardIdentity(
            cardId = "card-42",
            sourceExtensionId = "ext.tasks",
            originSessionId = "session-origin",
            revision = 3L,
        )

        val valid = validateInteractiveCardUpdate(
            existing = identity,
            update = InteractiveCardUpdateRequest("card-42", "ext.tasks", "session-origin", 3L),
        )
        assertEquals(CardIdentityValidationResult.Accepted, valid)

        val crossSession = validateInteractiveCardUpdate(
            existing = identity,
            update = InteractiveCardUpdateRequest("card-42", "ext.tasks", "session-other", 3L),
        )
        assertEquals(
            CardIdentityValidationResult.Rejected(
                reason = CardRejectionReason.CROSS_SESSION_REBIND_DENIED,
                preserveReadOnlyContent = true,
            ),
            crossSession,
        )

        val spoofedSource = validateInteractiveCardUpdate(
            existing = identity,
            update = InteractiveCardUpdateRequest("card-42", "ext.evil", "session-origin", 3L),
        )
        assertEquals(
            CardIdentityValidationResult.Rejected(
                reason = CardRejectionReason.SOURCE_EXTENSION_MISMATCH,
                preserveReadOnlyContent = true,
            ),
            spoofedSource,
        )

        val staleRevision = validateInteractiveCardUpdate(
            existing = identity,
            update = InteractiveCardUpdateRequest("card-42", "ext.tasks", "session-origin", 2L),
        )
        assertEquals(
            CardIdentityValidationResult.Rejected(
                reason = CardRejectionReason.STALE_REVISION,
                preserveReadOnlyContent = true,
            ),
            staleRevision,
        )

        val revoked = validateInteractiveCardUpdate(
            existing = identity.copy(extensionRevoked = true),
            update = InteractiveCardUpdateRequest("card-42", "ext.tasks", "session-origin", 3L),
        )
        assertEquals(
            CardIdentityValidationResult.Rejected(
                reason = CardRejectionReason.EXTENSION_REVOKED,
                preserveReadOnlyContent = true,
            ),
            revoked,
        )
    }
}
