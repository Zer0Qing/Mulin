package io.zer0.muse.ui.chat

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ChatGenerationMemoryTargetTest {

    @Test
    fun `final memory notification uses generation assistant and space snapshots`() {
        val source = File("src/main/java/io/zer0/muse/ui/chat/ChatGenerationController.kt").readText()

        assertTrue(source.contains("generationAssistantId = state.assistant?.id"))
        val notifyTurn = source.substringAfter("deps.memoryTicker.notifyTurn(").substringBefore("}.onError")
        assertTrue(notifyTurn.contains("assistantId = snapshot.scope.assistantId"))
        assertTrue(notifyTurn.contains("spaceId = snapshot.scope.spaceId"))
        assertTrue(notifyTurn.contains("isAuthorized = snapshot.authorization::isCurrent"))
    }
}
