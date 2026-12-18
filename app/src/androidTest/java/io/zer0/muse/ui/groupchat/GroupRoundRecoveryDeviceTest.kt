package io.zer0.muse.ui.groupchat

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderType
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.groupchat.GROUP_ROUND_CHECKPOINT_PREFIX
import io.zer0.muse.data.groupchat.GROUP_ROUND_HAS_REPLY
import io.zer0.muse.data.groupchat.GroupChatGenerationLedgerEntity
import io.zer0.muse.data.groupchat.GroupChatRepository
import io.zer0.muse.data.groupchat.GroupRoundCheckpointWrite
import io.zer0.muse.schedule.GroupChatScheduler
import io.zer0.muse.ui.chat.ChatReplyTestServer
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class GroupRoundRecoveryDeviceTest {
    private val groups get() = GlobalContext.get().get<GroupChatRepository>()
    private val assistants get() = GlobalContext.get().get<AssistantRepository>()
    private val settings get() = GlobalContext.get().get<SettingsRepository>()
    private val scheduler get() = GlobalContext.get().get<GroupChatScheduler>()

    @Test
    fun legacySavedReplyOutsideTheContextWindowIsNotGeneratedAgain() = runBlocking {
        withGroup("round_robin", listOf("First", "Next")) { chatId, members ->
            val (first, next) = members
            val ledger = GroupChatGenerationLedgerEntity(
                "gc-ledger-legacy-$chatId",
                chatId,
                "round_robin",
                1,
                0,
                memberIdsJson = groups.serializeMemberIds(members.map(AssistantEntity::id)),
            )
            checkNotNull(groups.sendMessage(chatId, "user", "local_user", "User", "Legacy question"))
            groups.upsertGenerationLedger(ledger, ProcessWriteGate.generation)
            checkNotNull(groups.sendMessage(chatId, "assistant", first.id, first.name, "Already saved reply"))
            repeat(48) { index ->
                groups.sendMessage(chatId, "system", "fixture", "Fixture", "System event $index", messageType = "system")
            }
            recover(ledger)
            val replies = groups.getRecentPublicMessages(chatId, 60).filter { it.senderType == "assistant" }
            assertEquals(listOf(first.id, next.id), replies.map { it.senderId })
            assertEquals(listOf("Already saved reply", "Recovered speaker reply"), replies.map { it.body })
        }
    }

    @Test
    fun debateContinuesWithItsLastSpeakerAfterAnEarlierSlotIsRemoved() = runBlocking {
        withGroup("debate", listOf("Former speaker", "Remaining speaker")) { chatId, members ->
            val remaining = members.last()
            val checkpoint = start(
                GroupChatGenerationLedgerEntity(
                    "$GROUP_ROUND_CHECKPOINT_PREFIX$chatId",
                    chatId,
                    "debate",
                    1,
                    1,
                    memberIdsJson = groups.serializeMemberIds(members.map(AssistantEntity::id)),
                ),
            )
            assertTrue(groups.updateChat(chatId, memberIds = listOf(remaining.id), discussionMode = "round_robin"))

            recover(checkpoint)
            val reply = groups.getRecentPublicMessages(chatId, 5).single { it.senderType == "assistant" }
            assertEquals(remaining.id, reply.senderId)
            assertEquals("Recovered speaker reply", reply.body)
        }
    }

    @Test
    fun recordedHostPlanKeepsItsPositionsAfterMembersAndHostChange() = runBlocking {
        withGroup("host", listOf("Original host", "Removed", "Committed", "Pending")) { chatId, members ->
            val (_, removed, completed, pending) = members
            val original = GroupChatGenerationLedgerEntity(
                "$GROUP_ROUND_CHECKPOINT_PREFIX$chatId",
                chatId,
                "host",
                1,
                1,
                memberIdsJson = groups.serializeMemberIds(listOf(removed.id, completed.id, pending.id)),
            )
            val checkpoint = start(original)
            assertNull(saveReply(checkpoint, pending, "Wrong slot"))
            assertEquals(checkpoint, groups.getGenerationLedger(checkpoint.id))
            checkNotNull(saveReply(checkpoint, completed, "Committed before interruption"))
            val advanced = checkNotNull(groups.getGenerationLedger(checkpoint.id))
            assertEquals(2, advanced.memberIndex)
            assertNull(saveReply(checkpoint, completed, "Stale response"))
            assertTrue(
                groups.updateChat(
                    chatId,
                    memberIds = listOf(completed.id, pending.id),
                    discussionMode = "round_robin",
                    hostId = "",
                ),
            )

            recover(advanced)
            val messages = groups.getRecentPublicMessages(chatId, 8)
            assertEquals(listOf("user", "assistant", "assistant"), messages.map { it.senderType })
            assertEquals(listOf(completed.id, pending.id), messages.drop(1).map { it.senderId })
            assertEquals(listOf("Committed before interruption", "Recovered speaker reply"), messages.drop(1).map { it.body })
        }
    }

    @Test
    fun autoDiscussionRemembersTheAlreadySavedReplyWhenResumingAtTheEndOfARound() = runBlocking {
        withGroup("auto", listOf("Speaker")) { chatId, members ->
            val speaker = members.single()
            assertTrue(groups.updateChat(chatId, autoMaxRounds = 2))
            val original = GroupChatGenerationLedgerEntity(
                "$GROUP_ROUND_CHECKPOINT_PREFIX$chatId",
                chatId,
                "auto",
                1,
                0,
                memberIdsJson = groups.serializeMemberIds(listOf(speaker.id)),
            )
            val checkpoint = start(original)
            checkNotNull(saveReply(checkpoint, speaker, "First round reply"))
            val advanced = checkNotNull(groups.getGenerationLedger(checkpoint.id))
            assertEquals(1, advanced.memberIndex)
            assertEquals(GROUP_ROUND_HAS_REPLY, advanced.status)

            recover(advanced)
            val replies = groups.getRecentPublicMessages(chatId, 8).filter { it.senderType == "assistant" }
            assertEquals(listOf("First round reply", "Recovered speaker reply"), replies.map { it.body })
        }
    }

    private suspend fun start(checkpoint: GroupChatGenerationLedgerEntity): GroupChatGenerationLedgerEntity {
        checkNotNull(
            groups.sendMessage(
                checkpoint.chatId,
                "user",
                "local_user",
                "User",
                "Question before interruption",
                expectedWriteGeneration = ProcessWriteGate.generation,
                roundCheckpoint = GroupRoundCheckpointWrite.Start(checkpoint),
            ),
        )
        return checkNotNull(groups.getGenerationLedger(checkpoint.id))
    }

    private suspend fun saveReply(checkpoint: GroupChatGenerationLedgerEntity, member: AssistantEntity, body: String): String? =
        groups.sendMessage(
            checkpoint.chatId,
            "assistant",
            member.id,
            member.name,
            body,
            expectedWriteGeneration = ProcessWriteGate.generation,
            expectedPublicSpeakerId = member.id,
            roundCheckpoint = GroupRoundCheckpointWrite.Advance(checkpoint),
        )

    private suspend fun recover(ledger: GroupChatGenerationLedgerEntity) {
        scheduler.recoverInterruptedGenerations()
        withTimeout(15_000) {
            while (groups.getGenerationLedger(ledger.id) != null || scheduler.hasActiveGeneration(ledger.chatId)) {
                delay(25)
            }
        }
    }

    private suspend fun withGroup(mode: String, memberNames: List<String>, exercise: suspend (String, List<AssistantEntity>) -> Unit) {
        val previousRag = settings.getRagConfig()
        val model = Model("recovery-fixture", providerId = "group-recovery-${UUID.randomUUID()}")
        val members = memberNames.map {
            AssistantEntity(UUID.randomUUID().toString(), it, providerId = model.providerId, modelId = model.id)
        }
        val chatId = groups.createChat("Recovery fixture", members.map(AssistantEntity::id), discussionMode = mode)
        try {
            ChatReplyTestServer(listOf("Recovered speaker reply")).use { server ->
                settings.saveRagConfig(previousRag.copy(enabled = false))
                settings.upsertProvider(
                    ProviderConfig(
                        model.providerId,
                        "Group recovery fixture",
                        type = ProviderType.OPENAI,
                        apiKey = "fixture",
                        baseUrl = server.baseUrl,
                        models = listOf(model),
                    ),
                )
                members.forEach { assistants.upsert(it) }
                exercise(chatId, members)
                server.awaitResponses()
                assertEquals(1, server.requests.size)
            }
        } finally {
            scheduler.stopAndAwaitGroup(chatId)
            groups.deleteChat(chatId)
            members.forEach { assistants.delete(it.id) }
            settings.deleteProvider(model.providerId)
            settings.saveRagConfig(previousRag)
        }
    }
}
