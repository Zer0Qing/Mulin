package io.zer0.muse.ui

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * AUD-UI-F4: switchAgentAssistant 的会话引用计数切换不得误释放仍在使用的会话。
 *
 * 原实现在协程内先 release(`_state.value.agentSessionId`)再 acquire。快速 A→B
 * 连续切换时,B 路径读到的旧值可能已是 A 刚 acquire 的新会话,release 会多减引用计数,
 * 5s idle reaper 随后把仍在使用的会话资源清掉。
 *
 * 修复:先快照旧值 → 先 acquire 新会话 → 再 release 快照的旧值(且排除同 id 重复释放)。
 */
class SwitchAgentAssistantRefcountTest {

    private val source = File("src/main/java/io/zer0/muse/ui/chat/ChatSessionController.kt").readText()

    private fun bodyOf(name: String): String {
        val start = source.indexOf("fun $name(")
        require(start >= 0) { "未找到 $name" }
        val end = Regex("\\R    \\}\\R").find(source, start)?.range?.first ?: error("找不到 $name 函数结尾")
        return source.substring(start, end)
    }

    @Test
    fun `refcount switch snapshots previous session before release`() {
        val mode = bodyOf("setAgentMode")
        assertTrue(mode.contains("val source = accessor.snapshot"))
        assertTrue(mode.contains("openAgentSession(token, source, sessionId, generation"))
        val opening = bodyOf("openAgentSession")
        val guard = opening.indexOf("if (!canCommitSessionSwitch(token, generation, resolveTarget)) return")
        val transfer = opening.indexOf("transferSessionReference(effectiveChatSessionId(source), sessionId)")
        assertTrue("旧会话来自切换前快照，过期切换不得转移引用", guard >= 0 && transfer > guard)
        val body = bodyOf("transferSessionReference")
        val acquire = body.indexOf("next?.let(sessionDeps.sessionManager::acquire)")
        val previous = body.indexOf("previous?.let { sessionId ->")
        val release = body.indexOf("sessionDeps.sessionManager.release(sessionId)")
        assertTrue(previous > acquire && release > previous)
        assertTrue(
            "必须先 acquire 新会话再释放旧会话(先增后减,不会为负)",
            acquire >= 0 && release > acquire,
        )
    }

    @Test
    fun `release skips identical session id`() {
        val body = bodyOf("transferSessionReference")
        val unchanged = body.indexOf("if (previous == next) return")
        assertTrue(
            "同 id 不得既 acquire 又 release",
            unchanged >= 0 && body.indexOf("sessionDeps.sessionManager::acquire") > unchanged &&
                body.indexOf("sessionDeps.sessionManager.release(sessionId)") > unchanged &&
                body.indexOf("WorkspaceSessionTempFiles.invalidate(sessionDeps.appContext, sessionId)") > unchanged,
        )
    }
}
