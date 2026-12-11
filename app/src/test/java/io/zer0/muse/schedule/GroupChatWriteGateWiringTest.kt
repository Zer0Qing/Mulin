package io.zer0.muse.schedule

import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

class GroupChatWriteGateWiringTest {

    @Test
    fun publicGroupRequestsAndContextToolNeverUseUnfilteredHistory() {
        val base = listOf(Path.of("src/main/java/io/zer0/muse"), Path.of("app/src/main/java/io/zer0/muse"))
            .first(Files::exists)
        val scheduler = Files.newBufferedReader(base.resolve("schedule/GroupChatScheduler.kt")).use { it.readText() }
        val tools = Files.newBufferedReader(base.resolve("tools/SkillAgentToolsImpl.kt")).use { it.readText() }
        val contextTool = tools.substringAfter("fun execChannelReadContext(").substringBefore("fun execAgentPhone(")
        assertFalse(scheduler.contains("groupChatRepository.getRecentMessages("))
        assertTrue(contextTool.contains("repo.getRecentPublicMessages("))
        assertFalse(contextTool.contains("repo.getRecentMessages("))
    }

    @Test
    fun `group chat generation checks restore gate before persisting user message`() {
        val source =
            listOf(
                Path.of("src/main/java/io/zer0/muse/schedule/GroupChatScheduler.kt"),
                Path.of("app/src/main/java/io/zer0/muse/schedule/GroupChatScheduler.kt"),
            )
                .firstOrNull(Files::exists)
                ?.let { Files.newBufferedReader(it).use { reader -> reader.readText() } }
                ?: error("GroupChatScheduler.kt not found")

        val launchBody = source.substringAfter("fun launchRoundRobin")
            .substringBefore("suspend fun triggerAgentRoundRobin")
        assertTrue(launchBody.contains("ProcessWriteGate.restoring"))
        val triggerBody = source.substringAfter("suspend fun triggerAgentRoundRobin")
        assertTrue(triggerBody.contains("ProcessWriteGate.restoring"))
        val whisper = source.substringAfter("private suspend fun executeWhisper(").substringBefore("private data class GroupWhisperReply")
        val writes = whisper.split("groupChatRepository.sendMessage(").drop(1)
        assertTrue(whisper.contains("generationWriteBlocked(generation)"))
        assertTrue(writes.size == 2 && writes.all { it.contains("expectedWriteGeneration = generation") })
    }

    @Test
    fun `internal workflow and agent write points recheck restore gate after model work`() {
        val source =
            listOf(
                Path.of("src/main/java/io/zer0/muse/schedule/GroupChatScheduler.kt"),
                Path.of("app/src/main/java/io/zer0/muse/schedule/GroupChatScheduler.kt"),
            )
                .firstOrNull(Files::exists)
                ?.let { Files.newBufferedReader(it).use { reader -> reader.readText() } }
                ?: error("GroupChatScheduler.kt not found")

        fun bodyOf(name: String, nextMarker: String): String = source.substringAfter(name).substringBefore(nextMarker)

        val workflowBody = bodyOf("private suspend fun executeWithWorkflow", "private suspend fun executeAutoDiscussion")
        val agentBody = bodyOf("private suspend fun invokeAgent(", "private suspend fun buildDebateMessages")
        val debateBody = bodyOf("private suspend fun invokeAgentForDebate(", "private suspend fun buildDebateMessages")
        val ledgerBody = bodyOf("private suspend fun saveLedger(", "private fun parseLedgerMemberIds")

        assertTrue(workflowBody.contains("restoreBlocksWrites"))
        assertTrue(agentBody.contains("restoreBlocksWrites"))
        assertTrue(debateBody.contains("restoreBlocksWrites"))
        assertTrue(ledgerBody.contains("restoreBlocksWrites"))
    }
}
