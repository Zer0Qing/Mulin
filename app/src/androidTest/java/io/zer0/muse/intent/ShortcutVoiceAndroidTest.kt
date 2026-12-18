package io.zer0.muse.intent

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.speech.RecognizerIntent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import io.zer0.muse.MainActivity
import io.zer0.muse.asr.AsrConfig
import io.zer0.muse.asr.AsrProviderType
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.ui.chat.ChatViewModel
import io.zer0.muse.ui.speech.SpeechInput
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class ShortcutVoiceAndroidTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val db by lazy { MuseDb.get(context) }
    private val settings by lazy { GlobalContext.get().get<SettingsRepository>() }
    private val viewModel by lazy { GlobalContext.get().get<ChatViewModel>() }

    @Test
    fun widgetVoiceOpensTheFallbackChatBeforeRecognitionAndKeepsThePreviousDraft() = withFixture { fixture ->
        val spoken = "Voice shortcut result ${fixture.marker}"
        val observed = AtomicReference<String>()
        recognize(spoken, beforeResult = {
            observed.set(viewModel.state.value.currentSessionId)
        }) {
            launch(
                fixture.marker,
                Intent().apply {
                    putExtra(ShareIntentHandler.EXTRA_WIDGET_ACTION, ShareIntentHandler.WIDGET_ACTION_VOICE_INPUT)
                    putExtra(ShareIntentHandler.EXTRA_WIDGET_ASSISTANT_ID, fixture.disabledAssistant)
                },
            )
            await("Voice transcript did not reach the chat composer") {
                viewModel.state.value.currentSessionId == fixture.emptySession && viewModel.state.value.input == spoken
            }
            assertEquals(fixture.emptySession, observed.get())
            assertEquals(fixture.enabledAssistant, viewModel.state.value.currentAssistant?.id)
            assertEquals(fixture.existingDraft, runBlocking { db.sessionDao().getById(fixture.previousSession)?.inputDraft })
            await("The recognized text was not visible in the input field") {
                instrumentation.uiAutomation.rootInActiveWindow?.let { hasEditableText(it, spoken) } == true
            }
        }
    }

    private fun hasEditableText(node: AccessibilityNodeInfo, text: String): Boolean {
        if ((node.isEditable || node.className == "android.widget.EditText") && node.text?.toString() == text) return true
        return (0 until node.childCount).any { index -> node.getChild(index)?.let { hasEditableText(it, text) } == true }
    }

    @Test
    fun recognitionReturningAfterSwitchCannotOverwriteAnotherChatDraft() = withFixture { fixture ->
        val observed = AtomicReference<String>()
        recognize("Late shortcut result ${fixture.marker}", beforeResult = {
            observed.set(viewModel.state.value.currentSessionId)
            viewModel.switchSession(fixture.previousSession)
        }) {
            launch(fixture.marker, Intent(ShareIntentHandler.ACTION_VOICE_INPUT))
            await("The recognition callback never reached the session switch") {
                observed.get() == fixture.emptySession && viewModel.state.value.currentSessionId == fixture.previousSession &&
                    !viewModel.state.value.isSwitchingSession
            }
            assertEquals(fixture.existingDraft, viewModel.state.value.input)
            assertEquals("", runBlocking { db.sessionDao().getById(fixture.emptySession)?.inputDraft })
        }
    }

    private fun recognize(spoken: String, beforeResult: () -> Unit, test: () -> Unit) {
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                if (intent.action != RecognizerIntent.ACTION_RECOGNIZE_SPEECH) return null
                beforeResult()
                return Instrumentation.ActivityResult(
                    Activity.RESULT_OK,
                    Intent().apply {
                        putStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS, arrayListOf(spoken))
                    },
                )
            }
        }
        instrumentation.addMonitor(monitor)
        try {
            test()
        } finally {
            instrumentation.removeMonitor(monitor)
        }
    }

    private fun launch(marker: String, intent: Intent) {
        context.startActivity(
            intent.setClass(context, MainActivity::class.java)
                .putExtra(EXTRA_FIXTURE, marker).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    private fun withFixture(test: (VoiceFixture) -> Unit) {
        assumeTrue(
            "Run on an isolated device with shortcutVoiceFixture=true",
            InstrumentationRegistry.getArguments().getString("shortcutVoiceFixture") == "true",
        )
        assumeTrue("A system speech recognition activity is required", SpeechInput.isAvailable(context))
        assumeTrue("Complete onboarding before launching a voice shortcut", runBlocking { settings.onboardingShownFlow.first() })
        val oldAssistant = runBlocking { settings.defaultAssistantIdFlow.first() }
        val oldAsr = runBlocking { settings.asrConfigFlow.first() }
        val oldViewed = runBlocking { settings.getViewedSessionId() }
        val marker = UUID.randomUUID().toString()
        val fixture = VoiceFixture(marker, "$marker-enabled", "$marker-disabled", "$marker-empty", "$marker-previous")
        try {
            runBlocking {
                db.assistantDao().upsert(AssistantEntity(fixture.enabledAssistant, "Shortcut fixture"))
                db.assistantDao().upsert(AssistantEntity(fixture.disabledAssistant, "Disabled fixture", enabled = false))
                val dao = db.sessionDao()
                dao.insert(SessionEntity(fixture.emptySession, "Shortcut chat", 1, 1, assistantId = fixture.enabledAssistant))
                dao.insert(
                    SessionEntity(
                        fixture.previousSession,
                        "Existing draft",
                        2,
                        2,
                        inputDraft = fixture.existingDraft,
                        assistantId = fixture.enabledAssistant,
                    ),
                )
                settings.saveDefaultAssistantId(fixture.enabledAssistant)
                settings.saveAsrConfig(AsrConfig(provider = AsrProviderType.SYSTEM))
                settings.saveViewedSessionId(fixture.previousSession)
            }
            assertEquals(fixture.previousSession, runBlocking { settings.getViewedSessionId() })
            assertEquals(fixture.enabledAssistant, runBlocking { settings.defaultAssistantIdFlow.first() })
            assertEquals(AsrProviderType.SYSTEM, runBlocking { settings.asrConfigFlow.first().provider })
            test(fixture)
        } finally {
            instrumentation.runOnMainSync {
                val monitor = ActivityLifecycleMonitorRegistry.getInstance()
                val stages = listOf(Stage.RESUMED, Stage.PAUSED, Stage.STOPPED)
                stages.flatMap { monitor.getActivitiesInStage(it) }.filterIsInstance<MainActivity>()
                    .filter { it.intent.getStringExtra(EXTRA_FIXTURE) == marker }.forEach(Activity::finish)
            }
            instrumentation.waitForIdleSync()
            runBlocking {
                settings.saveAsrConfig(oldAsr)
                settings.saveDefaultAssistantId(oldAssistant)
                settings.saveViewedSessionId(oldViewed)
                val dao = db.sessionDao()
                listOf(fixture.enabledAssistant, fixture.disabledAssistant).forEach { assistantId ->
                    dao.listIdsByAssistant(assistantId).forEach { dao.deleteById(it) }
                    db.assistantDao().deleteById(assistantId)
                }
            }
        }
    }

    private fun await(message: String, check: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 12_000
        while (!check() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(50)
        assertTrue(message, check())
    }

    private data class VoiceFixture(
        val marker: String,
        val enabledAssistant: String,
        val disabledAssistant: String,
        val emptySession: String,
        val previousSession: String,
        val existingDraft: String = "Keep this draft",
    )

    private companion object {
        const val EXTRA_FIXTURE = "io.zer0.muse.test.VOICE_FIXTURE"
    }
}
