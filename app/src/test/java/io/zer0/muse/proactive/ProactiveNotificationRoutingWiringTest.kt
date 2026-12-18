package io.zer0.muse.proactive

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ProactiveNotificationRoutingWiringTest {
    @Test
    fun conversationNotificationUsesTheExplicitSourceAndKeepsManualMarking() {
        val viewModel = source("io/zer0/muse/ui/chat/ChatViewModel.kt")
        val notification = callSite(viewModel, "internal suspend fun openSessionFromNotification(")
        val controller = source("io/zer0/muse/ui/chat/ChatSessionController.kt")

        assertTrue(notification.contains("sessionRepository.proactiveNotificationSources.findConversation("))
        assertTrue(notification.contains("openProactiveConversation("))
        assertTrue(notification.contains("sessionRepository.proactiveNotificationSources.markOpened("))
        assertTrue(notification.contains("recordProactiveOpen = proactiveId == null"))
        assertFalse(notification.contains("onProactiveOpened("))
        assertTrue(
            notification.indexOf("openProactiveConversation(") < notification.indexOf("markOpened("),
        )
        assertTrue(controller.contains("recordProactiveOpen: Boolean = true"))
        assertTrue(callSite(controller, "internal suspend fun switchToProactiveSession(").contains("recordProactiveOpen = false"))
        assertTrue(controller.contains(".onSessionOpened(sessionId)"))
    }

    @Test
    fun inboxNotificationResolvesOneMessageAndKeepsTheListFallback() {
        val activity = source("io/zer0/muse/MainActivity.kt")
        val parser = source("io/zer0/muse/intent/ShareIntentHandler.kt")
        val target = source("io/zer0/muse/notification/MuseNotificationTarget.kt")
        val plan = source("io/zer0/muse/proactive/ProactiveDeliveryPlan.kt")

        assertTrue(activity.contains("is ShareIntentHandler.ShareResult.OpenProactiveInbox"))
        assertTrue(activity.contains("UserInboxMessageRoute(target.inboxMessageId)"))
        assertTrue(activity.contains("navController.navigate(UserInboxRoute)"))
        assertTrue(
            activity.indexOf("UserInboxMessageRoute(target.inboxMessageId)") <
                activity.indexOf("markProactiveInboxNotificationOpened(target)"),
        )
        assertTrue(parser.contains("ShareResult.OpenProactiveInbox(outcomeId)"))
        assertTrue(parser.contains("emptySet<String>() -> ShareResult.OpenUserInbox"))
        assertTrue(callSite(plan, "internal fun proactiveDeliveryTarget(").contains("MuseNotificationTarget.ProactiveInbox(outcomeId)"))
        assertTrue(callSite(target, "data class ProactiveInbox(").contains("\"proactive-inbox:\$outcomeId\""))
    }

    private fun callSite(text: String, marker: String): String {
        val start = text.indexOf(marker)
        if (start < 0) throw AssertionError("Missing source marker: $marker")
        return text.substring(start, minOf(text.length, start + WINDOW))
    }

    private fun source(relative: String): String {
        val roots = listOf("app/src/main/java", "src/main/java", "../app/src/main/java")
        val file = roots.map { File(it, relative) }.firstOrNull { it.isFile }
            ?: throw AssertionError("Missing source $relative from ${File(".").absolutePath}")
        return file.readText()
    }

    private companion object {
        const val WINDOW = 12_000
    }
}
