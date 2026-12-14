package io.zer0.muse.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Test

class ChatApprovalVisibilityTest {
    private val visibility = ChatApprovalVisibility()

    @Test
    fun `only a different visible conversation warrants a foreground notification`() {
        assertEquals(ChatApprovalNoticeAction.KEEP, visibility.notificationAction("a", appForeground = true))
        visibility.enter("b").use {
            assertEquals(ChatApprovalNoticeAction.POST, visibility.notificationAction("a", appForeground = true))
            assertEquals(ChatApprovalNoticeAction.REMOVE, visibility.notificationAction("b", appForeground = true))
        }
        assertEquals(ChatApprovalNoticeAction.KEEP, visibility.notificationAction("a", appForeground = true))
    }

    @Test
    fun `a retained conversation does not suppress a background notification`() {
        visibility.enter("a").use {
            assertEquals(ChatApprovalNoticeAction.REMOVE, visibility.notificationAction("a", appForeground = true))
            assertEquals(ChatApprovalNoticeAction.POST, visibility.notificationAction("a", appForeground = false))
        }
        assertEquals(ChatApprovalNoticeAction.POST, visibility.notificationAction("a", appForeground = false))
    }

    @Test
    fun `a departing placement cannot hide another placement of the same conversation`() {
        val departing = visibility.enter("a")
        visibility.enter("a").use {
            departing.close()
            departing.close()
            assertEquals(ChatApprovalNoticeAction.REMOVE, visibility.notificationAction("a", appForeground = true))
        }
        assertEquals(ChatApprovalNoticeAction.KEEP, visibility.notificationAction("a", appForeground = true))
    }

    @Test
    fun `a visible owner suppresses its notification when more than one placement is resumed`() {
        visibility.enter("b").use {
            visibility.enter("a").use {
                assertEquals(ChatApprovalNoticeAction.REMOVE, visibility.notificationAction("a", appForeground = true))
                assertEquals(ChatApprovalNoticeAction.POST, visibility.notificationAction("c", appForeground = true))
            }
            assertEquals(ChatApprovalNoticeAction.POST, visibility.notificationAction("a", appForeground = true))
        }
    }
}
