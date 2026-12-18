package io.zer0.muse.ui.speech

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.common.Result
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(AndroidJUnit4::class)
class VoiceCloningDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun accountSwitchAndFailedDeletionKeepTheCorrectVoiceAndSavedSelection() {
        val settings = GlobalContext.get().get<SettingsRepository>()
        val original = runBlocking { settings.mediaConfigFlow.first() }
        val deletions = CopyOnWriteArrayList<Pair<String, String>>()
        val accountBRequested = java.util.concurrent.atomic.AtomicBoolean()
        val listRequests = CopyOnWriteArrayList<String>()
        lateinit var focus: androidx.compose.ui.focus.FocusManager
        val provider = object : VoiceCloningProvider {
            override val providerId = "fish"

            override suspend fun cloneVoice(apiKey: String, name: String, sample: VoiceCloneSample): Result<ClonedVoice> =
                error("Unexpected create request")

            override suspend fun listClonedVoices(apiKey: String): Result<List<ClonedVoice>> {
                listRequests += apiKey
                return Result.Success(when (apiKey) {
                    "account-a" -> listOf(ClonedVoice("same-id", "Voice from account A", 0L))
                    "account-b" -> {
                        accountBRequested.set(true)
                        listOf(ClonedVoice("same-id", "Voice from account B", 0L))
                    }
                    else -> emptyList()
                })
            }

            override suspend fun deleteVoice(apiKey: String, voiceId: String): Result<Unit> {
                deletions += apiKey to voiceId
                return if (deletions.size == 1) Result.Error("Fixture failure") else Result.Success(Unit)
            }
        }
        try {
            runBlocking { settings.saveMediaConfig(original.afterVoiceClone("fish", "same-id", "account-a")) }
            compose.setContent {
                MuseTheme {
                    focus = androidx.compose.ui.platform.LocalFocusManager.current
                    VoiceCloningPage(onBack = {}, voiceCloningService = VoiceCloningService(mapOf("fish" to provider)), settings = settings)
                }
            }
            val list = compose.onNode(hasScrollAction())
            list.performScrollToIndex(2)
            assertEquals(emptyList<String>(), listRequests.toList())
            compose.onNodeWithText(label(R.string.voice_clone_refresh)).performScrollTo().performClick()
            waitForText("Voice from account A")
            compose.onNodeWithText(label(R.string.voice_clone_current)).performScrollTo().assertIsDisplayed()
            compose.onNodeWithText(label(R.string.voice_cloning_title)).assertIsDisplayed()

            list.performScrollToIndex(0)
            val password = SemanticsMatcher.keyIsDefined(SemanticsProperties.Password)
            compose.onNode(password and hasSetTextAction()).performTextReplacement("account-b")
            compose.runOnIdle { focus.clearFocus(force = true) }
            compose.waitForIdle()
            assertEquals(listOf("account-a"), listRequests.toList())
            list.performScrollToIndex(2)
            compose.onNodeWithText(label(R.string.voice_clone_refresh)).performScrollTo().performClick()
            compose.waitUntil(10_000) { accountBRequested.get() }
            waitForText("Voice from account B")
            compose.onNodeWithText("Voice from account A").assertDoesNotExist()
            compose.onNodeWithText(label(R.string.voice_clone_current)).assertDoesNotExist()

            val delete = label(R.string.common_delete)
            compose.onNodeWithContentDescription(delete).performScrollTo().performClick()
            waitForText(compose.activity.getString(R.string.common_confirm_delete_message, "Voice from account B"))
            compose.onNodeWithText(delete).performClick()
            waitForText(label(R.string.voice_clone_delete_failed))
            compose.onNodeWithText(delete).performClick()
            waitForText(label(R.string.voice_cloning_list_empty))

            assertEquals(listOf("account-b" to "same-id", "account-b" to "same-id"), deletions.toList())
            val saved = runBlocking { settings.mediaConfigFlow.first() }
            assertEquals("same-id", saved.ttsVoice)
            assertEquals("account-a", saved.ttsApiKey)
        } finally {
            runBlocking { settings.saveMediaConfig(original) }
        }
    }

    private fun label(resource: Int): String = compose.activity.getString(resource)

    private fun waitForText(text: String) {
        compose.waitUntil(15_000) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }
    }
}
