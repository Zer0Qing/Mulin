package io.zer0.muse.ui.agentdm

import android.app.Application
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.BotTaskEntity
import io.zer0.muse.data.agentbot.BotTaskStatus
import io.zer0.muse.data.agentdm.AgentDmRepository
import io.zer0.muse.data.session.MuseDb
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.util.UUID

/**
 * Agent 私信界面的真机渲染测试（细化路线 P1 的最后一个面）。
 *
 * `AgentDmScreen`(254 行) 此前在测试里一次没出现过。它的数据来自 Koin（仓库与助手名单），
 * 所以这里**不塞假数据**：只钉两件与数据无关、却最容易出事的事 ——
 * 页面能不能 compose 出来、返回键是不是真的回到调用方。
 *
 * 为什么不顺手断言"暂无私信"：那取决于这台设备此刻有没有私信，
 * 把数据状态写进断言会让测试在真机上随机红，那种测试比没有测试更糟。
 */
@RunWith(AndroidJUnit4::class)
class AgentDmScreenDeviceTest {

    @get:Rule
    val compose = createComposeRule()

    private val context: Application get() = ApplicationProvider.getApplicationContext()

    @Test
    fun screenComposesAndBackGoesToTheCaller() {
        var backed = 0

        compose.setContent { AgentDmScreen(onBack = { backed++ }) }

        compose.onNodeWithText(context.getString(R.string.agent_dm_title)).assertExists()
        compose.onNodeWithContentDescription(context.getString(R.string.action_back)).performClick()

        assertEquals("返回键必须把控制权交回调用方，而不是自己吞掉", 1, backed)
    }

    @Test
    fun aNewReplyAppearsWithoutLeavingAndOpensItsWholeText() {
        val db = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java).build()
        val inbox = AgentDmRepository(db.agentMessageDao())
        val tasks = GlobalContext.get().get<MuseDb>().botTaskDao()
        val task = BotTaskEntity(taskId = UUID.randomUUID().toString(), originSessionId = "task-origin", status = BotTaskStatus.SUCCEEDED)
        val visible = mutableStateOf(true)
        val attempts = mutableListOf<Pair<String, String>>()
        runBlocking { tasks.upsert(task) }
        try {
            compose.setContent {
                if (visible.value) {
                    AgentDmScreen(
                        onBack = {},
                        repository = inbox,
                        onOpenTask = { taskId, sessionId ->
                            attempts.add(taskId to sessionId)
                            attempts.size > 1
                        },
                    )
                }
            }
            compose.waitUntil(
                5_000,
            ) { compose.onAllNodes(hasText(context.getString(R.string.agent_dm_empty))).fetchSemanticsNodes().isNotEmpty() }
            val body = "First line of the reply\nSecond line\nThird line\nFourth line\nEnd of the delegate reply"
            runBlocking { inbox.sendMessageOnce("writer", "retired-assistant", body, "test-reply", taskId = task.taskId) }
            compose.waitUntil(
                5_000,
            ) { compose.onAllNodes(hasText("First line of the reply", substring = true)).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("First line of the reply", substring = true).performClick()
            compose.onNode(hasText(body) and hasAnyAncestor(isDialog())).assertIsDisplayed()
            compose.waitUntil(5_000) { runBlocking { inbox.getUnreadCount("retired-assistant") } == 0 }
            val openTask = context.getString(R.string.agent_dm_open_task)
            compose.waitUntil(5_000) { compose.onAllNodes(hasText(openTask)).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(openTask).performClick()
            compose.onNodeWithText(context.getString(R.string.chat_open_session_failed)).assertIsDisplayed()
            compose.onNodeWithText(openTask).performClick()
            compose.onNode(hasText(body) and hasAnyAncestor(isDialog())).assertDoesNotExist()
            compose.runOnIdle { assertEquals(List(2) { task.taskId to task.originSessionId }, attempts) }
        } finally {
            compose.runOnIdle { visible.value = false }
            compose.waitForIdle()
            db.close()
            runBlocking { tasks.deleteById(task.taskId) }
        }
    }
}
