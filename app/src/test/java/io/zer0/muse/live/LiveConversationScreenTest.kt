package io.zer0.muse.live

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "en-rUS-w393dp-h852dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LiveConversationScreenTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val assistant = AssistantEntity("default", "Xiaoling")
    private val setup = LiveCallSetup(
        providers = listOf(LiveCallChoice("provider", "OpenAI")),
        providerId = "provider",
    )

    @Test
    fun listeningMuteAndOutputKeepHangUpAvailable() {
        var state by mutableStateOf(LiveState(phase = LivePhase.LISTENING, route = LiveRoute.EARPIECE, routes = LiveRoute.entries.toSet()))
        var hangUps = 0
        compose.setContent {
            MuseTheme(darkTheme = false) {
                LiveConversationScreen(
                    assistant,
                    state,
                    "00:27",
                    setup,
                    LiveCallActions(
                        mute = { state = state.copy(muted = !state.muted) },
                        chooseRoute = { route -> state = state.copy(route = route) },
                        hangUp = { hangUps++ },
                    ),
                )
            }
        }
        compose.onNodeWithText("Listening").assertIsDisplayed()
        screenshot("01-listening-light")
        compose.onNodeWithText("Mute").performClick()
        compose.onNodeWithText("Microphone muted").assertIsDisplayed()
        compose.onNodeWithText("Audio output").performClick()
        compose.onNodeWithText("Speaker").performScrollTo().performClick()
        assertEquals(LiveRoute.SPEAKER, state.route)
        compose.onNodeWithText("Hang up").assertIsDisplayed().performClick()
        assertEquals(1, hangUps)
    }

    @Test
    fun captionsShowBothSpeakersAndPreserveInterruption() {
        var state by mutableStateOf(
            LiveState(
                phase = LivePhase.SPEAKING,
                userCaption = "Can you help me plan Saturday?",
                caption = "Start with the morning.",
                captions = listOf(LiveCaption("user", "Can you help me plan Saturday?", isUser = true, interrupted = false)),
            ),
        )
        var saved = ""
        compose.setContent {
            MuseTheme(darkTheme = true) {
                LiveConversationScreen(
                    AssistantEntity("custom", "Mira", avatarEmoji = "✦"),
                    state,
                    "01:42",
                    setup,
                    LiveCallActions(
                        interrupt = {
                            state = state.copy(
                                phase = LivePhase.LISTENING, caption = "",
                                captions = state.captions + LiveCaption("reply", "", isUser = false, interrupted = true),
                            )
                        },
                        saveUtterance = { saved = it },
                    ),
                )
            }
        }
        compose.onNodeWithText("Speaking").assertIsDisplayed()
        compose.onNodeWithText("Captions").performClick()
        compose.onNodeWithText("Start with the morning.").performScrollTo().assertIsDisplayed()
        screenshot("02-speaking-captions-dark")
        compose.onNodeWithText("Interrupt").performScrollTo().performClick()
        compose.onNodeWithText("Reply interrupted").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Can you help me plan Saturday?").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Save to inbox", ignoreCase = true).performScrollTo().performClick()
        assertEquals("Can you help me plan Saturday?", saved)
        screenshot("03-interrupted-captions-dark")
    }

    @Test
    @Config(qualifiers = "en-rUS-w300dp-h720dp-xxhdpi")
    fun deniedAndDisconnectedCallOfferActionsAtLargeFontOnNarrowScreen() {
        var state by mutableStateOf(LiveState())
        var preflight by mutableStateOf(setup.copy(microphoneDenied = true, microphoneNeedsSettings = true))
        var permissionSettings = 0
        var retryCount = 0
        var providerSettings = 0
        compose.setContent {
            val deviceDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(deviceDensity.density, 1.75f)) {
                MuseTheme(darkTheme = false) {
                    LiveConversationScreen(
                        assistant,
                        state,
                        null,
                        preflight,
                        LiveCallActions(
                            openAppSettings = { permissionSettings++ },
                            start = { retryCount++ },
                            openProviderSettings = { providerSettings++ },
                        ),
                    )
                }
            }
        }
        compose.onNodeWithText("Allow microphone access to make a call.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Open app permissions").assertIsDisplayed().performClick()
        assertEquals(1, permissionSettings)
        screenshot("04-microphone-denied-large")

        compose.runOnIdle {
            state = LiveState(phase = LivePhase.FAILED, failure = LiveFailure.CONNECTION)
            preflight = setup
        }
        compose.onNodeWithText("Live connection failed. Check your network and try again.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Retry").assertIsDisplayed().performClick()
        assertEquals(1, retryCount)
        screenshot("05-connection-failed-large")

        compose.runOnIdle { preflight = setup.copy(providerIssue = R.string.live_call_provider_disabled) }
        compose.onNodeWithText("Open provider settings").performScrollTo().performClick()
        assertEquals(1, providerSettings)

        compose.runOnIdle { state = LiveState(phase = LivePhase.LISTENING) }
        compose.onNodeWithText("Mute").assertIsDisplayed()
        compose.onNodeWithText("Audio output").assertIsDisplayed()
        compose.onNodeWithText("Hang up").assertIsDisplayed()
        screenshot("07-connected-large")
    }

    @Test
    fun reviewAndMinimizeRequireExplicitChecklistDecision() {
        val approval = LiveApproval("call", "id", LiveChecklist("Saturday plan", listOf("Book the museum")), "")
        var minimizeCount = 0
        var decision: Boolean? = null
        compose.setContent {
            MuseTheme(darkTheme = false) {
                LiveConversationScreen(
                    assistant,
                    LiveState(phase = LivePhase.LISTENING, approval = approval),
                    "02:06",
                    setup,
                    LiveCallActions(minimize = { minimizeCount++ }, approve = { _, accept -> decision = accept }),
                )
            }
        }
        compose.onNodeWithContentDescription("Minimize call").performClick()
        assertEquals(1, minimizeCount)
        assertEquals(null, decision)
        compose.onNodeWithText("Review checklist").performScrollTo().performClick()
        compose.onNodeWithText("1. Book the museum").performScrollTo().assertIsDisplayed()
        assertEquals(null, decision)
        screenshot("06-checklist-review-light")
        compose.onNodeWithText("Decline").performScrollTo().performClick()
        assertEquals(false, decision)
    }

    @Test
    fun refusedVoiceActionDoesNotCommitOnRelease() {
        var commits = 0
        compose.setContent {
            MuseTheme(darkTheme = false) {
                LiveConversationScreen(
                    assistant,
                    LiveState(phase = LivePhase.LISTENING, handsFree = false),
                    "00:07",
                    setup,
                    LiveCallActions(manualDown = { false }, manualUp = { commits++ }),
                )
            }
        }
        val control = compose.onNodeWithContentDescription("Hold to talk").performScrollTo()
        control.performSemanticsAction(SemanticsActions.OnClick) { assertFalse(it()) }
        control.performTouchInput {
            down(center)
            advanceEventTime(300)
            up()
        }
        assertEquals(0, commits)
    }

    @Test
    fun releasingAndDraggingAwayUseDifferentManualRecordingActions() {
        var recording by mutableStateOf(false)
        val events = mutableListOf<String>()
        compose.setContent {
            MuseTheme(darkTheme = false) {
                LiveConversationScreen(
                    assistant,
                    LiveState(phase = LivePhase.LISTENING, handsFree = false, recording = recording),
                    "00:07",
                    setup,
                    LiveCallActions(
                        manualDown = {
                            recording = true
                            events.add("hold")
                        },
                        manualUp = {
                            if (recording) events.add("send")
                            recording = false
                        },
                        manualCancel = {
                            if (recording) events.add("cancel")
                            recording = false
                        },
                    ),
                )
            }
        }
        val hold = compose.onNodeWithContentDescription("Hold to talk").performScrollTo()
        hold.performTouchInput {
            down(center)
            advanceEventTime(300)
            up()
        }
        hold.performTouchInput {
            down(center)
            moveTo(Offset(center.x, -height.toFloat() * 2))
            up()
        }
        assertEquals(listOf("hold", "send", "hold", "cancel"), events)
    }

    @Test
    fun screenSharingStartsAndStopsThroughExplicitActions() {
        var share by mutableStateOf<LiveShareState?>(null)
        var shareMode: LiveShareMode? = null
        var stops = 0
        compose.setContent {
            MuseTheme {
                LiveConversationScreen(
                    assistant,
                    LiveState(phase = LivePhase.LISTENING),
                    "00:20",
                    setup,
                    LiveCallActions(
                        share = { shareMode = it },
                        stopSharing = {
                            stops++
                            share = null
                        },
                    ),
                    share = share,
                )
            }
        }
        compose.onNodeWithText("Call options").performClick()
        assertEquals(null, shareMode)
        compose.onNodeWithText("Show current screen").performScrollTo().performClick()
        assertEquals(LiveShareMode.ONCE, shareMode)
        compose.runOnIdle { share = LiveShareState("call", LiveShareMode.CONTINUOUS, ready = true, active = true) }
        compose.onNodeWithText("Stop sharing").performScrollTo().performClick()
        assertEquals(1, stops)
    }

    @Test
    fun selectingMaterialRequiresSeparatelyStartingTheCall() {
        var callSetup by mutableStateOf(setup.copy(materials = listOf(LiveCallChoice("note", "Saturday notes"))))
        var starts = 0
        compose.setContent {
            MuseTheme {
                LiveConversationScreen(
                    assistant,
                    LiveState(),
                    null,
                    callSetup,
                    LiveCallActions(
                        chooseMaterial = { callSetup = callSetup.copy(materialId = it) },
                        start = { starts++ },
                    ),
                )
            }
        }
        compose.onNodeWithText("Choose material").performScrollTo().performClick()
        compose.onNodeWithText("Saturday notes").performScrollTo().performClick()
        compose.onNodeWithText("Remove material").performScrollTo().assertIsDisplayed()
        assertEquals(0, starts)
        compose.onNodeWithText("Start call").assertIsDisplayed().performClick()
        assertEquals(1, starts)
    }

    private fun screenshot(name: String) {
        val dir = System.getenv("MUSE_LIVE_SCREENSHOTS")?.let(::File) ?: return
        assertTrue(dir.isDirectory || dir.mkdirs())
        val activity = compose.activity
        val image = compose.runOnIdle {
            val content = activity.findViewById<View>(android.R.id.content)
            Bitmap.createBitmap(content.width, content.height, Bitmap.Config.ARGB_8888).also {
                content.draw(Canvas(it))
            }
        }
        File(dir, "$name.png").outputStream().use { assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }
}
