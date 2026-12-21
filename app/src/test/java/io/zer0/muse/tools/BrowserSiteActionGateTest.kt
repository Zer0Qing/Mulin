package io.zer0.muse.tools

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * H72 生产入口：BrowserAutomationTool 的授权入口。
 *
 * - 模型自己 `browser_navigate` 只是打开网页，不算用户授予点击/输入权限；
 * - 点击与输入各自独立授权，不互相推导；
 * - 每次点击/输入都要本次真人审批（userApproved）+ 审批前固定的页面域名（approvedOrigin），
 *   不缓存跨次授权，审批后换站则拒；
 * - 原有自动化开关拦截保留；不把网页访问当成读本机文件（file:// 直接拦）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = BrowserSiteActionGateTest.FixtureApplication::class, sdk = [33])
class BrowserSiteActionGateTest {
    class FixtureApplication : Application()

    private lateinit var browser: BrowserManager

    private val shopOrigin = "https://shop.example.test"

    @Before
    fun setUp() {
        val settings = BrowserSettingsStore.of(ApplicationProvider.getApplicationContext<FixtureApplication>())
        browser = mockk()
        every { browser.browserSettings } returns settings
        every { browser.manualAccess } returns BrowserManualAccess()
        every { browser.currentUrl } returns MutableStateFlow("$shopOrigin/item")
    }

    private fun run(
        tool: String,
        args: Map<String, String>,
        userApproved: Boolean = false,
        approvedOrigin: String? = null,
    ): JsonObject = BrowserAutomationTool.executeFromArgs(
        tool,
        args,
        browser,
        userApproved = userApproved,
        approvedOrigin = approvedOrigin,
    ).let { io.zer0.common.AppJson.parseToJsonElement(it).jsonObject }

    private fun JsonObject.success() = this["success"]!!.jsonPrimitive.content.toBoolean()
    private fun JsonObject.error() = this["error"]?.jsonPrimitive?.content.orEmpty()

    @Test
    fun `navigate to a local file url is blocked before any navigation`() {
        val result = run(BrowserAutomationTool.TOOL_NAVIGATE, mapOf("url" to "file:///sdcard/secret.txt"))

        assertFalse("不能借浏览器打开本机文件", result.success())
        assertTrue("要说清只允许 http/https: ${result.error()}", result.error().contains("http"))
        coVerify(exactly = 0) { browser.navigate(any()) }
    }

    @Test
    fun `model navigation alone never grants click or type permission`() {
        coEvery { browser.navigate(any()) } returns Result.success(Unit)
        coEvery { browser.evaluateJs(any()) } returns Result.success("OK")

        assertTrue(run(BrowserAutomationTool.TOOL_NAVIGATE, mapOf("url" to "$shopOrigin/item")).success())

        val click = run(BrowserAutomationTool.TOOL_CLICK, mapOf("numberId" to "1"))
        val type = run(BrowserAutomationTool.TOOL_TYPE, mapOf("numberId" to "1", "text" to "x"))

        assertFalse("模型自己 navigate 不能当作用户授予点击", click.success())
        assertFalse("也不能当作用户授予输入", type.success())
        assertTrue(click.error().contains("审批"))
        coVerify(exactly = 0) { browser.evaluateJs(any()) }
    }

    @Test
    fun `click and type are authorized separately and never grant each other`() {
        coEvery { browser.evaluateJs(any()) } returns Result.success("OK")

        val click = run(
            BrowserAutomationTool.TOOL_CLICK,
            mapOf("numberId" to "1"),
            userApproved = true,
            approvedOrigin = shopOrigin,
        )
        assertTrue("本次真人审批的点击可执行", click.success())

        val type = run(
            BrowserAutomationTool.TOOL_TYPE,
            mapOf("numberId" to "2", "text" to "hello"),
            userApproved = false,
            approvedOrigin = shopOrigin,
        )
        assertFalse("点击的审批不能推出输入权限", type.success())
        assertTrue(type.error().contains("审批"))
    }

    @Test
    fun `one approval is not reused by a later call without fresh approval`() {
        coEvery { browser.evaluateJs(any()) } returns Result.success("OK")
        assertTrue(
            run(
                BrowserAutomationTool.TOOL_CLICK,
                mapOf("numberId" to "1"),
                userApproved = true,
                approvedOrigin = shopOrigin,
            ).success(),
        )

        val again = run(
            BrowserAutomationTool.TOOL_CLICK,
            mapOf("numberId" to "2"),
            userApproved = false,
            approvedOrigin = shopOrigin,
        )

        assertFalse("单次同意不缓存为后续多次点击", again.success())
        assertTrue(again.error().contains("审批"))
    }

    @Test
    fun `approved origin mismatch is rejected when the page moved to another site`() {
        coEvery { browser.evaluateJs(any()) } returns Result.success("OK")
        every { browser.currentUrl } returns MutableStateFlow("https://elsewhere.example.test/landing")

        val moved = run(
            BrowserAutomationTool.TOOL_CLICK,
            mapOf("numberId" to "2"),
            userApproved = true,
            approvedOrigin = shopOrigin,
        )

        assertFalse("审批后换站必须拒", moved.success())
        assertTrue("要说明是换站/跳转: ${moved.error()}", moved.error().contains("换站"))
        coVerify(exactly = 0) { browser.evaluateJs(any()) }
    }

    @Test
    fun `missing approved origin is rejected even with approval`() {
        coEvery { browser.evaluateJs(any()) } returns Result.success("OK")

        val result = run(
            BrowserAutomationTool.TOOL_CLICK,
            mapOf("numberId" to "1"),
            userApproved = true,
            approvedOrigin = null,
        )

        assertFalse("没有审批前固定的域名不能执行", result.success())
        coVerify(exactly = 0) { browser.evaluateJs(any()) }
    }

    @Test
    fun `click with unknown current page origin is rejected`() {
        every { browser.currentUrl } returns MutableStateFlow("")

        val click = run(
            BrowserAutomationTool.TOOL_CLICK,
            mapOf("numberId" to "1"),
            userApproved = true,
            approvedOrigin = shopOrigin,
        )

        assertFalse("当前页面域名未知时拒绝", click.success())
        assertTrue(click.error().contains("域名未知"))
        coVerify(exactly = 0) { browser.evaluateJs(any()) }
    }

    @Test
    fun `current page origin comes only from browser state not from model args`() {
        assertTrue(BrowserAutomationTool.currentPageOrigin(browser) == shopOrigin)

        every { browser.currentUrl } returns MutableStateFlow("")
        assertTrue(BrowserAutomationTool.currentPageOrigin(browser) == null)
    }
}
