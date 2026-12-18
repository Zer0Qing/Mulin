package io.zer0.muse.schedule

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.RagCitation
import io.zer0.common.AppJson
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.groupchat.GroupChatMessageEntity
import io.zer0.muse.data.groupchat.GroupChatRepository
import io.zer0.muse.data.groupchat.groupAttachmentSerializer
import io.zer0.muse.data.knowledge.KnowledgeDocTitleRow
import io.zer0.muse.data.knowledge.KnowledgeSearchRow
import io.zer0.muse.knowledge.domain.KnowledgeScope
import io.zer0.muse.knowledge.domain.ScopeDoc
import io.zer0.muse.knowledge.retrieval.DefaultKnowledgeScopeResolver
import io.zer0.muse.rag.RagConfig
import io.zer0.muse.rag.RagInjection
import io.zer0.muse.rag.RagService
import io.zer0.muse.session.ConversationSessionManager
import io.zer0.muse.ui.groupchat.FileAttachment
import io.zer0.muse.ui.groupchat.GroupChatActivityHub
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GroupChatRagConvergenceTest {
    @Test
    fun memberOverrideAndFolderBindingLimitMentionRetrieval() = runTest {
        val fixture = Fixture(this)
        val text = "[1] Source: Allowed group notes"
        coEvery {
            fixture.rag.buildInjectionContextWithCitations(fixture.message.body, fixture.effectiveConfig, listOf(fixture.allowedId))
        } returns RagInjection(text, emptyList(), 0)

        val injection = checkNotNull(fixture.build())
        assertEquals(MessageRole.SYSTEM, injection.role)
        assertEquals(text, injection.content)
        coVerify(exactly = 1) {
            fixture.rag.buildInjectionContextWithCitations(any(), any(), any())
        }
    }

    @Test
    fun deniedBindingsAndNonpublicOrForeignInputsNeverRetrieve() = runTest {
        val fixture = Fixture(this)
        assertNull(fixture.build(fixture.message.copy(chatId = "other-group")))
        assertNull(fixture.build(fixture.message.copy(whisperTargetId = fixture.member.id)))
        coVerify(exactly = 0) { fixture.rag.resolveMentionToDocIds(any()) }

        for (denied in listOf(KnowledgeScope.Invalid, KnowledgeScope.None, KnowledgeScope.Failed("Read failed"))) {
            coEvery { fixture.rag.resolveBindingScope(any(), any()) } returns denied
            assertNull(fixture.build())
        }
        coVerify(exactly = 0) { fixture.rag.buildInjectionContextWithCitations(any(), any(), any()) }
        coVerify(exactly = 0) { fixture.groups.knowledgeExcerpts(any()) }
    }

    @Test
    fun boundDocumentWithoutAssistantLookupPermissionDoesNotReachRetrieval() = runTest {
        val fixture = Fixture(this)
        coEvery { fixture.rag.assistantLookupIds(setOf(fixture.allowedId)) } returns emptySet()
        assertNull(fixture.build())
        coVerify(exactly = 1) { fixture.rag.assistantLookupIds(setOf(fixture.allowedId)) }
        coVerify(exactly = 0) { fixture.rag.buildInjectionContextWithCitations(any(), any(), any()) }
        coVerify(exactly = 0) { fixture.groups.knowledgeExcerpts(any()) }
    }

    @Test
    fun selectedDocumentsCanOnlyInjectExcerptsFromTheMemberBinding() = runTest {
        val fixture = Fixture(this)
        every { fixture.members.mergeRagConfigOverride(fixture.member, fixture.base) } returns fixture.base
        coEvery { fixture.groups.visibleKnowledgeDocuments(any(), assistantUse = true) } answers {
            firstArg<List<String>>().map { KnowledgeDocTitleRow(it, it) }
        }
        coEvery { fixture.groups.knowledgeExcerpts(listOf(fixture.allowedId)) } returns
            listOf(KnowledgeSearchRow(fixture.allowedId, "Group notes", "Allowed excerpt"))

        val mixed = fixture.withSelection(fixture.allowedId, fixture.foreignId)
        val injection = checkNotNull(fixture.build(mixed, onlySelected = true))
        assertTrue(injection.content.contains("Allowed excerpt"))
        assertFalse(injection.content.contains(fixture.foreignId))
        assertNull(fixture.build(fixture.withSelection(fixture.foreignId), onlySelected = true))
        assertNull(fixture.build(mixed.copy(chatId = "other-group"), onlySelected = true))
        coVerify(exactly = 1) { fixture.groups.knowledgeExcerpts(any()) }
        coVerify(exactly = 0) { fixture.rag.buildInjectionContextWithCitations(any(), any(), any()) }
    }

    @Test
    fun injectedKnowledgeClosesItsBoundaryWhenOverBudget() = runTest {
        val fixture = Fixture(this)
        val text = "<knowledge_context>\n[1] Source: Allowed notes\n" +
            "x".repeat(10_000) + "\n[2] Source: Trimmed excerpt\n</knowledge_context>"
        val citations = listOf(
            RagCitation(1, fixture.allowedId, "Allowed notes", "chunk-1", 0, "Allowed", 1f, "vector"),
            RagCitation(2, fixture.allowedId, "Trimmed excerpt", "chunk-2", 1, "Trimmed", 1f, "vector"),
        )
        coEvery {
            fixture.rag.buildInjectionContextWithCitations(fixture.message.body, fixture.effectiveConfig, listOf(fixture.allowedId))
        } returns RagInjection(text, citations, 0)

        val injection = checkNotNull(fixture.build())
        assertTrue(injection.content.contains("[1] Source: Allowed notes"))
        assertTrue(injection.content.contains("</knowledge_context>"))
        assertFalse(injection.content.contains("[2] Source: Trimmed excerpt"))
        assertTrue(injection.ragCitations.isEmpty())
    }

    private class Fixture(scope: TestScope) {
        val allowedId = "group-notes"
        val foreignId = "different-library-notes"
        val member = AssistantEntity(
            id = "reviewer",
            name = "Reviewer",
            knowledgeFolderScopesJson = """["group-library::notes"]""",
        )
        val message = GroupChatMessageEntity(
            "request",
            "review-group",
            "user",
            "local_user",
            "User",
            "Compare @notes and @other notes",
        )
        val base = RagConfig(enabled = false)
        val effectiveConfig = base.copy(enabled = true, topK = 2)
        val groups = mockk<GroupChatRepository>()
        val members = mockk<AssistantRepository>()
        val rag = mockk<RagService>()
        private val settings = mockk<SettingsRepository>()
        private val scheduler = GroupChatScheduler(
            groups, members, mockk(), settings, scope.backgroundScope, mockk(),
            ChatGenerationManager(scope, ConversationSessionManager(scope.backgroundScope)),
            visionBridge = mockk(), ragService = rag, skillExecutor = mockk(), activityHub = GroupChatActivityHub(),
        )

        init {
            val folderBinding = listOf("group-library" to "notes")
            val resolver = DefaultKnowledgeScopeResolver(
                docsByKbIds = {
                    listOf(
                        ScopeDoc(allowedId, "group-library", "notes"),
                        ScopeDoc(foreignId, "different-library", "notes"),
                        ScopeDoc("other-folder", "group-library", "other"),
                    )
                },
            )
            coEvery { settings.getRagConfig() } returns base
            every { members.parseKnowledgeBaseIds(member) } returns emptyList()
            every { members.parseKnowledgeFolderScopes(member) } returns folderBinding
            every { members.mergeRagConfigOverride(member, base) } returns effectiveConfig
            coEvery { rag.resolveBindingScope(emptyList(), folderBinding) } coAnswers {
                resolver.resolveBinding(emptyList(), folderBinding)
            }
            coEvery { rag.assistantLookupIds(setOf(allowedId)) } returns setOf(allowedId)
            coEvery { rag.resolveMentionToDocIds(message.body) } returns listOf(allowedId, foreignId, "other-folder")
        }

        fun withSelection(vararg ids: String): GroupChatMessageEntity = message.copy(
            fileAttachmentsJson = AppJson.encodeToString(
                groupAttachmentSerializer,
                ids.map { FileAttachment(it, "text/plain", knowledgeDocumentId = it) },
            ),
        )

        suspend fun build(input: GroupChatMessageEntity = message, onlySelected: Boolean = false) =
            scheduler.buildGroupRagSystemMessage(message.chatId, member, input, onlySelected)
    }
}
