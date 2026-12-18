package io.zer0.muse.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * H71 网页接管：只针对明确标签，预览带域名与截图时间；跳转/切账号旧坐标失效；接管期间助手不能并行操作。
 */
class BrowserTakeoverGuardTest {

    @Test
    fun `takeover preview belongs to the explicit tab only`() {
        val guard = BrowserTakeoverSessionGuard()
        val preview = guard.begin(tabId = "tab-A", url = "https://login.example.com/signin", capturedAtMs = 1_700_000_000_000L)

        assertNotNull(preview)
        assertEquals("login.example.com", preview!!.host)
        assertEquals(1_700_000_000_000L, preview.capturedAtMs)
        assertEquals("tab-A", preview.tabId)
        assertNotNull(guard.preview("tab-A"))
        assertNull("其他标签不能借用接管预览", guard.preview("tab-B"))
    }

    @Test
    fun `assistant cannot act on a taken-over tab`() {
        val guard = BrowserTakeoverSessionGuard()
        guard.begin("tab-A", "https://login.example.com/signin", capturedAtMs = 100L)

        val blocked = guard.assistantActionBlocked("tab-A")
        val takenOver = blocked as? AssistantTakeoverBlock.TakenOver ?: error("接管期间助手动作必须被拦下")
        assertEquals("login.example.com", takenOver.host)
        assertNull("未接管的标签不受影响", guard.assistantActionBlocked("tab-B"))
    }

    @Test
    fun `page navigation or account switch invalidates old coordinate`() {
        val guard = BrowserTakeoverSessionGuard()
        guard.begin("tab-A", "https://login.example.com/signin", capturedAtMs = 100L)
        val before = guard.coordinateToken("tab-A")

        guard.onPageChanged("tab-A", "https://login.example.com/password", capturedAtMs = 200L)
        val afterNav = guard.coordinateToken("tab-A")
        assertNotEquals("页面跳转后旧坐标要失效", before, afterNav)
        val stale = guard.assistantActionBlocked("tab-A", expectedCoordinate = before) as? AssistantTakeoverBlock.StaleCoordinate
            ?: error("用旧坐标提交应被拒绝")
        assertEquals("tab-A", stale.tabId)

        guard.onAccountSwitched("tab-A")
        val afterSwitch = guard.coordinateToken("tab-A")
        assertNotEquals("切账号后坐标继续失效", afterNav, afterSwitch)
        assertTrue(guard.preview("tab-A") != null)
        assertEquals("https://login.example.com/password", guard.preview("tab-A")?.url)
        assertEquals(200L, guard.preview("tab-A")?.capturedAtMs)
    }

    @Test
    fun `handing back returns control and clears takeover`() {
        val guard = BrowserTakeoverSessionGuard()
        guard.begin("tab-A", "https://login.example.com/signin", capturedAtMs = 100L)
        guard.onPageChanged("tab-A", "https://login.example.com/home", capturedAtMs = 300L)

        val settled = guard.end("tab-A", "https://login.example.com/home", capturedAtMs = 400L)

        assertNotNull(settled)
        assertFalse(guard.isTakenOver("tab-A"))
        assertNull("交还后助手不再被接管拦截", guard.assistantActionBlocked("tab-A"))
        assertNull("未接过管也能安全交还", guard.end("tab-B", "https://login.example.com/home"))
    }

    @Test
    fun `blank or non-http tab never enters takeover`() {
        val guard = BrowserTakeoverSessionGuard()

        assertNull(guard.begin("tab-A", "file:///sdcard/secret.txt"))
        assertNull(guard.begin("", "https://login.example.com/signin"))
        assertFalse(guard.isTakenOver("tab-A"))
    }
}

/**
 * H72：外链、上传、脚本与本机文件读取分别授权；换站、重定向、撤权、重新连接都要重判；
 * 网页访问不等于允许读本机文件；上传前必须给具体文件预览。
 */
class SiteActionGrantStoreTest {

    @Test
    fun `a grant only covers the chosen origin and action`() {
        val store = SiteActionGrantStore()
        store.grant("https://docs.example.com/page", SiteAction.OPEN_EXTERNAL_LINK)

        val allowed = store.check("https://docs.example.com/other", SiteAction.OPEN_EXTERNAL_LINK)
        assertTrue(allowed is SiteActionDecision.Allowed)

        val script = store.check("https://docs.example.com/page", SiteAction.RUN_PAGE_SCRIPT)
        val needs = script as? SiteActionDecision.NeedsConfirmation ?: error("同域其他动作不跟着放行")
        assertEquals(SiteActionRecheckReason.NEVER_GRANTED, needs.reason)
        assertTrue(needs.uploadPreview == null)
    }

    @Test
    fun `changing site or redirecting requires a fresh decision`() {
        val store = SiteActionGrantStore()
        store.grant("https://a.example.com/", SiteAction.OPEN_EXTERNAL_LINK)

        val changed = store.check(
            currentUrl = "https://b.example.com/landing",
            action = SiteAction.OPEN_EXTERNAL_LINK,
            approvedOrigin = "https://a.example.com",
        ) as? SiteActionDecision.NeedsConfirmation ?: error("换站必须重判")
        assertEquals(SiteActionRecheckReason.SITE_CHANGED, changed.reason)

        val redirected = store.check(
            currentUrl = "https://b.example.com/landing",
            action = SiteAction.OPEN_EXTERNAL_LINK,
            approvedOrigin = "https://a.example.com",
            redirect = true,
        ) as? SiteActionDecision.NeedsConfirmation ?: error("重定向必须重判")
        assertEquals(SiteActionRecheckReason.REDIRECTED, redirected.reason)
    }

    @Test
    fun `revoke and reconnect both force re-evaluation`() {
        val store = SiteActionGrantStore()
        store.grant("https://docs.example.com/page", SiteAction.OPEN_EXTERNAL_LINK)
        assertTrue(store.revoke("https://docs.example.com/page", SiteAction.OPEN_EXTERNAL_LINK))

        val revoked = store.check("https://docs.example.com/page", SiteAction.OPEN_EXTERNAL_LINK)
            as? SiteActionDecision.NeedsConfirmation ?: error("撤权后必须重新确认")
        assertEquals(SiteActionRecheckReason.REVOKED, revoked.reason)

        store.grant("https://docs.example.com/page", SiteAction.OPEN_EXTERNAL_LINK)
        store.reconnect()
        val reconnected = store.check("https://docs.example.com/page", SiteAction.OPEN_EXTERNAL_LINK)
            as? SiteActionDecision.NeedsConfirmation ?: error("重新连接后旧放行不作数")
        assertEquals(SiteActionRecheckReason.RECONNECTED, reconnected.reason)
    }

    @Test
    fun `visiting a page never implies reading local files`() {
        val store = SiteActionGrantStore()
        assertEquals("https://docs.example.com", store.recordPageVisit("https://docs.example.com/page"))

        val readLocal = store.check("https://docs.example.com/page", SiteAction.READ_LOCAL_FILE)
            as? SiteActionDecision.NeedsConfirmation ?: error("打开过网页不能推出可读本机文件")
        assertEquals(SiteActionRecheckReason.PAGE_VISIT_IS_NOT_FILE_ACCESS, readLocal.reason)

        store.grant("https://docs.example.com/page", SiteAction.OPEN_EXTERNAL_LINK)
        val stillBlocked = store.check("https://docs.example.com/page", SiteAction.READ_LOCAL_FILE)
        assertTrue("放行外链也不能推出读本机文件", stillBlocked is SiteActionDecision.NeedsConfirmation)
    }

    @Test
    fun `upload requires a concrete file preview before confirmation`() {
        val store = SiteActionGrantStore()
        store.grant("https://docs.example.com/page", SiteAction.UPLOAD_LOCAL_FILE)

        val missing = store.check("https://docs.example.com/page", SiteAction.UPLOAD_LOCAL_FILE)
        assertTrue(missing is SiteActionDecision.BlockedMissingUploadPreview)

        val preview = LocalUploadPreview(fileName = "resume.pdf", sizeBytes = 24_576L, mimeType = "application/pdf")
        val allowed = store.check("https://docs.example.com/page", SiteAction.UPLOAD_LOCAL_FILE, upload = preview)
        assertTrue(allowed is SiteActionDecision.Allowed)

        val untrusted = store.check("file:///sdcard/secret.txt", SiteAction.UPLOAD_LOCAL_FILE, upload = preview)
        assertTrue(untrusted is SiteActionDecision.BlockedUntrusted)
    }

    @Test
    fun `revoke all clears every action on the site only`() {
        val store = SiteActionGrantStore()
        store.grant("https://docs.example.com/page", SiteAction.OPEN_EXTERNAL_LINK)
        store.grant("https://docs.example.com/page", SiteAction.RUN_PAGE_SCRIPT)
        store.grant("https://mail.example.com/inbox", SiteAction.OPEN_EXTERNAL_LINK)

        assertEquals(2, store.revokeAll("https://docs.example.com/page"))
        assertTrue(store.check("https://docs.example.com/page", SiteAction.OPEN_EXTERNAL_LINK) is SiteActionDecision.NeedsConfirmation)
        assertTrue(store.check("https://mail.example.com/inbox", SiteAction.OPEN_EXTERNAL_LINK) is SiteActionDecision.Allowed)
    }
}
