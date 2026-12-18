package io.zer0.muse.schedule

import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.zer0.muse.data.groupchat.GroupChatRepository
import io.zer0.muse.data.groupchat.GroupParticipation
import io.zer0.muse.data.groupchat.GroupParticipationStore

internal fun GroupChatRepository.stubDefaultParticipation(chatId: String) {
    val store = mockk<GroupParticipationStore>()
    every { store.read(match { it.id == chatId }) } returns GroupParticipation()
    every { participation } returns store
}

internal fun GroupChatRepository.stubNoPublicQuoteSources(chatId: String) {
    coEvery { getReplySources(chatId, emptyList(), hydrateImages = false) } returns emptyList()
}
