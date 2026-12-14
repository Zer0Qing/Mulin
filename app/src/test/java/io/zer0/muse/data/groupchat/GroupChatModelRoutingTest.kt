package io.zer0.muse.data.groupchat

import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.muse.data.assistant.AssistantEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GroupChatModelRoutingTest {
    private val shared = "shared/model"
    private val first = provider("one", shared, "one-only")
    private val second = provider("two", shared, "two-only")
    private val assistant = AssistantEntity(id = "test", name = "Tester")

    @Test
    fun sameModelIdIsResolvedWithinTheExplicitOrActiveProvider() {
        val providers = listOf(first, second)
        assertEquals(second.id, resolveGroupChatModel(assistant, providers, second.id, shared)?.provider?.id)
        val bound = assistant.copy(providerId = first.id, modelId = shared)
        assertEquals(first.id, resolveGroupChatModel(bound, providers, second.id, shared)?.provider?.id)
    }

    @Test
    fun explicitModelHasNoCrossProviderFallbackWhenRemovedOrDisabled() {
        val bound = assistant.copy(providerId = first.id, modelId = shared)
        assertNull(resolveGroupChatModel(bound, listOf(second), second.id, shared))
        assertNull(resolveGroupChatModel(bound, listOf(first.copy(enabled = false), second), second.id, shared))
        val firstWithoutShared = first.copy(models = first.models.filterNot { it.id == shared })
        assertNull(resolveGroupChatModel(bound, listOf(firstWithoutShared, second), second.id, shared))
    }

    @Test
    fun legacyModelAndProviderOnlyBindingsRemainUsable() {
        val providers = listOf(first, second)
        val modelOnly = assistant.copy(modelId = "one-only")
        val providerOnly = assistant.copy(providerId = second.id)
        assertEquals(first.id, resolveGroupChatModel(modelOnly, providers, second.id, shared)?.provider?.id)
        assertEquals(second.id, resolveGroupChatModel(assistant.copy(modelId = shared), providers, second.id, null)?.provider?.id)
        assertEquals(shared, resolveGroupChatModel(providerOnly, providers, first.id, "one-only")?.model?.id)
    }

    @Test
    fun groupUsesATextChatModelAndPrefersTheActiveProvidersOwnDefault() {
        val imageModel = Model(id = "image", providerId = first.id, outputModalities = setOf("image"))
        val active = first.copy(models = listOf(imageModel) + first.models)
        val providers = listOf(second, active)
        assertEquals(shared, resolveGroupChatModel(null, providers, active.id, "two-only")?.model?.id)
        assertEquals(active.id, resolveGroupChatModel(null, providers, active.id, "image")?.provider?.id)
        assertNull(resolveGroupChatModel(assistant.copy(providerId = active.id, modelId = "image"), providers, active.id, shared))
    }

    @Test
    fun deletedDefaultIsUnavailableForTheMemberAndGlobalPicker() {
        for (member in listOf(null, assistant)) {
            assertNull(resolveGroupChatModel(member, listOf(second), first.id, shared, strictDefault = true))
            assertEquals(second.id, resolveGroupChatModel(member, listOf(second), first.id, shared)?.provider?.id)
        }
    }

    @Test
    fun mentionsResolveDuplicatesSpacesAndNamePrefixesToTheSelectedId() {
        val members = listOf("Alex", "Alex Chen", "Alex Chen", "Alex Chen Smith", "Jo A").mapIndexed { i, name ->
            AssistantEntity("member-$i", name)
        }
        for (member in members) {
            val mention = groupMention(member, members)
            assertEquals(setOf(member.id), mentionedGroupMembers("Hello $mention !", members.reversed()))
        }
        assertEquals(5, members.map { groupMemberLabel(it, members) }.distinct().size)
        assertEquals(setOf("member-3", "member-4"), mentionedGroupMembers("@Alex Chen Smith，@Jo A?", members))
        assertEquals(emptySet<String>(), mentionedGroupMembers("@Alexandra", members))
    }

    private fun provider(id: String, vararg modelIds: String) = ProviderConfig(id, id, models = modelIds.map { Model(it, providerId = id) })
}
