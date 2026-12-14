package io.zer0.muse.ui.assistant

import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantOpening
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.assistant.openingOwner
import io.zer0.muse.ui.chat.EmptyChatGuide
import io.zer0.muse.ui.theme.MuseTheme
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class AssistantOpeningDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val repository get() = GlobalContext.get().get<AssistantRepository>()

    @Test
    fun chatReflectsVisibilityAndDoesNotCarryAnOpeningAcrossAssistants() {
        val first = AssistantEntity(id = UUID.randomUUID().toString(), name = "Opening A")
        val second = AssistantEntity(id = UUID.randomUUID().toString(), name = "Opening B")
        val owner = first.openingOwner
        val initial = AssistantOpening()
        val shown = AssistantOpening("Opening fixture AVU")
        val hidden = shown.copy(visible = false)
        val selected = mutableStateOf(first)
        runBlocking {
            repository.upsert(first)
            repository.upsert(second)
        }
        try {
            compose.setContent { MuseTheme { EmptyChatGuide(assistant = selected.value) } }
            runBlocking {
                assertTrue(repository.saveOpening(owner, initial, shown, ProcessWriteGate.generation))
            }
            awaitOpening(shown.text, present = true)
            compose.runOnIdle { selected.value = second }
            awaitOpening(shown.text, present = false)
            compose.runOnIdle { selected.value = first }
            awaitOpening(shown.text, present = true)

            runBlocking {
                assertTrue(repository.saveOpening(owner, shown, hidden, ProcessWriteGate.generation))
                assertFalse(repository.saveOpening(owner, shown, initial, ProcessWriteGate.generation))
                assertEquals(hidden, repository.observeOpening(owner).first())
                assertEquals(initial, repository.observeOpening(second.openingOwner).first())
                repository.delete(first.id)
            }
            awaitOpening(shown.text, present = false)
            runBlocking {
                assertFalse(repository.saveOpening(owner, hidden, shown, ProcessWriteGate.generation))
                repository.upsert(first)
                assertEquals(initial, repository.observeOpening(owner).first())
                assertEquals(first.presetMessagesJson, repository.getById(first.id)?.presetMessagesJson)
            }
        } finally {
            runBlocking {
                repository.delete(first.id)
                repository.delete(second.id)
            }
        }
    }

    private fun awaitOpening(text: String, present: Boolean) {
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() == present }
    }
}
