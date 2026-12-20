package io.zer0.muse.ui.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class BackdropRecursionGuardTest {
    @Test
    fun recordingAndUnattachedWindowsCanOnlyDrawTonalGlass() {
        for (mode in listOf(LiquidGlassConfig.MODE_WATER, LiquidGlassConfig.MODE_FROST)) {
            val glass = LiquidGlassConfig(mode = mode, strength = 0f)
            assertEquals(GlassTreatment.BACKDROP, glass.treatment(supportsBackdrop = true, hasSource = true, recording = false))
            assertEquals(GlassTreatment.TONAL, glass.treatment(supportsBackdrop = true, hasSource = true, recording = true))
            assertEquals(GlassTreatment.TONAL, glass.treatment(supportsBackdrop = true, hasSource = false, recording = false))
            assertEquals(GlassTreatment.TONAL, glass.treatment(supportsBackdrop = false, hasSource = true, recording = false))
            assertEquals(GlassTreatment.SOLID, glass.copy(strength = 1f).treatment(true, true, false))
            assertEquals(GlassTreatment.BACKDROP, glass.copy(refractionEnabled = false).treatment(true, true, false))
            assertEquals(GlassTreatment.SOLID, glass.copy(highContrast = true).treatment(true, true, false))
        }
        assertEquals(GlassTreatment.SOLID, LiquidGlassConfig().treatment(true, true, false))
    }

    @Test
    fun scrollCaptureRoutesIsolateTheirChildrenAndUseASingleRecorder() {
        listOf("screen/HomeScreen.kt", "agentbot/AgentBotScreen.kt").forEach { page ->
            val source = readSource(page)
            assertEquals(page, 1, Regex("rememberGlassBackdrop\\(").findAll(source).count())
            assertTrue(page, source.contains("LocalLayerBackdrop provides null"))
            assertTrue(page, source.contains("LocalInsideBackdropRecorder provides"))
        }
        val home = readSource("screen/HomeScreen.kt")
        assertTrue(home.contains("homeChromeBackdrop.takeUnless { agentOwnsHomeBackdrop }"))
        assertTrue(home.contains("sharedPageBackdrop = homeChromeBackdrop.takeIf { agentOwnsHomeBackdrop }"))
    }

    @Test
    fun chatRoutesKeepBackgroundAndMessageRecordersSeparateFromChrome() {
        listOf("chat/ChatScreen.kt", "groupchat/GroupChatDetailScreen.kt").forEach { page ->
            val source = readSource(page)
            val recording = source.indexOf("recordGlassBackdrop(pageLayerBackdrop)")
            val provider = source.indexOf("LocalLayerBackdrop provides", startIndex = recording.coerceAtLeast(0))
            assertTrue(page, recording >= 0 && provider > recording)
            assertTrue(page, source.substring(recording, provider).contains("chatGradient?.let"))
            assertTrue(page, source.contains("conversationGlassBackdrop(pageLayerBackdrop, messageBackdrop)"))
            assertTrue(page, source.contains("contentBackdrop = messageBackdrop"))
        }
        val scaffold = readSource("common/surface/MusePageScaffold.kt")
        assertTrue(scaffold.contains("LocalLayerBackdrop provides null"))
        assertTrue(scaffold.contains("LocalInsideBackdropRecorder provides true"))
    }

    @Test
    fun drawerChatAndAgentCanAcquireTheirOwnBackdrop() {
        val drawer = readSource("screen/DrawerHomeScreen.kt")
        assertTrue(drawer.contains("enableAutoBackdrop = activeCanvas == DrawerHomeCanvas.GROUP_CHATS"))
        assertTrue(drawer.contains("surface = ChatSurface.HOME_DRAWER_TASK"))
        assertTrue(drawer.contains("AgentBotScreen("))
        assertTrue(drawer.contains("surface = ChatSurface.AGENT"))
        val chat = readSource("chat/ChatScreen.kt")
        assertTrue(chat.contains("val pageLayerBackdrop = rememberGlassBackdrop(glassConfig)"))
        val messageLayer = chat.substringAfter("val messageBackdrop = if (isMiniPhoneSurface) {", "")
            .substringBefore("val chromeBackdrop").trim()
        assertTrue(messageLayer.startsWith("null"))
        assertTrue(messageLayer.contains("rememberGlassBackdrop(glassConfig) ?: io.zer0.muse.ui.theme.rememberProgressiveHeaderBackdrop()"))
        assertTrue(chat.contains("conversationGlassBackdrop(pageLayerBackdrop, messageBackdrop)"))
        assertTrue(chat.contains("chromeBackdrop = chromeBackdrop"))
        val agent = readSource("agentbot/AgentBotScreen.kt")
        assertTrue(agent.contains("sharedPageBackdrop ?: rememberGlassBackdrop(glassConfig)"))
        val scaffold = readSource("common/surface/MusePageScaffold.kt")
        assertTrue(scaffold.contains("chromeBackdrop ?: effectiveBackdrop ?: LocalLayerBackdrop.current"))
    }

    private fun readSource(page: String): String {
        val relativePath = "src/main/java/io/zer0/muse/ui/$page"
        return listOf(File(relativePath), File("app/$relativePath")).first { it.exists() }.readText()
    }
}
