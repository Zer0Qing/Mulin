package io.zer0.muse.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserSessionGuardContractTest {

    @Test
    fun `closing tabs or clearing data in session A never affects session B`() {
        val guard = BrowserSessionTabGuard()
        val tabA = guard.openUserTab("session-A", "https://portal.example.test/home", "Portal A")
        val tabB = guard.openUserTab("session-B", "https://portal.example.test/home", "Portal B")
        guard.recordSessionLogin("session-A", "https://portal.example.test/login")
        guard.recordSessionLogin("session-B", "https://portal.example.test/login")

        assertTrue(guard.closeTab("session-A", tabA.tabId))
        assertTrue(guard.tabsForSession("session-A").isEmpty())
        assertEquals(listOf(tabB), guard.tabsForSession("session-B"))
        assertEquals(tabB.tabId, guard.getActiveTab("session-B")?.tabId)

        guard.clearBrowsingData(
            scope = BrowserDataClearScope.SINGLE_SITE_IN_SESSION,
            sessionId = "session-A",
            siteUrl = "https://portal.example.test/",
        )
        assertFalse(guard.isSiteLoggedIn("session-A", "https://portal.example.test/"))
        assertTrue(guard.isSiteLoggedIn("session-B", "https://portal.example.test/"))
    }

    @Test
    fun `element action rejects stale snapshot version after DOM repaint or navigation`() {
        val guard = BrowserSessionTabGuard()
        val tab = guard.openUserTab("session-1", "https://shop.example.test/cart", "Cart")
        val initialVersion = tab.snapshotVersion

        val ok = guard.validateElementAction("session-1", tab.tabId, initialVersion, "btn-checkout")
        assertTrue(ok is ElementActionValidation.Valid)

        val repainted = guard.recordDomRepaint("session-1", tab.tabId)
        checkNotNull(repainted)
        assertEquals(initialVersion + 1L, repainted.snapshotVersion)

        val staleAfterRepaint = guard.validateElementAction("session-1", tab.tabId, initialVersion, "btn-checkout")
        check(staleAfterRepaint is ElementActionValidation.RejectedStaleSnapshot)
        assertTrue(staleAfterRepaint.requiresResnapshot)
        assertEquals(initialVersion, staleAfterRepaint.expectedVersion)
        assertEquals(repainted.snapshotVersion, staleAfterRepaint.actualVersion)

        val navigated = guard.recordNavigation("session-1", tab.tabId, "https://shop.example.test/checkout")
        checkNotNull(navigated)
        val staleAfterNav = guard.validateElementAction("session-1", tab.tabId, repainted.snapshotVersion, "btn-checkout")
        assertTrue(staleAfterNav is ElementActionValidation.RejectedStaleSnapshot)
    }

    @Test
    fun `agent page opens in new tab when active tab has unsaved form draft`() {
        val guard = BrowserSessionTabGuard()
        val formTab = guard.openUserTab(
            sessionId = "session-form",
            url = "https://forms.example.test/apply",
            title = "Application Form",
            hasUnsavedFormDraft = true,
            formDraftSummary = "已填写 6 项字段",
        )

        val opened = guard.openAgentPage(
            sessionId = "session-form",
            url = "https://docs.example.test/reference",
            title = "Reference",
        )
        check(opened is AgentTabOpenResult.OpenedInNewTabPreservingDraft)
        assertNotEquals(formTab.tabId, opened.newTab.tabId)
        assertEquals(formTab.tabId, opened.preservedDraftTab.tabId)
        assertTrue(opened.preservedDraftTab.hasUnsavedFormDraft)
        assertEquals(2, guard.tabsForSession("session-form").size)
        assertEquals("已填写 6 项字段", guard.findTab("session-form", formTab.tabId)?.formDraftSummary)
    }

    @Test
    fun `cross origin redirect blocks local file upload and sensitive form submission`() {
        val uploadRedirected = verifyBrowserActionOrigin(
            BrowserOriginCheckRequest(
                actionType = BrowserSensitiveActionType.LOCAL_FILE_UPLOAD,
                approvedUrl = "https://trusted.example.test/upload",
                currentPageUrl = "https://evil.example.test/upload",
                approvedViaSystemPicker = true,
                approvedFileUri = "content://picker/doc/12",
                currentFileUri = "content://picker/doc/12",
            ),
        )
        check(uploadRedirected is BrowserOriginVerdict.BlockedCrossOriginRedirect)
        assertEquals("https://trusted.example.test", uploadRedirected.approvedOrigin)
        assertEquals("https://evil.example.test", uploadRedirected.actualOrigin)
        assertFalse(uploadRedirected.delivered)

        val formRedirected = verifyBrowserActionOrigin(
            BrowserOriginCheckRequest(
                actionType = BrowserSensitiveActionType.SENSITIVE_FORM_SUBMIT,
                approvedUrl = "https://bank.example.test:443/transfer",
                currentPageUrl = "http://bank.example.test/transfer",
            ),
        )
        check(formRedirected is BrowserOriginVerdict.BlockedCrossOriginRedirect)
        assertFalse(formRedirected.delivered)

        val unpickedUpload = verifyBrowserActionOrigin(
            BrowserOriginCheckRequest(
                actionType = BrowserSensitiveActionType.LOCAL_FILE_UPLOAD,
                approvedUrl = "https://trusted.example.test/upload",
                currentPageUrl = "https://trusted.example.test/upload?step=2",
                approvedViaSystemPicker = false,
                approvedFileUri = "content://picker/doc/12",
                currentFileUri = "content://picker/doc/12",
            ),
        )
        check(unpickedUpload is BrowserOriginVerdict.BlockedUnverifiedFileUpload)
        assertFalse(unpickedUpload.delivered)

        val validUpload = verifyBrowserActionOrigin(
            BrowserOriginCheckRequest(
                actionType = BrowserSensitiveActionType.LOCAL_FILE_UPLOAD,
                approvedUrl = "https://TRUSTED.example.test:443/upload",
                currentPageUrl = "https://trusted.example.test/upload/confirm",
                approvedViaSystemPicker = true,
                approvedFileUri = "content://picker/doc/12",
                currentFileUri = "content://picker/doc/12",
            ),
        )
        assertTrue(validUpload is BrowserOriginVerdict.Allowed)
    }

    @Test
    fun `close panel keeps browser running while stop browser terminates runtime state`() {
        val initial = BrowserPanelRuntimeState(
            sessionId = "sess-live",
            panelVisible = true,
            browserRunning = true,
            previewStatus = BrowserPreviewStatus.LIVE_RUNNING,
        )

        val closedPanel = applyBrowserControlAction(initial, BrowserControlAction.CLOSE_PANEL)
        assertFalse(closedPanel.panelVisible)
        assertTrue(closedPanel.browserRunning)
        assertEquals(BrowserPreviewStatus.LIVE_RUNNING, closedPanel.previewStatus)

        val stopped = applyBrowserControlAction(initial, BrowserControlAction.STOP_BROWSER)
        assertFalse(stopped.panelVisible)
        assertFalse(stopped.browserRunning)
        assertEquals(BrowserPreviewStatus.STOPPED, stopped.previewStatus)
    }

    @Test
    fun `external link allowlist supports per site grant and immediate revocation`() {
        val allowlist = ExternalLinkAllowlistGuard()
        val url = "https://partner.example.test/article/1"

        assertTrue(allowlist.checkLink(url) is ExternalLinkDecision.RequireConfirmation)

        val granted = allowlist.grantSite("https://partner.example.test/other")
        assertEquals("https://partner.example.test", granted)
        assertTrue(allowlist.checkLink(url) is ExternalLinkDecision.AllowedBySiteGrant)
        assertTrue(allowlist.checkLink("https://other.example.test/page") is ExternalLinkDecision.RequireConfirmation)

        assertTrue(allowlist.revokeSite(url))
        assertTrue(allowlist.checkLink(url) is ExternalLinkDecision.RequireConfirmation)
        assertTrue(allowlist.listGrantedOrigins().isEmpty())
    }

    @Test
    fun `diagnostic redaction strips credentials tokens and form inputs while preserving errors`() {
        val redacted = redactBrowserDiagnostics(
            listOf(
                BrowserDiagnosticRecord(
                    category = BrowserDiagnosticCategory.NETWORK,
                    timestampMs = 100L,
                    level = "ERROR",
                    url = "https://user:topsecret@api.example.test/v1/submit?token=abc123&page=2",
                    statusCode = 403,
                    message = "Request failed with Authorization: Bearer secret-jwt-token password=hunter2",
                    headers = mapOf(
                        "Authorization" to "Bearer secret-jwt-token",
                        "Cookie" to "sid=private-cookie",
                        "Content-Type" to "application/json",
                    ),
                    inputValues = mapOf(
                        "cardNumber" to "4111-1111-1111-1111",
                        "notes" to "private user message body",
                    ),
                ),
            ),
        )

        assertEquals(1, redacted.size)
        val entry = redacted.first()
        assertEquals(403, entry.statusCode)
        assertEquals("ERROR", entry.level)
        assertFalse(entry.sanitizedUrl.orEmpty().contains("topsecret"))
        assertFalse(entry.sanitizedUrl.orEmpty().contains("abc123"))
        assertTrue(entry.sanitizedUrl.orEmpty().contains("page=2"))
        assertFalse(entry.sanitizedMessage.contains("secret-jwt-token"))
        assertFalse(entry.sanitizedMessage.contains("hunter2"))
        assertEquals("[REDACTED]", entry.sanitizedHeaders["Authorization"])
        assertEquals("[REDACTED]", entry.sanitizedHeaders["Cookie"])
        assertEquals("application/json", entry.sanitizedHeaders["Content-Type"])
        assertEquals(listOf("cardNumber", "notes"), entry.redactedInputFieldNames)
    }

    @Test
    fun `search scope keeps address bar and assistant search separate and respects privacy fallback block`() {
        val config = SearchScopeConfig(
            addressBarEngineId = "bing-webview",
            assistantWebSearchProviderId = "local-searx",
            assistantFallbackProviderId = "cloud-search",
            allowExternalFallback = false,
        )
        assertNotEquals(config.addressBarEngineId, config.assistantWebSearchProviderId)

        val blocked = resolveAssistantWebSearchRoute(
            config = config,
            primaryAvailable = false,
            fallbackAvailable = true,
        )
        assertNull(blocked.actualProviderId)
        assertFalse(blocked.usedFallback)
        assertTrue(blocked.blockedByPrivacyPolicy)

        val allowedFallback = resolveAssistantWebSearchRoute(
            config = config.copy(allowExternalFallback = true),
            primaryAvailable = false,
            fallbackAvailable = true,
        )
        assertEquals("cloud-search", allowedFallback.actualProviderId)
        assertTrue(allowedFallback.usedFallback)
        assertFalse(allowedFallback.blockedByPrivacyPolicy)
    }
}
