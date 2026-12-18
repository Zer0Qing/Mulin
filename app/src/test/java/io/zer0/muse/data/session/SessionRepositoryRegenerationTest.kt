package io.zer0.muse.data.session

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.ToolCallInfo
import io.zer0.ai.core.UIMessage
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.chat.ConversationTree
import io.zer0.muse.data.chat.ConversationTreeSnapshotStore
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.Executor
import kotlin.uuid.Uuid

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SessionRepositoryRegenerationTest {
    private lateinit var database: MuseDb
    private lateinit var repository: SessionRepository
    private lateinit var context: Context
    private var previousFts5 = false
    private val question = UIMessage(role = MessageRole.USER, content = "question")
    private val original = UIMessage(role = MessageRole.ASSISTANT, content = "original answer")
    private val placeholder = UIMessage(
        role = MessageRole.ASSISTANT,
        content = "",
        variantGroupId = original.id.toString(),
        variantIndex = 1,
        variantCount = 2,
        parentGroupId = question.id.toString(),
    )

    @Before
    fun setUp() = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        previousFts5 = MessageFtsRuntime.useFts5
        val directExecutor = Executor { it.run() }
        database = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java)
            .setQueryExecutor(directExecutor)
            .setTransactionExecutor(directExecutor)
            .allowMainThreadQueries()
            .build()
        repository = newRepository()
        database.sessionDao().insert(SessionEntity("session", "Fixture", 1, 1, messageCount = 2))
        database.messageDao().upsertAll(
            listOf(
                MessageEntity(question.id.toString(), "session", "USER", question.content, createdAt = 1, seq = 1),
                MessageEntity(original.id.toString(), "session", "ASSISTANT", original.content, createdAt = 2, seq = 2),
            ),
        )
        MessageFtsRuntime.useFts5 = true
    }

    @After
    fun tearDown() {
        database.close()
        MessageFtsRuntime.useFts5 = previousFts5
    }

    @Test
    fun editedQuestionIdentityCommitsWithItsReplyPlaceholder() = runBlocking {
        val tree = ConversationTree.build(listOf(question, original))
        val edit = requireNotNull(tree.editUserMessage(question.id, "Edited question"))
        assertTrue(repository.saveEditedQuestion("session", question, edit, ProcessWriteGate.generation))

        val recovered = requireNotNull(newRepository().getPendingEditedQuestion("session"))
        assertEquals(edit.newUserMessage.id.toString(), recovered.userMessageId)
        assertEquals(edit.newAssistantPlaceholder.id.toString(), recovered.assistantMessageId)
        assertEquals(edit.newAssistantPlaceholder.id, repository.getMessageAsUiMessage("session", recovered.assistantMessageId)?.id)
        assertNull(repository.getMessageAsUiMessage("another-session", recovered.assistantMessageId))
        assertTrue(repository.getPendingOutbox("session").isEmpty())
        repository.upsertMessage(
            "session",
            edit.newAssistantPlaceholder.copy(content = "Recovered answer"),
            editedQuestionId = recovered.userMessageId,
            expectedWriteGeneration = ProcessWriteGate.generation,
        )
        assertNull(repository.getPendingEditedQuestion("session"))
    }

    @Test
    fun exactParentsSurviveReloadAndContextExcludesSiblings() = runBlocking {
        val retry = placeholder.copy(content = "Second answer")
        assertTrue(repository.prepareRegeneratedReply("session", placeholder, ProcessWriteGate.generation))
        repository.upsertMessage("session", retry, regeneratedReplyId = retry.id.toString())
        val follow = UIMessage(role = MessageRole.USER, content = "Follow second", parentMessageId = retry.id.toString())
        repository.appendMessage("session", follow)
        val received = requireNotNull(newRepository().getMessageAsUiMessage("session", follow.id.toString()))
        assertEquals(retry.id.toString(), received.parentMessageId)
        val first = requireNotNull(repository.readChatMessageContext("session", original.id.toString()))
        assertEquals(listOf(question.id, original.id), first.messages.map { it.id })
        val second = requireNotNull(repository.readChatMessageContext("session", retry.id.toString()))
        assertEquals(listOf(question.id, retry.id, follow.id), second.messages.map { it.id })
    }

    @Test
    fun findInConversationSearchesOlderVersionsByLiteralVisibleText() = runBlocking {
        val note = Uuid.random().toString()
        val latest = Uuid.random().toString()
        val archived = Uuid.random().toString()
        database.sessionDao().insert(SessionEntity("other-session", "Other", 1, 1))
        val distant = List(225) { index ->
            MessageEntity(Uuid.random().toString(), "session", "USER", "Unrelated $index", seq = 5L + index, createdAt = 5L + index)
        }
        database.messageDao().upsertAll(
            distant + listOf(
                MessageEntity(
                    note, "session", "ASSISTANT", "<think>hidden transcript</think> СНЕГ_100%", createdAt = 3, seq = 3,
                    variantGroupId = original.id.toString(),
                ),
                MessageEntity(latest, "session", "ASSISTANT", "снег_100% nearby", createdAt = 250, seq = 250),
                MessageEntity(archived, "session", "ASSISTANT", "Снег_100% deleted", createdAt = 251, seq = 251, deletedAt = 252),
                MessageEntity(Uuid.random().toString(), "other-session", "USER", "снег_100% foreign", createdAt = 4, seq = 4),
                MessageEntity(Uuid.random().toString(), "session", "TOOL", "снег_100% tool output", createdAt = 4, seq = 4),
            ),
        )

        assertEquals(listOf(note, latest), repository.findChatMessageIds("session", "снег_100%"))
        assertTrue(repository.findChatMessageIds("session", "hidden transcript").isEmpty())
    }

    @Test
    fun contextAroundAnExactVersionPagesTowardBothEndsWithoutDuplicates() = runBlocking {
        val rows = List(79) { index ->
            MessageEntity(
                Uuid.random().toString(),
                "session",
                "ASSISTANT",
                "Stored reply $index",
                seq = 3 + index.toLong(),
                createdAt = 3 + index.toLong(),
            )
        }
        val target = rows[38]
        val deleted = rows[36].copy(deletedAt = 200)
        database.messageDao().upsertAll(rows.map { if (it.id == deleted.id) deleted else it })
        val context = requireNotNull(repository.readChatMessageContext("session", target.id))
        val centerIds = context.messages.map { it.id.toString() }
        assertEquals(target.id, centerIds[12])
        assertFalse(deleted.id in centerIds)
        val before = repository.readChatContextPage("session", requireNotNull(context.older), earlier = true)
        val after = repository.readChatContextPage("session", requireNotNull(context.newer), earlier = false)
        assertTrue(before.messages.all { it.seq < context.messages.first().seq })
        assertTrue(after.messages.all { it.seq > context.messages.last().seq })
        assertTrue(after.older != null && before.newer != null)
        assertNull(repository.readChatMessageContext("session", deleted.id))
        assertNull(repository.readChatMessageContext("other-session", target.id))
    }

    @Test
    fun chatHistoryLoadsWholeVersionFamiliesAndContinuesFromTheUnexpandedWindow() = runBlocking {
        val questionGroup = "question-versions"
        val replyGroup = original.id.toString()
        val newerQuestion = Uuid.random().toString()
        val newerAnswer = Uuid.random().toString()
        val retry = Uuid.random().toString()
        val gap = List(5) {
            MessageEntity(Uuid.random().toString(), "session", "USER", "Middle $it", createdAt = 5, seq = 5)
        }
        val deleted = MessageEntity(
            Uuid.random().toString(), "session", "ASSISTANT", "Deleted version", createdAt = 7,
            seq = 7, variantGroupId = replyGroup, parentGroupId = question.id.toString(), deletedAt = 20,
        )
        database.sessionDao().insert(SessionEntity("other-session", "Other", 1, 1))
        val foreign = deleted.copy(id = Uuid.random().toString(), sessionId = "other-session", content = "Other chat", deletedAt = null)
        database.messageDao().upsertAll(
            listOf(
                MessageEntity(question.id.toString(), "session", "USER", question.content, createdAt = 1, seq = 1, variantGroupId = questionGroup),
                MessageEntity(original.id.toString(), "session", "ASSISTANT", original.content, createdAt = 2, seq = 2, parentGroupId = question.id.toString()),
                MessageEntity(newerQuestion, "session", "USER", "Edited question", createdAt = 3, seq = 10, variantGroupId = questionGroup, variantIndex = 1),
                MessageEntity(newerAnswer, "session", "ASSISTANT", "Edited answer", createdAt = 4, seq = 11, parentMessageId = newerQuestion),
                MessageEntity(
                    retry, "session", "ASSISTANT", "Retry", createdAt = 3, seq = 12, variantGroupId = replyGroup, variantIndex = 1,
                    parentGroupId = question.id.toString(),
                ),
                deleted,
                foreign,
            ) + gap,
        )

        val first = repository.readChatHistoryPage("session", pageSize = 2)
        val baseIds = setOf(question.id.toString(), original.id.toString(), newerQuestion, newerAnswer, retry)
        assertEquals(baseIds, first.messages.mapTo(HashSet()) { it.id.toString() })
        assertEquals(MessageHistoryCursor(11, 4, newerAnswer), first.older)
        val tree = ConversationTree.build(first.messages)
        val turns = tree.userNodes.single().variants
        assertEquals(listOf(original.id.toString(), retry), turns.first().assistantNodes.single().variants.map { it.id.toString() })
        assertEquals(newerAnswer, turns.last().assistantNodes.single().currentVariant?.id.toString())

        val allIds = baseIds.toMutableSet()
        var cursor = first.older
        repeat(8) {
            val before = cursor ?: return@repeat
            val page = repository.readChatHistoryPage("session", before, 2)
            allIds += page.messages.map { it.id.toString() }
            cursor = page.older
        }
        assertNull(cursor)
        assertEquals(baseIds + gap.map { it.id }, allIds)
        assertEquals(1, database.messageDao().getById("session", original.id.toString())?.variantCount)
    }

    @Test
    fun retryFamilyRestoresOlderToolCardsFromBothReplyAndToolOnlyPages() = runBlocking {
        val first = original.copy(content = "", reasoning = "Old reasoning", seq = 2)
        val replies = listOf(first) + listOf(5L, 7L, 8L, 9L).mapIndexed { index, seq ->
            UIMessage(
                role = MessageRole.ASSISTANT, content = "Version ${index + 2}", seq = seq,
                variantGroupId = first.id.toString(), variantIndex = index + 1, variantCount = 5,
                parentGroupId = question.id.toString(),
            )
        }
        val follow = UIMessage(
            role = MessageRole.USER,
            content = "Quoted follow-up",
            seq = 6,
            parentMessageId = replies[1].id.toString(),
            replyToMessageId = replies[1].id.toString(),
        )
        fun tool(parent: UIMessage, seq: Long, legacy: Boolean = false) = UIMessage(
            role = MessageRole.ASSISTANT,
            content = "",
            seq = seq,
            parentGroupId = parent.id.toString().takeIf { legacy },
            parentMessageId = parent.id.toString().takeUnless { legacy },
            toolCallInfo = ToolCallInfo("fixture", "{}", "Stored result", true),
        )
        val oldTools = listOf(tool(first, 3), tool(first, 4, legacy = true))
        val lastTool = tool(replies[2], 10)
        (replies + oldTools + follow + lastTool).sortedBy { it.seq }.forEach { repository.appendMessage("session", it) }
        database.sessionDao().insert(SessionEntity("other-session", "Other fixture", 1, 1))
        val foreign = tool(first, 3)
        repository.appendMessage("other-session", foreign)

        val toolPage = repository.readChatHistoryPage("session", pageSize = 1)
        val nextCursor = requireNotNull(toolPage.older)
        assertEquals(lastTool.id.toString(), nextCursor.messageId)
        val replyPage = repository.readChatHistoryPage("session", before = nextCursor, pageSize = 1)
        assertEquals(replies.last().id.toString(), replyPage.older?.messageId)
        for (page in listOf(toolPage, replyPage)) {
            val tree = ConversationTree.build(page.messages)
            val branch = requireNotNull(tree.selectMessageVersion(first.id))
            assertEquals(listOf(question.id) + oldTools.map { it.id } + first.id, branch.displayMessages.map { it.id })
            assertEquals(0, branch.branchInfoFor(first.id)?.selectIndex)
            assertEquals(5, branch.branchInfoFor(first.id)?.branchCount)
            assertFalse(page.messages.any { it.id == foreign.id })
            val third = requireNotNull(tree.selectMessageVersion(replies[2].id))
            assertEquals(listOf(question.id, lastTool.id, replies[2].id), third.displayMessages.map { it.id })
        }

        val quoted = requireNotNull(repository.readChatMessageContext("session", replies[1].id.toString()))
        assertEquals(listOf(question.id, replies[1].id, follow.id), quoted.messages.map { it.id })
        assertEquals(replies[1].id.toString(), quoted.messages.last().replyToMessageId)
        val tree = requireNotNull(ConversationTree.build(toolPage.messages).selectMessageVersion(first.id))
        val snapshotId = Uuid.random().toString()
        val snapshots = ConversationTreeSnapshotStore(context)
        try {
            snapshots.save(snapshotId, tree)
            val selection = requireNotNull(ConversationTreeSnapshotStore(context).load(snapshotId))
            val reopened = repository.readChatHistoryPage("session", pageSize = 1, selectedPathIds = selection.snapshotVisibleIds)
            val restored = ConversationTree.build(reopened.messages, selection)
            assertEquals(tree.displayMessages.map { it.id }, restored.displayMessages.map { it.id })

            val removed = repository.deleteChatMessages(
                "session",
                setOf(replies[2].id.toString()),
                includeFollowing = false,
                previousTree = restored,
                generation = ProcessWriteGate.generation,
            )
            assertEquals(setOf(replies[2].id, lastTool.id), removed)
            val withoutDeleted = repository.readChatHistoryPage("session", pageSize = 1, selectedPathIds = selection.snapshotVisibleIds)
            val rebuilt = ConversationTree.build(withoutDeleted.messages, selection)
            assertEquals(tree.displayMessages.map { it.id }, rebuilt.displayMessages.map { it.id })
            val fifth = rebuilt.selectAssistantVariant(question.id.toString(), first.id.toString(), 3)
            assertEquals(replies.last().id, fifth.displayMessages.last().id)
            assertEquals(4, fifth.branchInfoFor(replies.last().id)?.branchCount)
        } finally {
            snapshots.delete(snapshotId)
        }
    }

    @Test
    fun legacyReplyVersionsTakeTheirOwnerFromTheOldestVersion() = runBlocking {
        val followingQuestionId = Uuid.random().toString()
        val retryId = Uuid.random().toString()
        database.messageDao().upsertAll(
            listOf(
                MessageEntity(followingQuestionId, "session", "USER", "Unrelated question", createdAt = 4, seq = 4),
                MessageEntity(
                    retryId,
                    "session",
                    "ASSISTANT",
                    "Old retry without a parent",
                    createdAt = 3,
                    seq = 8,
                    variantGroupId = original.id.toString(),
                    variantIndex = 1,
                ),
            ),
        )
        val page = repository.readChatHistoryPage("session", pageSize = 1)
        val tree = ConversationTree.build(page.messages)
        val owner = tree.userNodes.single { it.currentVariant?.message?.id == question.id }
        assertEquals(
            listOf(original.id.toString(), retryId),
            owner.currentVariant?.assistantNodes?.single()?.variants?.map { it.id.toString() },
        )
    }

    @Test
    fun originalQuestionVersionKeepsItsUnlinkedReplyAcrossPages() = runBlocking {
        val followingQuestion = Uuid.random().toString()
        val editedQuestion = Uuid.random().toString()
        database.messageDao().upsertAll(
            listOf(
                MessageEntity(followingQuestion, "session", "USER", "Unrelated question", createdAt = 4, seq = 4),
                MessageEntity(Uuid.random().toString(), "session", "ASSISTANT", "Unrelated reply", createdAt = 5, seq = 5),
                MessageEntity(
                    editedQuestion,
                    "session",
                    "USER",
                    "Edited question",
                    createdAt = 3,
                    seq = 8,
                    variantGroupId = question.id.toString(),
                    variantIndex = 1,
                ),
            ),
        )
        val page = repository.readChatHistoryPage("session", pageSize = 1)
        val variants = ConversationTree.build(page.messages).userNodes.single().variants
        assertEquals(listOf(question.id.toString(), editedQuestion), variants.map { it.message.id.toString() })
        assertEquals(original.id, variants.first().assistantNodes.single().currentVariant?.id)
        assertTrue(variants.last().assistantNodes.isEmpty())
    }

    @Test
    fun failedCheckpointWriteRollsBackTheVersionAndKeepsTheOriginal() {
        database.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER reject_regeneration_checkpoint BEFORE INSERT ON generation_checkpoints " +
                "BEGIN SELECT RAISE(ABORT, 'fixture failed to save checkpoint'); END",
        )
        assertThrows(android.database.sqlite.SQLiteConstraintException::class.java) {
            runBlocking { repository.prepareRegeneratedReply("session", placeholder, ProcessWriteGate.generation) }
        }
        runBlocking {
            assertNull(repository.getMessageById(placeholder.id.toString()))
            val saved = requireNotNull(repository.getMessageById(original.id.toString()))
            assertEquals(original.content, saved.content)
            assertNull(saved.variantGroupId)
            assertEquals(1, saved.variantCount)
            assertEquals(2, database.sessionDao().getById("session")?.messageCount)
            assertTrue(database.generationCheckpointDao().getBySession("session").isEmpty())
        }
    }

    @Test
    fun unansweredFollowupReusesItsQuestionAndReplyAcrossFailureAndReopen() = runBlocking {
        val generation = ProcessWriteGate.generation
        val second = placeholder.copy(createdAt = 3)
        assertTrue(repository.prepareRegeneratedReply("session", second, generation))
        repository.upsertMessage("session", second.copy(content = "Second answer"), regeneratedReplyId = second.id.toString())
        val followup = UIMessage(role = MessageRole.USER, content = "Follow-up", createdAt = 4, parentMessageId = second.id.toString())
        val optimistic = UIMessage(role = MessageRole.ASSISTANT, content = "", createdAt = 5, parentGroupId = followup.id.toString())
        val outbox = MessageOutboxEntity(
            id = Uuid.random().toString(),
            sessionId = "session",
            text = followup.content,
            userMessageId = followup.id.toString(),
            assistantMessageId = optimistic.id.toString(),
            createdAt = 4,
        )
        repository.acceptOutbox(outbox, generation)
        assertEquals(followup.id, repository.applyOutboxUserMessage(outbox.id, "session", followup, generation)?.id)
        repository.upsertGenerationCheckpointAndDeleteOutbox("session", outbox.userMessageId, outbox.assistantMessageId, "", 20, outbox.id)
        assertTrue(repository.getPendingOutbox("session").isEmpty())
        assertNull(repository.getMessageById(optimistic.id.toString()))
        val tree = ConversationTree.build(repository.getAllMessagesForWarmup("session") + optimistic)
        val retry = requireNotNull(tree.retryLatestAssistant(followup.id).newMessage)
        assertEquals(0, retry.variantIndex)
        assertEquals(optimistic.id, retry.id)

        repository.settleUnansweredReplyCheckpoint("session", retry.id.toString(), 20, generation, keepForRetry = true)
        val reopened = newRepository()
        reopened.recoverInterruptedGenerations()
        assertNull(reopened.getMessageById(optimistic.id.toString()))
        assertEquals(optimistic.id.toString(), reopened.getUnansweredReplyRetry("session", followup.id.toString())?.assistantMessageId)
        assertTrue(reopened.prepareRegeneratedReply("session", retry, generation, 21, reuseFailedReply = true))
        assertFalse(reopened.prepareRegeneratedReply("session", retry, generation, 22, reuseFailedReply = true))
        assertTrue(reopened.discardEmptyRegeneratedReply("session", retry, generation, keepUnansweredRetry = true, startedAt = 21))
        assertNull(reopened.getMessageById(optimistic.id.toString()))
        assertEquals(4, database.sessionDao().getById("session")?.messageCount)
        assertEquals(21L, newRepository().getUnansweredReplyRetry("session", followup.id.toString())?.createdAt)

        assertTrue(reopened.prepareRegeneratedReply("session", retry, generation, 22, reuseFailedReply = true))
        assertFalse(reopened.discardEmptyRegeneratedReply("session", retry, generation, startedAt = 21))
        reopened.upsertMessage("session", retry.copy(content = "Answer"), regeneratedReplyId = retry.id.toString())
        assertNull(reopened.getUnansweredReplyRetry("session", followup.id.toString()))
        assertEquals(2, reopened.getVariants(original.id.toString()).size)
        val history = reopened.getAllMessagesForWarmup("session")
        assertEquals(listOf(question.id, followup.id), history.filter { it.role == MessageRole.USER }.map { it.id })
        assertEquals(retry.id, ConversationTree.build(history).displayMessages.last().id)
    }

    @Test
    fun reusingALegacyBlankRowPreservesSequenceAndRefusesReasoningOnlyProgress() = runBlocking {
        val generation = ProcessWriteGate.generation
        val followup = UIMessage(role = MessageRole.USER, content = "Follow-up", createdAt = 4, parentMessageId = original.id.toString())
        val blank = UIMessage(role = MessageRole.ASSISTANT, content = "", createdAt = 5, parentGroupId = followup.id.toString())
        repository.appendMessage("session", followup)
        repository.appendMessage("session", blank)
        val legacyRow = requireNotNull(repository.getMessageById(blank.id.toString()))
        val tree = ConversationTree.build(repository.getAllMessagesForWarmup("session"))
        val retry = requireNotNull(tree.retryLatestAssistant(followup.id).newMessage)

        database.messageDao().upsert(legacyRow.copy(reasoning = "Some thoughts"))
        assertFalse(repository.prepareRegeneratedReply("session", retry, generation, 10, reuseFailedReply = true))
        assertEquals("Some thoughts", repository.getMessageById(blank.id.toString())?.reasoning)
        database.messageDao().upsert(legacyRow)
        assertTrue(repository.prepareRegeneratedReply("session", retry, generation, 10, reuseFailedReply = true))
        assertEquals(legacyRow.seq, repository.getMessageById(blank.id.toString())?.seq)
        assertEquals(4, database.sessionDao().getById("session")?.messageCount)
    }

    @Test
    fun coldStartPreservesAnUnansweredQuestionButStopDoesNotRestoreItsRetry() = runBlocking {
        val generation = ProcessWriteGate.generation
        val followup = UIMessage(role = MessageRole.USER, content = "Follow-up", createdAt = 4, parentMessageId = original.id.toString())
        repository.appendMessage("session", followup)
        val reply = Uuid.random().toString()
        repository.upsertGenerationCheckpoint("session", followup.id.toString(), reply, "", 10)
        repeat(2) { newRepository().recoverInterruptedGenerations() }
        assertNull(repository.getMessageById(reply))
        assertEquals(reply, repository.getUnansweredReplyRetry("session", followup.id.toString())?.assistantMessageId)
        assertNull(repository.getUnansweredReplyRetry("session", question.id.toString()))

        repository.deleteGenerationCheckpoint(reply)
        repository.upsertGenerationCheckpoint("session", followup.id.toString(), reply, "", 11)
        repository.settleUnansweredReplyCheckpoint("session", reply, 11, generation, keepForRetry = false)
        newRepository().recoverInterruptedGenerations()
        assertNull(repository.getUnansweredReplyRetry("session", followup.id.toString()))
        assertNull(repository.getMessageById(reply))
    }

    @Test
    fun persistedToolRoundBlocksRetryEvenWhenTheReplyHasNoBody() = runBlocking {
        val generation = ProcessWriteGate.generation
        val followup = UIMessage(
            role = MessageRole.USER,
            content = "Tool follow-up",
            createdAt = 4,
            parentMessageId = original.id.toString(),
        )
        repository.appendMessage("session", followup)
        val blank = UIMessage(role = MessageRole.ASSISTANT, content = "", createdAt = 5, parentGroupId = followup.id.toString())
        val tree = ConversationTree.build(repository.getAllMessagesForWarmup("session") + blank)
        val retry = requireNotNull(tree.retryLatestAssistant(followup.id).newMessage)
        repository.upsertGenerationCheckpoint("session", followup.id.toString(), blank.id.toString(), "", 10)
        database.conversationTurnDao().upsert(
            ConversationTurnEntity(
                "turn",
                "session",
                followup.id.toString(),
                blank.id.toString(),
                "FAILED",
                startedAt = 10,
                updatedAt = 10,
            ),
        )
        database.toolRoundDao().upsert(
            ToolRoundEntity("receipt", "turn", 1, "call", "fixture", "{}", resultJson = "{}", status = "SUCCESS", startedAt = 10),
        )

        assertFalse(repository.prepareRegeneratedReply("session", retry, generation, 11, reuseFailedReply = true))
        assertNull(repository.getUnansweredReplyRetry("session", followup.id.toString()))
        assertNull(repository.getMessageById(blank.id.toString()))
    }

    @Test
    fun discardRemovesOnlyTheEmptyVersionAndKeepsAnyPartialReply() = runBlocking {
        val generation = ProcessWriteGate.generation
        assertTrue(repository.prepareRegeneratedReply("session", placeholder, generation))
        assertEquals(2, repository.getMessageById(original.id.toString())?.variantCount)
        assertFalse(repository.prepareRegeneratedReply("session", placeholder.copy(id = kotlin.uuid.Uuid.random()), generation))
        assertTrue(repository.discardEmptyRegeneratedReply("session", placeholder, generation))
        assertNull(repository.getMessageById(placeholder.id.toString()))
        assertEquals(1, repository.getMessageById(original.id.toString())?.variantCount)
        assertEquals(2, database.sessionDao().getById("session")?.messageCount)

        assertTrue(repository.prepareRegeneratedReply("session", placeholder, generation))
        repository.upsertMessage("session", placeholder.copy(content = "partial reply"))
        assertFalse(repository.discardEmptyRegeneratedReply("session", placeholder, generation))
        assertEquals("partial reply", repository.getMessageById(placeholder.id.toString())?.content)
        assertEquals(original.content, repository.getMessageById(original.id.toString())?.content)
    }

    @Test
    fun coldStartDropsTheEmptyVersionEvenBeforeTheModelRequest() = runBlocking {
        assertTrue(repository.prepareRegeneratedReply("session", placeholder, ProcessWriteGate.generation, startedAt = 51))
        val checkpoint = database.generationCheckpointDao().getPendingRegeneratedReplies().single()
        assertEquals(51L, checkpoint.createdAt)
        assertEquals(placeholder.id.toString(), checkpoint.assistantMessageId)

        newRepository().recoverRegeneratedRepliesBeforeChatReads()

        assertNull(repository.getMessageById(placeholder.id.toString()))
        assertEquals(original.content, repository.getMessageById(original.id.toString())?.content)
        assertEquals(1, repository.getMessageById(original.id.toString())?.variantCount)
        assertEquals(2, database.sessionDao().getById("session")?.messageCount)
        assertTrue(database.generationCheckpointDao().getBySession("session").isEmpty())
    }

    @Test
    fun coldStartKeepsTheLongestPartialDraftAndTheOriginalVersion() = runBlocking {
        assertTrue(repository.prepareRegeneratedReply("session", placeholder, ProcessWriteGate.generation, startedAt = 51))
        repository.upsertMessage("session", placeholder.copy(content = "Saved draft"), skipFts = true)
        repository.upsertGenerationCheckpoint(
            "session",
            question.id.toString(),
            placeholder.id.toString(),
            "Saved draft continued",
            51,
            isRegeneratedReply = true,
        )

        repeat(2) { newRepository().recoverInterruptedGenerations() }

        val versions = repository.getVariants(original.id.toString())
        assertEquals(listOf(original.content, MessageMarkers.markInterrupted("Saved draft continued")), versions.map { it.content })
        assertEquals(listOf(2, 2), versions.map { it.variantCount })
        assertEquals(3, database.sessionDao().getById("session")?.messageCount)
        assertTrue(database.generationCheckpointDao().getBySession("session").isEmpty())
    }

    @Test
    fun completedVersionAndItsCheckpointAreSettledTogether() = runBlocking {
        assertTrue(repository.prepareRegeneratedReply("session", placeholder, ProcessWriteGate.generation))
        repository.upsertMessage("session", placeholder.copy(content = "Final"), regeneratedReplyId = placeholder.id.toString())
        assertTrue(database.generationCheckpointDao().getBySession("session").isEmpty())

        newRepository().recoverInterruptedGenerations()

        assertEquals("Final", repository.getMessageById(placeholder.id.toString())?.content)
    }

    private fun newRepository() = SessionRepository(
        database.sessionDao(),
        database.messageDao(),
        database,
        context,
        MessageImageStore(context.cacheDir),
    )
}
