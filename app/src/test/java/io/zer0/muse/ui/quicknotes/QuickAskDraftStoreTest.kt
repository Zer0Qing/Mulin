package io.zer0.muse.ui.quicknotes

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class QuickAskDraftStoreTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val store = QuickAskDraftStore(context)
    private val t0 = 1_700_000_000_000L

    @Test
    fun shortReopenContinuesTheDraft() {
        assertTrue(store.save("明天上午提醒我带合同", t0))
        val opening = store.opening(nowMs = t0 + 5 * 60 * 1000L, locked = false)
        assertEquals("明天上午提醒我带合同", opening.inputText)
        assertTrue(opening.recoverable.isEmpty())
    }

    @Test
    fun nextDayOpensEmptyBoxButOldDraftIsRecoverable() {
        assertTrue(store.save("昨天没发出去的提问", t0))
        val opening = store.opening(nowMs = t0 + 26 * 60 * 60 * 1000L, locked = false)
        assertEquals("", opening.inputText)
        assertEquals(listOf("昨天没发出去的提问"), opening.recoverable.map { it.text })
    }

    @Test
    fun lockScreenNeverReturnsTheBody() {
        assertTrue(store.save("只给自己看的草稿", t0))
        val opening = store.opening(nowMs = t0 + 60_000L, locked = true)
        assertEquals("", opening.inputText)
        assertTrue(opening.recoverable.isEmpty())
        assertFalse(opening.toString().contains("只给自己看的草稿"))
        // 解锁后短时间内仍可续写，说明锁屏只是隐藏而不销毁。
        assertEquals("只给自己看的草稿", store.opening(nowMs = t0 + 90_000L, locked = false).inputText)
    }

    @Test
    fun recoverableListKeepsOlderDraftsAndCanBeRemoved() {
        assertTrue(store.save("第一条", t0))
        assertTrue(store.save("第二条", t0 + 1_000L))
        val opening = store.opening(nowMs = t0 + 2_000L, locked = false)
        assertEquals("第二条", opening.inputText)
        assertEquals(listOf("第一条"), opening.recoverable.map { it.text })
        val old = opening.recoverable.first()
        assertTrue(store.remove(old.id))
        assertTrue(store.load().none { it.id == old.id })
        store.clear()
        assertTrue(store.load().isEmpty())
    }

    @Test
    fun recoveredExpiredDraftIsClearedFromTheListAndKeepsItsTargetSession() {
        assertTrue(store.save("给明天的提醒", t0, targetSessionId = "chat-7"))
        val expired = store.opening(nowMs = t0 + 26 * 60 * 60 * 1000L, locked = false)
        assertEquals("", expired.inputText)
        val draft = expired.recoverable.single()
        assertEquals("chat-7", draft.targetSessionId)
        // 锁屏时连列表也不给，解锁后旧稿仍在。
        assertTrue(store.opening(nowMs = t0 + 26 * 60 * 60 * 1000L, locked = true).recoverable.isEmpty())
        assertEquals(listOf("给明天的提醒"), store.opening(nowMs = t0 + 26 * 60 * 60 * 1000L, locked = false).recoverable.map { it.text })
        assertTrue(store.remove(draft.id))
        assertTrue(store.opening(nowMs = t0 + 26 * 60 * 60 * 1000L, locked = false).recoverable.isEmpty())
    }

    @Test
    fun submittedTextClearsOnlyTheMatchingDraft() {
        assertTrue(store.save("发出去的", t0))
        assertTrue(store.save("还留着的", t0 + 1_000L))
        assertTrue(store.clearSubmitted("发出去的"))
        assertEquals(listOf("还留着的"), store.load().map { it.text })
    }

    @Test
    fun blankDraftIsNotStored() {
        assertFalse(store.save("   ", t0))
        assertTrue(store.load().isEmpty())
    }
}
