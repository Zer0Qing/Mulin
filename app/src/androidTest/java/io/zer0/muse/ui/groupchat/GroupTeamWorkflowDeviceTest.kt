package io.zer0.muse.ui.groupchat

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderType
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.R
import io.zer0.muse.data.AgentTeam
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.agentbot.AgentBotRepository
import io.zer0.muse.data.agentbot.StepExecutionStatus
import io.zer0.muse.data.agentbot.TaskRunStatus
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.groupchat.GROUP_ROUND_CHECKPOINT_PREFIX
import io.zer0.muse.data.groupchat.GROUP_TEAM_WORKFLOW_MODE
import io.zer0.muse.data.groupchat.GROUP_TEAM_WORKFLOW_QUEUED
import io.zer0.muse.data.groupchat.GroupChatGenerationLedgerEntity
import io.zer0.muse.data.groupchat.GroupChatRepository
import io.zer0.muse.data.groupchat.GroupRoundCheckpointWrite
import io.zer0.muse.schedule.GroupChatScheduler
import io.zer0.muse.schedule.GroupTeamWorkflowJournal
import io.zer0.muse.schedule.GroupTeamWorkflowReceipt
import io.zer0.muse.schedule.GroupTeamWorkflowRequest
import io.zer0.muse.tools.DelegationContract
import io.zer0.muse.tools.WorkflowJournal
import io.zer0.muse.tools.teamWorkflowRevision
import io.zer0.muse.ui.chat.ChatReplyTestServer
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.net.SocketException
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class GroupTeamWorkflowDeviceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val groups get() = GlobalContext.get().get<GroupChatRepository>()
    private val assistantRepository get() = GlobalContext.get().get<AssistantRepository>()
    private val settings get() = GlobalContext.get().get<SettingsRepository>()
    private val scheduler get() = GlobalContext.get().get<GroupChatScheduler>()
    private val workflowJournal get() = GlobalContext.get().get<WorkflowJournal>()
    private val teamJournal get() = GroupTeamWorkflowJournal(workflowJournal)

    @Test
    fun savedReceiptIsPublishedOnceWhenTheTeamStillMatches() = runBlocking {
        ChatReplyTestServer(listOf("Should not run")).use { server ->
            withTeam(server) { chatId, team ->
                val seeded = seed(chatId, team, "running")
                val result = "Completed team result " + "x".repeat(2_100)
                teamJournal.saveReceipt(seeded.checkpointId, GroupTeamWorkflowReceipt(result))
                assertFalse(workflowJournal.pathOf("${seeded.checkpointId}-team").readText().contains("Completed team result"))
                recover(chatId)
                scheduler.recoverInterruptedGenerations()
                val reply = groups.getRecentPublicMessages(chatId, 8).single { it.senderType == "assistant" }
                assertEquals(result, reply.body)
                assertEquals(team.id, reply.senderId)
                assertEquals(seeded.inputId, reply.replyToId)
                assertTrue(server.requests.isEmpty())
            }
        }
    }

    @Test
    fun changedTeamCannotPublishAnOldReceiptOrResubmitTheTask() = runBlocking {
        ChatReplyTestServer(listOf("Should not run")).use { server ->
            withTeam(server) { chatId, team ->
                val seeded = seed(chatId, team, "running")
                teamJournal.saveReceipt(seeded.checkpointId, GroupTeamWorkflowReceipt("Outdated"))
                settings.updateMultiAgentConfig { config -> config.copy(teams = config.teams.filterNot { it.id == team.id }) }
                recover(chatId)
                scheduler.recoverInterruptedGenerations()
                val history = groups.getRecentPublicMessages(chatId, 8)
                assertTrue(history.none { it.senderType == "assistant" })
                val notice = history.single { it.senderType == "system" }
                assertEquals(context.getString(R.string.groupchat_team_changed), notice.body)
                assertEquals(seeded.inputId, notice.replyToId)
                assertTrue(server.requests.isEmpty())
            }
        }
    }

    @Test
    fun workflowRejectsAttachmentsBeforeStoringOrDispatching() = runBlocking {
        ChatReplyTestServer(listOf("Should not run")).use { server ->
            withTeam(server) { chatId, _ ->
                val file = FileAttachment("file", "text/plain", storageId = "fixture")
                val knowledge = FileAttachment("knowledge", "text/plain", knowledgeDocumentId = "fixture")
                for (attachment in listOf(null, file, knowledge)) {
                    val images = if (attachment == null) listOf("image") else emptyList()
                    for (body in listOf("Attachment", "Discuss this")) {
                        assertFalse(
                            scheduler.submitUserMessage(
                                chatId,
                                body,
                                images,
                                listOfNotNull(attachment),
                                UUID.randomUUID().toString(),
                                ProcessWriteGate.generation,
                            ),
                        )
                    }
                }
                assertEquals(0, groups.countMessages(chatId))
                assertTrue(groups.getPendingGenerationLedgers().none { it.chatId == chatId })
                assertTrue(server.requests.isEmpty())
            }
        }
    }

    @Test
    fun aRunningRoundWithNoReceiptLeavesAnAnchoredNoticeWithoutResubmitting() = runBlocking {
        ChatReplyTestServer(listOf("Should not run")).use { server ->
            withTeam(server) { chatId, team ->
                val seeded = seed(chatId, team, "running")
                recover(chatId)
                val notice = groups.getRecentPublicMessages(chatId, 8).single { it.senderType == "system" }
                assertEquals(context.getString(R.string.groupchat_team_interrupted), notice.body)
                assertEquals(seeded.inputId, notice.replyToId)
                assertTrue(server.requests.isEmpty())
            }
        }
    }

    @Test
    fun aQueuedRoundExecutesItsOriginalInputInsteadOfTheLatestMessage() = runBlocking {
        ChatReplyTestServer(listOf("Team fixture completed")).use { server ->
            withTeam(server) { chatId, team ->
                val seeded = seed(chatId, team, GROUP_TEAM_WORKFLOW_QUEUED)
                checkNotNull(groups.sendMessage(chatId, "user", "local_user", "Fixture user", "Unrelated later input"))
                recover(chatId)
                server.awaitResponses()
                assertTrue("Bound team input" in server.requests.single())
                assertFalse("Unrelated later input" in server.requests.single())
                val reply = groups.getRecentPublicMessages(chatId, 8).single { it.senderType == "assistant" }
                assertTrue("Team fixture completed" in reply.body)
                assertEquals(seeded.inputId, reply.replyToId)
            }
        }
    }

    @Test
    fun aChangedDefinitionIsReportedBeforeAQueuedRoundCanDispatch() = runBlocking {
        ChatReplyTestServer(listOf("Should not run")).use { server ->
            withTeam(server) { chatId, team ->
                val seeded = seed(chatId, team, GROUP_TEAM_WORKFLOW_QUEUED)
                val nodes = checkNotNull(team.workflow).nodes.map { node -> node.copy(taskTemplate = "Changed") }
                settings.updateMultiAgentConfig { config ->
                    config.copy(
                        teams = config.teams.map {
                            if (it.id == team.id) team.copy(workflow = DelegationContract.TeamWorkflow(nodes)) else it
                        },
                    )
                }
                recover(chatId)
                val notice = groups.getRecentPublicMessages(chatId, 8).single { it.senderType == "system" }
                assertEquals(context.getString(R.string.groupchat_team_changed), notice.body)
                assertEquals(seeded.inputId, notice.replyToId)
                assertTrue(server.requests.isEmpty())
            }
        }
    }

    @Test
    fun twoMemberRoundKeepsOriginalOutputAndFailureAfterRecovery() = runBlocking {
        val directReply = "A:M18 full research " + "x".repeat(2_200)
        ChatReplyTestServer(listOf(directReply, null)).use { server ->
            withTeam(server, withReviewer = true) { chatId, team ->
                val seeded = seed(chatId, team, GROUP_TEAM_WORKFLOW_QUEUED)
                recover(chatId)
                server.awaitResponses()

                val firstRequest = server.requests[0]
                val secondRequest = server.requests[1]
                assertTrue("ROLE-A Research" in firstRequest)
                assertTrue("ROLE-B Review" in secondRequest)
                assertTrue("Bound team input" in firstRequest && "Bound team input" in secondRequest)
                assertTrue("Extract the facts" in firstRequest)
                assertTrue("Check the facts" in secondRequest && "A:M18 full research" in secondRequest)
                assertTrue("team-workflow-fixture" in firstRequest)
                assertTrue("team-review-fixture" in secondRequest)

                scheduler.recoverInterruptedGenerations()
                GroupTeamWorkflowJournal(workflowJournal).let { reloaded ->
                    val (request, receipt) = reloaded.read(seeded.checkpointId)
                    assertEquals(seeded.inputId, request?.inputMessageId)
                    assertTrue(directReply in checkNotNull(receipt).result)
                }

                val reply = groups.getRecentPublicMessages(chatId, 8).single { it.senderType == "assistant" }
                assertEquals(seeded.inputId, reply.replyToId)
                assertTrue(directReply in reply.body)
                val botRepository = GlobalContext.get().get<AgentBotRepository>()
                assertEquals(
                    "PARTIAL",
                    botRepository.listRuns("delegated:${seeded.checkpointId}").single().status,
                )
                assertEquals(2, server.requests.size)
            }
        }
    }

    @Test
    fun stoppingARealDelegationCancelsTheActiveStepAndDoesNotPublishItsLateReply() = runBlocking {
        val allowReply = CountDownLatch(1)
        ChatReplyTestServer(listOf("Late team fixture result")) { check(allowReply.await(25, TimeUnit.SECONDS)) }.use { server ->
            withTeam(server) { chatId, _ ->
                try {
                    assertTrue(
                        scheduler.submitUserMessage(
                            chatId,
                            "Message to delegate",
                            emptyList(),
                            emptyList(),
                            UUID.randomUUID().toString(),
                            ProcessWriteGate.generation,
                        ),
                    )
                    withTimeout(12_000) { while (server.requests.isEmpty()) delay(25) }
                    val checkpoint = groups.getPendingGenerationLedgers().single { it.chatId == chatId }
                    assertEquals("running", checkpoint.status)
                    val runIds = scheduler.generationProgress.value.filterValues { it.chatId == chatId }.keys
                    assertTrue(runIds.isNotEmpty())
                    scheduler.stopVisibleGenerations(chatId, runIds)
                    awaitGroupSettled(chatId)
                    val tasks = GlobalContext.get().get<AgentBotRepository>()
                    val run = tasks.listRuns("delegated:${checkpoint.id}").single()
                    assertEquals(TaskRunStatus.CANCELLED, run.status)
                    assertEquals(listOf(StepExecutionStatus.CANCELLED), tasks.listSteps(run.runId).map { it.status })
                    allowReply.countDown()
                    try {
                        server.awaitResponses()
                    } catch (error: ExecutionException) {
                        if (error.cause !is SocketException) throw error
                    }
                    assertEquals(listOf("user"), groups.getRecentPublicMessages(chatId, 8).map { it.senderType })
                } finally {
                    allowReply.countDown()
                }
            }
        }
    }

    private data class SeededRound(val checkpointId: String, val inputId: String)

    private suspend fun seed(chatId: String, team: AgentTeam, status: String): SeededRound {
        val checkpointId = "$GROUP_ROUND_CHECKPOINT_PREFIX${UUID.randomUUID()}"
        val inputId = UUID.randomUUID().toString()
        val config = settings.multiAgentConfigFlow.first()
        teamJournal.saveRequest(
            checkpointId,
            GroupTeamWorkflowRequest(chatId, inputId, team.id, team.name, teamWorkflowRevision(team, config.llmReviewEnabled)),
        )
        val checkpoint = GroupChatGenerationLedgerEntity(checkpointId, chatId, GROUP_TEAM_WORKFLOW_MODE, 1, 0, status = status)
        checkNotNull(
            groups.sendMessage(
                chatId,
                "user",
                "local_user",
                "Fixture user",
                "Bound team input",
                messageId = inputId,
                expectedWriteGeneration = ProcessWriteGate.generation,
                roundCheckpoint = GroupRoundCheckpointWrite.Start(checkpoint),
            ),
        )
        return SeededRound(checkpointId, inputId)
    }

    private suspend fun recover(chatId: String) {
        scheduler.recoverInterruptedGenerations()
        awaitGroupSettled(chatId)
    }

    private suspend fun awaitGroupSettled(chatId: String) {
        withTimeout(15_000) {
            while (groups.getPendingGenerationLedgers().any { it.chatId == chatId } ||
                scheduler.hasActiveGeneration(chatId) || scheduler.generationProgress.value.values.any { it.chatId == chatId }
                ) delay(25)
        }
    }

    private suspend fun withTeam(
        server: ChatReplyTestServer,
        withReviewer: Boolean = false,
        exercise: suspend (String, AgentTeam) -> Unit,
    ) {
        val previousConfig = settings.multiAgentConfigFlow.first()
        val previousProvider = settings.activeProviderIdFlow.first()
        val previousModel = settings.selectedModelIdFlow.first()
        val model = Model("team-workflow-fixture", providerId = "group-team-${UUID.randomUUID()}")
        val member = AssistantEntity(
            UUID.randomUUID().toString(),
            "Workflow member",
            providerId = model.providerId,
            modelId = model.id,
            personaDefinition = "ROLE-A Research",
        )
        val reviewModel = Model("team-review-fixture", providerId = model.providerId)
        val reviewer = AssistantEntity(
            UUID.randomUUID().toString(),
            "Workflow reviewer",
            providerId = reviewModel.providerId,
            modelId = reviewModel.id,
            personaDefinition = "ROLE-B Review",
        )
        val members = if (withReviewer) listOf(member, reviewer) else listOf(member)
        val nodes = if (withReviewer) {
            listOf(
                DelegationContract.TeamWorkflowNode("step", member.id, taskTemplate = "Extract the facts"),
                DelegationContract.TeamWorkflowNode(
                    "review",
                    reviewer.id,
                    taskTemplate = "Check the facts",
                    dependsOn = listOf("step"),
                ),
            )
        } else {
            listOf(DelegationContract.TeamWorkflowNode("step", member.id))
        }
        val team = AgentTeam(
            name = "Fixture team",
            memberIds = members.map { it.id },
            workflow = DelegationContract.TeamWorkflow(nodes),
        )
        val chatId = groups.createChat("Team workflow fixture", team.memberIds, teamId = team.id)
        try {
            members.forEach { assistantRepository.upsert(it) }
            settings.upsertProvider(
                ProviderConfig(
                    model.providerId,
                    "Team workflow fixture",
                    type = ProviderType.OPENAI,
                    apiKey = "fixture",
                    baseUrl = server.baseUrl,
                    models = listOf(model, reviewModel),
                ),
            )
            settings.setActiveProvider(model.providerId)
            settings.saveSelectedModel(model.id)
            settings.updateMultiAgentConfig { it.copy(enabled = true, teams = it.teams + team) }
            withTimeout(5_000) { while (settings.multiAgentConfigCache.teams.none { it.id == team.id }) delay(25) }
            exercise(chatId, team)
        } finally {
            scheduler.stopAndAwaitGroup(chatId)
            groups.deleteChat(chatId)
            members.forEach { assistantRepository.delete(it.id) }
            settings.updateMultiAgentConfig { previousConfig }
            settings.deleteProvider(model.providerId)
            previousProvider?.let { settings.setActiveProvider(it) }
            settings.saveSelectedModel(previousModel)
        }
    }
}
