package io.zer0.muse.ui.groupchat

import android.content.Context
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.groupchat.GroupArchiveResult
import io.zer0.muse.data.groupchat.GroupChatRepository
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.androidx.compose.koinViewModel
import org.koin.core.context.GlobalContext
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class GroupChatManagementDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val repository get() = GlobalContext.get().get<GroupChatRepository>()
    private val members = listOf(
        AssistantEntity(id = UUID.randomUUID().toString(), name = "Lena"),
        AssistantEntity(id = UUID.randomUUID().toString(), name = "Sam"),
    )

    @Test
    fun templateCreationValidatesSpeakersKeepsTheFormOnFailureAndSavesTheMode() {
        val attemptedId = AtomicReference<String>()
        val completedId = AtomicReference<String>()
        val releaseWrite = CompletableDeferred<Unit>()
        try {
            var showing by mutableStateOf(true)
            compose.setContent {
                val vm: GroupChatViewModel = koinViewModel()
                MuseTheme {
                    if (showing) {
                        CreateGroupChatDialog(
                            members,
                            emptyList(),
                            onDismiss = { showing = false },
                        ) { name, selected, team, mode, length, id ->
                            attemptedId.set(id)
                            releaseWrite.await()
                            val result = vm.createChat(name, selected, team, mode, length, id)
                            completedId.set(result)
                            result != null
                        }
                    }
                }
            }
            val create = compose.onNodeWithText(label(R.string.groupchat_create_btn))
            val field = compose.onNode(hasSetTextAction())
            create.assertIsNotEnabled()
            compose.onNodeWithText(label(R.string.groupchat_name_required)).assertExists()
            compose.onNodeWithText(label(R.string.groupchat_member_required)).assertExists()
            compose.onNodeWithText("Lena").performClick()
            field.performTextReplacement("   ")
            create.assertIsNotEnabled()
            field.performTextReplacement("Project review")
            create.assertIsEnabled()

            compose.onNodeWithText(label(R.string.groupchat_template_debate)).performClick()
            compose.onNode(hasSetTextAction() and hasText("Project review")).assertIsDisplayed()
            create.assertIsNotEnabled()
            waitForText(label(R.string.groupchat_need_two_speakers))
            assertNull(attemptedId.get())

            compose.onNodeWithText("Sam").performClick()
            create.assertIsEnabled()
            assertTrue(ProcessWriteGate.begin())
            try {
                compose.onNodeWithText(label(R.string.groupchat_create_btn)).performClick()
                waitForText(label(R.string.groupchat_saving))
                compose.onNodeWithText(label(R.string.groupchat_saving)).assertIsNotEnabled()
                releaseWrite.complete(Unit)
                waitForText(label(R.string.common_save_failed))
                assertNull(runBlocking { repository.getChat(requireNotNull(attemptedId.get())) })
            } finally {
                ProcessWriteGate.end()
            }

            compose.onNodeWithText(label(R.string.common_retry)).performClick()
            compose.waitUntil(8_000) { completedId.get() != null }
            val id = requireNotNull(completedId.get())
            val group = runBlocking { requireNotNull(repository.getChat(id)) }
            assertEquals("Project review", group.name)
            assertEquals("debate", group.discussionMode)
            assertEquals("standard", group.replyLengthMode)
            assertEquals(members.map { it.id }, repository.parseMemberIds(group))
            assertEquals(
                id,
                runBlocking {
                    repository.createChat("Retried", members.map { it.id }, discussionMode = "debate", creationId = id)
                },
            )
            assertEquals(group.name, runBlocking { repository.getChat(id)?.name })
        } finally {
            releaseWrite.complete(Unit)
            attemptedId.get()?.let { id -> runBlocking { repository.deleteChat(id) } }
        }
    }

    @Test
    fun editingPrunesRemovedRolesAndRejectsAnEmptySpeakingRoster() = runBlocking {
        val assistantRepository = GlobalContext.get().get<AssistantRepository>()
        val third = AssistantEntity(id = UUID.randomUUID().toString(), name = "Third")
        val roster = members + third
        val memberIds = roster.map { it.id }
        val id = repository.createChat("Review fixture", memberIds, discussionMode = "host")
        try {
            roster.forEach { assistantRepository.upsert(it) }
            assertFalse(repository.updateChat(id, observerIds = memberIds))
            assertEquals("host", repository.getChat(id)?.discussionMode)
            assertTrue(
                repository.updateChat(
                    id,
                    memberIds = listOf(memberIds[1], third.id),
                    discussionMode = "round_robin",
                    hostId = "",
                    observerIds = listOf(memberIds.first(), third.id),
                ),
            )
            val edited = requireNotNull(repository.getChat(id))
            assertNull(edited.hostId)
            assertEquals(listOf(third.id), repository.parseObserverIds(edited))
            assertEquals(listOf(memberIds[1], third.id), repository.parseMemberIds(edited))
            assistantRepository.upsert(members[1].copy(enabled = false))
            assertTrue(repository.updateChat(id, name = "Renamed unavailable roster"))
            assertFalse(repository.updateChat(id, observerIds = listOf(memberIds[1], third.id)))
            assertNull(
                repository.sendMessage(
                    chatId = id,
                    senderType = "assistant",
                    senderId = memberIds[1],
                    senderName = members[1].name,
                    body = "Finished after permission changed",
                    expectedPublicSpeakerId = memberIds[1],
                ),
            )
            val retained = requireNotNull(repository.getChat(id))
            assertEquals("Renamed unavailable roster", retained.name)
            assertEquals(listOf(third.id), repository.parseObserverIds(retained))
            assertFalse(repository.updateChat(UUID.randomUUID().toString(), name = "Missing"))
        } finally {
            repository.deleteChat(id)
            roster.forEach { assistantRepository.delete(it.id) }
        }
    }

    @Test
    fun unavailableMemberCannotHostAndReenabledMemberCanBeChosenExplicitly() {
        val assistantRepository = GlobalContext.get().get<AssistantRepository>()
        val id = runBlocking {
            members.forEach { assistantRepository.upsert(it) }
            repository.createChat("Discussion", members.map { it.id })
        }
        try {
            val unavailable = members.last().copy(allowGroupChat = false)
            runBlocking {
                assistantRepository.upsert(unavailable)
                assertFalse(repository.updateChat(id, discussionMode = "host", hostId = unavailable.id))
            }
            compose.setContent { MuseTheme { GroupChatDetailScreen(chatId = id, onBack = {}) } }
            val rosterLabel = context.getString(R.string.groupchat_members_title, 2)
            waitForText(rosterLabel)
            compose.onNodeWithText(rosterLabel).performClick()
            waitForText(label(R.string.groupchat_member_unavailable))
            compose.onNodeWithText(label(R.string.groupchat_edit_members)).performClick()
            waitForText(label(R.string.groupchat_edit_title))
            val unavailableLabel = context.getString(R.string.groupchat_member_unavailable_name, unavailable.name)
            compose.onNodeWithText(unavailableLabel).performScrollTo().assertIsOn()
            compose.onNodeWithText(label(R.string.groupchat_mode_host)).performScrollTo().performClick()
            compose.onNodeWithText(label(R.string.groupchat_need_two_speakers)).assertExists()
            compose.onNodeWithText(label(R.string.common_save)).performClick()
            assertEquals("round_robin", runBlocking { repository.getChat(id)?.discussionMode })

            runBlocking { assistantRepository.upsert(members.last()) }
            val hostTag = "group-discussion-host-${unavailable.id}"
            compose.waitUntil(8_000) {
                compose.onAllNodes(hasText(label(R.string.groupchat_host_required))).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText(label(R.string.groupchat_host_required)).assertExists()
            compose.onNodeWithTag(hostTag).performScrollTo().assertIsDisplayed().performClick().assertIsSelected()
            compose.onNodeWithText(label(R.string.groupchat_host_required)).assertDoesNotExist()
            compose.onNodeWithText(label(R.string.common_save)).performClick()
            compose.waitUntil(8_000) {
                compose.onAllNodes(hasText(label(R.string.groupchat_edit_title))).fetchSemanticsNodes().isEmpty()
            }
            val group = runBlocking { requireNotNull(repository.getChat(id)) }
            assertEquals("host", group.discussionMode)
            assertEquals(unavailable.id, group.hostId)
        } finally {
            runBlocking {
                repository.deleteChat(id)
                members.forEach { assistantRepository.delete(it.id) }
            }
        }
    }

    @Test
    fun twoMissingMembersCanBeIdentifiedAndRemovedIndependently() {
        val missing = listOf("missing-one", "missing-two")
        val remaining = AtomicReference<List<String>>()
        compose.setContent {
            MuseTheme {
                EditGroupChatDialog(
                    dialogKey = "fixture",
                    initialName = "Fixture",
                    assistants = members,
                    initialMemberIds = members.map { it.id } + missing,
                    onDismiss = {},
                    onConfirm = { _, ids, _, _, _, _, _ ->
                        remaining.set(ids)
                        true
                    },
                )
            }
        }
        fun missingLabel(id: String) = context.getString(R.string.groupchat_missing_member_id, id)
        compose.onNodeWithText(missingLabel(missing.last())).performScrollTo().performClick()
        compose.onNodeWithText(missingLabel(missing.first())).assertIsOn()
        compose.onNodeWithText(label(R.string.common_save)).performClick()
        compose.waitUntil(8_000) { remaining.get() != null }
        assertEquals(members.map { it.id } + missing.first(), remaining.get())
    }

    @Test
    fun editKeepsNewNameOnFailureAndClosesAfterRetry() {
        val memberIds = members.map { it.id }
        val id = runBlocking { repository.createChat("Before", memberIds) }
        try {
            var showing by mutableStateOf(true)
            compose.setContent {
                val vm: GroupChatViewModel = koinViewModel()
                MuseTheme {
                    if (showing) {
                        EditGroupChatDialog(
                            dialogKey = id,
                            initialName = "Before",
                            assistants = members,
                            initialMemberIds = memberIds,
                            initialHostId = memberIds.first(),
                            onDismiss = { showing = false },
                            onConfirm = { name, selected, mode, rounds, host, length, observers ->
                                vm.updateChat(id, name, selected, mode, rounds, host, length, observers)
                            },
                        )
                    }
                }
            }
            compose.onNode(hasSetTextAction()).performTextReplacement("After retry")
            assertTrue(ProcessWriteGate.begin())
            try {
                compose.onNodeWithText(label(R.string.common_save)).performClick()
                waitForText(label(R.string.common_save_failed))
                compose.onNode(hasSetTextAction() and hasText("After retry")).assertIsDisplayed()
                assertEquals("Before", runBlocking { repository.getChat(id)?.name })
            } finally {
                ProcessWriteGate.end()
            }
            compose.onNodeWithText(label(R.string.common_retry)).performClick()
            compose.waitUntil(8_000) {
                compose.onAllNodes(hasText(label(R.string.groupchat_edit_title))).fetchSemanticsNodes().isEmpty()
            }
            assertEquals("After retry", runBlocking { repository.getChat(id)?.name })
        } finally {
            runBlocking { repository.deleteChat(id) }
        }
    }

    @Test
    fun titleOpensMemberRolesAndMissingMembersAreRemovedOnlyWhenDeselected() {
        val assistantRepository = GlobalContext.get().get<AssistantRepository>()
        val observer = AssistantEntity(id = UUID.randomUUID().toString(), name = "Review observer")
        val missingId = UUID.randomUUID().toString()
        val memberIds = members.map { it.id } + observer.id + missingId
        val id = runBlocking { repository.createChat("Member review", memberIds, discussionMode = "host") }
        try {
            runBlocking {
                (members + observer).forEach { assistantRepository.upsert(it) }
                assertTrue(repository.updateChat(id, observerIds = listOf(observer.id, missingId)))
            }
            compose.setContent {
                MuseTheme { GroupChatDetailScreen(chatId = id, onBack = {}) }
            }
            val rosterLabel = context.getString(R.string.groupchat_members_title, 4)
            waitForText(rosterLabel)
            compose.onNodeWithText(rosterLabel).performClick()
            waitForText(label(R.string.groupchat_member_host))
            compose.onNodeWithText(label(R.string.groupchat_member_observer)).assertIsDisplayed()
            compose.onNodeWithText(label(R.string.groupchat_member_speaker)).assertIsDisplayed()
            val missing = label(R.string.groupchat_member_missing)
            compose.onNodeWithText(missing).assertIsDisplayed()

            compose.onNodeWithText(label(R.string.groupchat_edit_members)).performClick()
            val editTitle = label(R.string.groupchat_edit_title)
            waitForText(editTitle)
            compose.onNodeWithText(missing).assertIsOn()
            compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement("Renamed roster")
            compose.onNodeWithText(label(R.string.common_save)).performClick()
            compose.waitUntil(8_000) { compose.onAllNodes(hasText(editTitle)).fetchSemanticsNodes().isEmpty() }
            waitForText("Renamed roster")
            val renamed = runBlocking { requireNotNull(repository.getChat(id)) }
            assertEquals(memberIds, repository.parseMemberIds(renamed))
            assertEquals(listOf(observer.id, missingId), repository.parseObserverIds(renamed))

            compose.onNodeWithText(rosterLabel).performClick()
            compose.onNodeWithText(label(R.string.groupchat_edit_members)).performClick()
            waitForText(editTitle)
            compose.onNodeWithText(missing).performClick()
            compose.onNodeWithText(label(R.string.common_save)).performClick()
            waitForText(context.getString(R.string.groupchat_members_title, 3))
            val edited = runBlocking { requireNotNull(repository.getChat(id)) }
            assertEquals(memberIds - missingId, repository.parseMemberIds(edited))
            assertEquals(listOf(observer.id), repository.parseObserverIds(edited))
            assertEquals(memberIds.first(), edited.hostId)
        } finally {
            runBlocking {
                repository.deleteChat(id)
                (members + observer).forEach { assistantRepository.delete(it.id) }
            }
        }
    }

    @Test
    fun unarchiveShowsUndoOnlyAfterTheRowIsSaved() {
        val groupName = "Archive fixture ${UUID.randomUUID().toString().take(6)}"
        val id = runBlocking { repository.createChat(groupName, members.map { it.id }) }
        val releaseWrite = CompletableDeferred<Unit>()
        val attempts = AtomicInteger()
        try {
            assertEquals(GroupArchiveResult.CHANGED, runBlocking { repository.setArchived(id, true) })
            assertEquals(GroupArchiveResult.UNCHANGED, runBlocking { repository.setArchived(id, true) })
            compose.setContent {
                val vm: GroupChatViewModel = koinViewModel()
                val groupList by vm.archivedList.collectAsState()
                MuseTheme {
                    ArchivedGroupChatsScreen(
                        onDelete = vm::deleteChat,
                        list = groupList.copy(entries = groupList.entries.filter { it.id == id }),
                        onRetry = { vm.retryGroupList(archived = true) },
                        onBack = {},
                        onOpenChat = {},
                        onSetArchived = { chatId, archived ->
                            if (!archived) releaseWrite.await()
                            vm.setArchived(chatId, archived).also { attempts.incrementAndGet() }
                        },
                    )
                }
            }
            waitForText(groupName)
            val unarchive = compose.onNodeWithText(label(R.string.groupchat_unarchive))
            assertTrue(ProcessWriteGate.begin())
            try {
                unarchive.performClick()
                unarchive.assertIsNotEnabled()
                compose.onNodeWithText(label(R.string.action_undo)).assertDoesNotExist()
                releaseWrite.complete(Unit)
                compose.waitUntil(8_000) { attempts.get() == 1 }
                waitForText(context.getString(R.string.groupchat_unarchive_failed, groupName))
                compose.onNodeWithText(label(R.string.action_undo)).assertDoesNotExist()
                assertTrue(runBlocking { repository.getChat(id)?.isArchived == true })
            } finally {
                ProcessWriteGate.end()
            }

            compose.onNodeWithText(label(R.string.common_retry)).performClick()
            waitForText(label(R.string.action_undo))
            assertFalse(runBlocking { requireNotNull(repository.getChat(id)).isArchived })
            compose.onNodeWithText(label(R.string.action_undo)).performClick()
            waitForText(groupName)
            assertTrue(runBlocking { repository.getChat(id)?.isArchived == true })
        } finally {
            releaseWrite.complete(Unit)
            runBlocking { repository.deleteChat(id) }
        }
    }

    @Test
    fun archiveInTheConversationChangesTheMenuAndKeepsTheConversationOpen() {
        val name = "Conversation archive ${UUID.randomUUID().toString().take(6)}"
        val id = runBlocking { repository.createChat(name, members.map { it.id }) }
        try {
            compose.setContent { MuseTheme { GroupChatDetailScreen(chatId = id, onBack = {}) } }
            waitForText(name)
            val more = compose.onNodeWithContentDescription(label(R.string.chat_top_menu_cd))
            more.performClick()
            compose.onNodeWithText(label(R.string.groupchat_archive)).performClick()
            waitForText(context.getString(R.string.groupchat_archived, name))
            compose.onNodeWithText(label(R.string.action_undo)).assertIsDisplayed()
            assertTrue(runBlocking { requireNotNull(repository.getChat(id)).isArchived })

            more.performClick()
            waitForText(label(R.string.groupchat_unarchive))
            compose.onNodeWithText(label(R.string.groupchat_unarchive)).performClick()
            waitForText(context.getString(R.string.groupchat_unarchived, name))
            assertFalse(runBlocking { requireNotNull(repository.getChat(id)).isArchived })
            waitForText(name)
        } finally {
            runBlocking { repository.deleteChat(id) }
        }
    }

    private fun label(resource: Int) = context.getString(resource)

    private fun waitForText(text: String) {
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(text).assertIsDisplayed()
    }
}
