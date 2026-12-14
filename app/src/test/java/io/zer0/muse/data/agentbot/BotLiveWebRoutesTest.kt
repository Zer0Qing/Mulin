package io.zer0.muse.data.agentbot

import io.zer0.muse.tools.BotLiveBrowserCommand
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BotLiveWebRoutesTest {
    @Test
    fun originalMessageMustContainOneExplicitSafeAddress() {
        val url = "https://reports.example.test/monthly"
        assertEquals(url, BotLiveWebRoutes.sourceUrl("请查看 <$url> 的报表。")?.toString())
        assertNull(BotLiveWebRoutes.sourceUrl("Open reports.example.test"))
        assertNull(BotLiveWebRoutes.sourceUrl("Compare $url and https://other.example.test/"))
        assertNull(BotLiveWebRoutes.sourceUrl("Open http://reports.example.test/"))
        assertNull(BotLiveWebRoutes.sourceUrl("Open https://reports.example.test@other.example.test/"))
        assertNull(BotLiveWebRoutes.sourceUrl("Open https://reports.example.test/?session=placeholder"))
        assertNull(BotLiveWebRoutes.sourceUrl("Open https://127.0.0.1/"))
    }

    @Test
    fun legacyArgumentsAcceptAliasesAndRejectPageSelectorsAndNewActions() {
        assertEquals(
            BotLiveBrowserCommand.Read("summary"),
            BotLiveWebRoutes.command("browser_extract", """{"selector":"summary"}"""),
        )
        assertEquals(
            BotLiveBrowserCommand.Fill("region", "east"),
            BotLiveWebRoutes.command("browser_type", """{"selector":"region","text":"east"}"""),
        )
        assertNull(BotLiveWebRoutes.command("browser_click", """{"selector":"#submit"}"""))
        assertNull(BotLiveWebRoutes.command("browser_click", """{"selector":"region","numberId":1}"""))
        assertNull(BotLiveWebRoutes.command("browser_type", """{"selector":"region","text":"east private details"}"""))
        assertNull(BotLiveWebRoutes.command("browser_download", """{"selector":"report"}"""))
        assertNull(BotLiveWebRoutes.command("browser_get_html", "{}"))
        assertNull(BotLiveWebRoutes.command("browser_screenshot", "{}"))
    }
}
