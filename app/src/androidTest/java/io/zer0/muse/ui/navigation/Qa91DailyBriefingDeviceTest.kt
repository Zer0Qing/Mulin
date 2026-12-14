package io.zer0.muse.ui.navigation

import android.content.Context
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.ai.core.MessageRole
import io.zer0.muse.R
import io.zer0.muse.data.DailyBriefingRecord
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.museSettingsDataStore
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.qa91.captureQa91
import io.zer0.muse.ui.chat.ChatViewModel
import io.zer0.muse.ui.chat.effectiveChatSessionId
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.time.LocalDate
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class Qa91DailyBriefingDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun noImageBriefingOpensOriginalAssistantAndReusesItsConversation() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val koin = GlobalContext.get()
        val store = context.museSettingsDataStore
        val settings = koin.get<SettingsRepository>()
        val assistants = koin.get<AssistantRepository>()
        val sessions = koin.get<SessionRepository>()
        val database = koin.get<MuseDb>()
        val viewModel = koin.get<ChatViewModel>()
        val previousSession = effectiveChatSessionId(viewModel.snapshot)
        val previousSettings = runBlocking { store.data.first() }
        val assistant = AssistantEntity(id = UUID.randomUUID().toString(), name = "Synthetic briefing assistant", memoryEnabled = false)
        val date = LocalDate.now().toString()
        val entry = DailyBriefingRecord(
            date = date,
            slotKey = "$date#2359",
            text = "The synthetic notebook contains three unfinished items.",
            assistantId = assistant.id,
            assistantName = assistant.name,
        )
        val sessionId = entry.continuationId(assistant.id)
        val mounted = mutableStateOf(true)
        var controller: NavHostController? = null
        try {
            runBlocking {
                assistants.upsert(assistant)
                assertTrue(settings.finishDailyBriefing(requireNotNull(entry.slotKey), entry))
            }
            compose.setContent {
                if (mounted.value) {
                    MuseTheme {
                        val nav = rememberNavController()
                        SideEffect { controller = nav }
                        NavHost(navController = nav, startDestination = DailyBriefingRoute) {
                            chatNavGraph(nav, viewModel)
                        }
                    }
                }
            }
            val briefingText = compose.onNodeWithText(entry.text, substring = true, useUnmergedTree = true)
            compose.waitUntil(TIMEOUT) { briefingText.isDisplayed() }
            compose.onNodeWithText(context.getString(R.string.daily_briefing_title), useUnmergedTree = true).assertIsDisplayed()
            compose.onNodeWithContentDescription(context.getString(R.string.ux91_daily_view_image)).assertDoesNotExist()
            captureQa91("daily-no-image")

            val continueLabel = context.getString(R.string.daily_briefing_continue)
            val continueButton = compose.onNode(hasClickAction() and hasText(continueLabel))
            repeat(2) { pass ->
                briefingText.performTouchInput { longClick() }
                compose.waitUntil(TIMEOUT) { continueButton.isDisplayed() }
                continueButton.performScrollTo().assertIsDisplayed().performClick()
                compose.waitUntil(TIMEOUT) {
                    compose.runOnIdle { controller?.currentDestination?.hasRoute<ChatDetailRoute>() == true }
                }
                compose.waitUntil(TIMEOUT) {
                    effectiveChatSessionId(viewModel.snapshot) == sessionId &&
                        !viewModel.snapshot.isSwitchingSession && briefingText.isDisplayed()
                }
                val rows = runBlocking { sessions.getRecentMessages(sessionId, 20) }
                assertEquals(listOf(entry.text), rows.filter { it.role == MessageRole.ASSISTANT }.map { it.content })
                assertTrue(rows.none { it.role == MessageRole.USER })
                assertEquals(assistant.id, runBlocking { sessions.getSessionById(sessionId) }?.assistantId)
                if (pass == 0) {
                    captureQa91("daily-original-assistant-chat")
                    compose.runOnIdle { assertTrue(checkNotNull(controller).popBackStack()) }
                    compose.waitUntil(TIMEOUT) { briefingText.isDisplayed() }
                }
            }
        } finally {
            compose.runOnIdle {
                mounted.value = false
                previousSession?.let(viewModel::switchSession)
            }
            compose.waitForIdle()
            runBlocking {
                database.messageDao().deleteBySession(sessionId)
                database.sessionDao().deleteById(sessionId)
                assistants.delete(assistant.id)
                store.edit { current ->
                    current.restore(previousSettings, stringSetPreferencesKey("daily_briefing_entries"))
                    current.restore(previousSettings, stringSetPreferencesKey("daily_summary_completed_slots"))
                    current.restore(previousSettings, stringPreferencesKey("daily_summary_date"))
                    current.restore(previousSettings, stringPreferencesKey("daily_summary_text"))
                    current.remove(stringPreferencesKey("daily_briefing_conversation_$sessionId"))
                }
            }
        }
    }

    private fun <T> MutablePreferences.restore(previous: Preferences, key: Preferences.Key<T>) {
        val value = previous[key]
        if (value == null) remove(key) else this[key] = value
    }

    private companion object {
        const val TIMEOUT = 15_000L
    }
}
