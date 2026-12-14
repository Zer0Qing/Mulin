package io.zer0.muse.ui.agentbot

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import io.zer0.muse.ui.common.SsrfGuard
import io.zer0.muse.data.agentbot.AgentTurnIdentity
import io.zer0.muse.data.agentbot.BotActionWebsite
import io.zer0.muse.data.session.SessionDao
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import org.koin.core.context.GlobalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.BotActionAnswer
import io.zer0.muse.data.agentbot.BotActionField
import io.zer0.muse.data.agentbot.BotActionKind
import io.zer0.muse.data.agentbot.BotActionRequest
import io.zer0.muse.data.agentbot.BotActionSpec
import io.zer0.muse.data.agentbot.botActionReceipt
import io.zer0.muse.ui.theme.MuseTheme
import io.zer0.muse.util.RuntimeLocaleProvider
import io.zer0.muse.util.withAppLanguage
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BotUserActionDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val chineseContext = context.withAppLanguage("zh")

    @Test
    fun slashDemoOpensOnTheBotScreenAndStaysOnDevice() = withBot(DEMO_ARGUMENTS) { bot ->
        send(bot, "/表单示例")
        assertEquals(BotActionKind.DEMO, pending(bot).kind)
        openSheet()
        node(fieldTag(BotActionField.NICKNAME)).assertIsDisplayed()
        node(fieldTag(BotActionField.EMAIL)).assertIsDisplayed()
        assertRevealIsReadOnly()
        enter(BotActionField.NICKNAME, DEMO_NAME)
        enter(BotActionField.EMAIL, DEMO_EMAIL)
        node(SUBMIT).performClick()
        waitForDismissal(bot)
        assertTrue(bot.rounds.isEmpty())
        assertTrue(bot.messages().none { DEMO_NAME in it.content || DEMO_EMAIL in it.content })
    }

    @Test
    fun formBackAndValidationDoNotSendAndCancelDropsTheDraft() = withBot(FORM_ARGUMENTS) { bot ->
        send(bot, "请发一张城市表单")
        val request = pending(bot)
        assertEquals(bot.sessionId, request.sessionId)
        assertEquals(BotUserActionDeviceFixture.BOT_ID, request.botId)
        compose.onNodeWithText("需要操作", useUnmergedTree = true).assertIsDisplayed()
        openSheet()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        waitForTagToDisappear(SHEET)
        node(CARD).assertIsDisplayed()
        assertEquals(request, bot.viewModel.botActionGate.pending.value)
        assertTrue(bot.receipts.isEmpty())

        openSheet()
        node(SUBMIT).performClick()
        assertSheetError()
        assertEquals(request, bot.viewModel.botActionGate.pending.value)
        assertTrue(bot.receipts.isEmpty())
        enter(BotActionField.CITY, CANCELLED_CITY)
        assertTrue(bot.messages().none { CANCELLED_CITY in it.content })
        node(CANCEL).performClick()
        waitForDismissal(bot)
        assertStatusOnly(receipt(bot), request, completed = false)
        assertTrue(bot.messages().none { CANCELLED_CITY in it.content })
        assertTrue(bot.rounds.flatten().none { CANCELLED_CITY in it.content })
        assertRejected(bot, request)
    }

    @Test
    fun formSendsTheSelectedFieldsOnlyAfterExplicitSubmitAndIgnoresARepeatedCall() =
        withBot(FORM_ARGUMENTS, repeatRequest = true) { bot ->
            send(bot, "请让我确认城市和备注")
            val request = pending(bot)
            assertEquals(
                listOf(BotActionSpec(BotActionField.CITY, true), BotActionSpec(BotActionField.NOTE, false)),
                request.fields,
            )
            openSheet()
            node(fieldTag(BotActionField.NICKNAME)).assertDoesNotExist()
            node(fieldTag(BotActionField.EMAIL)).assertDoesNotExist()
            val recipient = hasText("助手", substring = true)
            val sharing = hasText("发送", substring = true) or hasText("发给", substring = true) or
                hasText("提交", substring = true)
            assertTrue(compose.onAllNodes(hasAnyAncestor(hasTestTag(SHEET)) and recipient and sharing)
                .fetchSemanticsNodes().isNotEmpty())
            enter(BotActionField.CITY, SYNTHETIC_CITY)
            enter(BotActionField.NOTE, SYNTHETIC_PRIVATE_NOTE)
            node(SUBMIT).performClick()
            assertSheetError()
            assertEquals(request, bot.viewModel.botActionGate.pending.value)
            assertTrue(bot.receipts.isEmpty())
            assertTrue(bot.messages().none { SYNTHETIC_CITY in it.content || SYNTHETIC_PRIVATE_NOTE in it.content })

            enter(BotActionField.NOTE, "")
            node(SUBMIT).performClick()
            val receipt = receipt(bot)
            assertEquals(
                mapOf("city" to SYNTHETIC_CITY),
                receipt.getValue("values").jsonObject.mapValues { (_, value) -> value.jsonPrimitive.content },
            )
            waitForDismissal(bot)
            assertTrue(bot.rounds.flatten().none { SYNTHETIC_PRIVATE_NOTE in it.content })
            assertRejected(bot, request)
        }

    @Test
    fun demoToolReceiptCarriesStatusWithoutAnyInput() = withBot(DEMO_ARGUMENTS) { bot ->
        send(bot, "请展示本机表单")
        val request = pending(bot)
        assertEquals(BotActionKind.DEMO, request.kind)
        openSheet()
        enter(BotActionField.NICKNAME, DEMO_NAME)
        enter(BotActionField.EMAIL, DEMO_EMAIL)
        node(SUBMIT).performClick()
        waitForDismissal(bot)
        assertStatusOnly(receipt(bot), request, completed = true)
        assertTrue(bot.rounds.flatten().none { DEMO_NAME in it.content || DEMO_EMAIL in it.content })
        assertTrue(bot.messages().none { DEMO_NAME in it.content || DEMO_EMAIL in it.content })
    }

    @Test
    fun foregroundWebsiteTurnRequiresAVisitAndManualConfirmationAndSendsNoFields() =
        withBot("""{"kind":"website"}""") { bot ->
            // The browser registry uses the application database. Mirror only this ephemeral session ID.
            val sessions = GlobalContext.get().get<SessionDao>()
            val row = SessionEntity(
                id = bot.sessionId, title = "Website handoff fixture", createdAt = 1L, updatedAt = 1L,
                assistantId = BotUserActionDeviceFixture.BOT_ID, isAgentSession = true,
            )
            runBlocking {
                check(sessions.getById(row.id) == null)
                sessions.insert(row)
            }
            SsrfGuard.resetForTest()
            try {
                send(bot, "请登录${WEBSITE}，接下来让我自己操作")
                val request = pending(bot)
                assertEquals(BotActionKind.WEBSITE, request.kind)
                assertEquals(WEBSITE, request.website)
                assertNull(SsrfGuard.cachedVerdictOrNull(WEBSITE))
                compose.runOnIdle {
                    assertFalse(bot.viewModel.answerBotAction(request.id, BotActionAnswer(true)))
                }
                runBlocking {
                    withContext(Dispatchers.Main) {
                        assertTrue(bot.viewModel.beginBotActionWebsiteVisit(request.id))
                    }
                }
                compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
                compose.runOnIdle {
                    assertFalse(bot.viewModel.answerBotAction(request.id, BotActionAnswer(true)))
                }
                compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
                compose.runOnIdle {
                    assertTrue(bot.receipts.isEmpty())
                    assertTrue(bot.viewModel.answerBotAction(request.id, BotActionAnswer(true)))
                    assertFalse(bot.viewModel.answerBotAction(request.id, BotActionAnswer(true)))
                }
                waitForDismissal(bot)
                assertStatusOnly(receipt(bot), request, completed = true)
                assertEquals(2, bot.rounds.size)
            } finally {
                SsrfGuard.resetForTest()
                runBlocking { if (sessions.getById(row.id) == row) sessions.deleteSessionRow(row.id) }
            }
        }

    @Test
    fun websiteHandoffWaitsForOpenAndStillRequiresASeparateConfirmation() {
        val sessions = GlobalContext.get().get<SessionRepository>()
        val sessionId = runBlocking { sessions.createAgentSession("default") }
        SsrfGuard.resetForTest()
        SsrfGuard.setResolverForTest { name ->
            check(name == WEBSITE_HOST)
            arrayOf(java.net.InetAddress.getByAddress(byteArrayOf(8, 8, 4, 4)))
        }
        try {
            val identity = AgentTurnIdentity("default", sessionId, "fixture-question", 1L)
            val request = requireNotNull(runBlocking {
                BotActionWebsite.current(identity, "action85-website", WEBSITE, loginOnly = false)
            })
            assertFalse(runBlocking { BotActionWebsite.stillCurrent(request.copy()) })
            exerciseHandoff(request)
        } finally {
            SsrfGuard.resetForTest()
            runBlocking { sessions.deleteSession(sessionId) }
        }
    }

    private fun exerciseHandoff(request: BotActionRequest) {
        val opened = mutableListOf<String>()
        var resolved: BotActionAnswer? = null
        compose.setContent {
            ActionContent(language = "zh") {
                val localized = LocalContext.current
                val blockLaunch = remember(localized) { RecordingWebsiteContext(localized) { opened.add(it) } }
                val uriHandler = remember {
                    object : UriHandler {
                        override fun openUri(uri: String) {
                            opened.add(uri)
                        }
                    }
                }
                var pending by remember { mutableStateOf(true) }
                CompositionLocalProvider(LocalContext provides blockLaunch, LocalUriHandler provides uriHandler) {
                    if (pending) {
                        BotUserActionCard(request, onAnswer = { id, answer ->
                            assertEquals(request.id, id)
                            resolved = answer
                            pending = false
                            true
                        })
                    }
                }
            }
        }
        openSheet()
        val panel = hasAnyAncestor(hasTestTag(SHEET))
        compose.onNode(panel and hasText(WEBSITE_HOST, substring = true), useUnmergedTree = true).assertIsDisplayed()
        assertTrue(compose.onAllNodes(panel and hasSetTextAction(), useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        if (InstrumentationRegistry.getArguments().getString("botActionScreenshots") == "yes") screenshot(SHEET, "website")
        compose.runOnIdle {
            assertTrue(opened.isEmpty())
            assertNull(resolved)
        }
        node(OPEN_SITE).performClick()
        compose.waitUntil(TIMEOUT) { opened.isNotEmpty() }
        compose.runOnIdle {
            assertEquals(listOf(WEBSITE), opened)
            assertNull(resolved)
        }
        node(SHEET).assertIsDisplayed()
        compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.waitForIdle()
        node(SUBMIT).performClick()
        waitForTagToDisappear(CARD)
        compose.runOnIdle {
            assertEquals(BotActionAnswer(completed = true), resolved)
            assertEquals(listOf(WEBSITE), opened)
            assertStatusOnly(json(botActionReceipt(request, requireNotNull(resolved))), request, completed = true)
        }
    }

    @Test
    fun stoppedAndSwitchedBotTurnsInvalidateOldActionIds() = withBot(FORM_ARGUMENTS) { bot ->
        val otherSession = bot.createSession()
        send(bot, "请发一张可以停止的表单")
        val stopped = pending(bot)
        openSheet()
        enter(BotActionField.CITY, CANCELLED_CITY)
        // A back press with an active editor can close only the IME. Exercise the sheet's own close action.
        compose.onNodeWithContentDescription(chineseContext.getString(R.string.bot_action_collapse)).performClick()
        waitForTagToDisappear(SHEET)
        compose.onNodeWithContentDescription(chineseContext.getString(R.string.action_more)).performClick()
        compose.onNodeWithText(chineseContext.getString(R.string.bot98_think_stop_reply)).performClick()
        waitForDismissal(bot)
        assertRejected(bot, stopped)
        assertTrue(bot.receipts.isEmpty())

        send(bot, "请发一张属于当前会话的表单")
        val switched = pending(bot)
        assertNotEquals(stopped.id, switched.id)
        openSheet()
        compose.runOnIdle { bot.viewModel.bind(BotUserActionDeviceFixture.BOT_ID, otherSession) }
        compose.waitUntil(TIMEOUT) { bot.viewModel.boundSessionId.value == otherSession }
        waitForDismissal(bot)
        assertRejected(bot, switched)
        assertTrue(bot.messages(otherSession).isEmpty())

        compose.runOnIdle { bot.viewModel.bind(BotUserActionDeviceFixture.BOT_ID, bot.sessionId) }
        compose.waitUntil(TIMEOUT) { bot.viewModel.boundSessionId.value == bot.sessionId }
        node(CARD).assertDoesNotExist()
        node(SHEET).assertDoesNotExist()
        assertTrue(bot.messages().none { CANCELLED_CITY in it.content })
        assertTrue(bot.rounds.flatten().none { CANCELLED_CITY in it.content })
    }

    @Test
    fun screenshotsCaptureOnlySyntheticChineseCardAndPanels() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("botActionScreenshots") == "yes")
        val form = BotActionRequest(
            id = "action85-form", botId = "fixture-bot", sessionId = "fixture-session",
            questionId = "fixture-question", kind = BotActionKind.FORM,
            fields = listOf(BotActionSpec(BotActionField.NICKNAME, true), BotActionSpec(BotActionField.EMAIL, false)),
        )
        var request by mutableStateOf(form)
        compose.setContent {
            ActionContent(language = "zh") {
                key(request.id) { BotUserActionCard(request, onAnswer = { _, _ -> true }) }
            }
        }
        screenshot(CARD, "card")
        openSheet()
        screenshot(SHEET, "blank-form")
        node(SUBMIT).performClick()
        assertSheetError()
        screenshot(SHEET, "required-validation")
        compose.runOnIdle { request = form.copy(id = "action85-demo", kind = BotActionKind.DEMO, fields = emptyList()) }
        openSheet()
        screenshot(SHEET, "demo")
    }

    private fun withBot(
        arguments: String,
        repeatRequest: Boolean = false,
        block: (BotUserActionDeviceFixture) -> Unit,
    ) = BotUserActionDeviceFixture(context, arguments, repeatRequest).use { bot ->
        var visible by mutableStateOf(true)
        compose.setContent { if (visible) bot.Screen() }
        try {
            compose.waitUntil(TIMEOUT) { bot.viewModel.boundSessionId.value == bot.sessionId }
            block(bot)
        } finally {
            compose.runOnIdle { visible = false }
            compose.waitForIdle()
        }
    }

    private fun send(bot: BotUserActionDeviceFixture, text: String) {
        compose.runOnIdle { bot.viewModel.onComposerTextChange(text) }
        compose.onNodeWithContentDescription(chineseContext.getString(R.string.action_send)).performClick()
    }

    private fun pending(bot: BotUserActionDeviceFixture): BotActionRequest {
        val pending = bot.viewModel.botActionGate.pending
        compose.waitUntil(TIMEOUT) { pending.value != null }
        node(CARD).assertIsDisplayed()
        return requireNotNull(pending.value)
    }

    private fun openSheet() {
        node(CONTINUE).assertHasClickAction().performClick()
        node(SHEET).assertIsDisplayed()
    }

    private fun waitForDismissal(bot: BotUserActionDeviceFixture) {
        compose.waitUntil(TIMEOUT) {
            bot.viewModel.botActionGate.pending.value == null && !bot.viewModel.streaming.value.active &&
                !bot.viewModel.busy.value.sending
        }
        waitForTagToDisappear(CARD)
        waitForTagToDisappear(SHEET)
    }

    private fun waitForTagToDisappear(tag: String) {
        compose.waitUntil(TIMEOUT) {
            compose.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isEmpty()
        }
    }

    private fun enter(field: BotActionField, text: String) {
        val tag = hasTestTag(fieldTag(field))
        compose.onNode((tag or hasAnyAncestor(tag)) and hasSetTextAction(), useUnmergedTree = true)
            .performTextReplacement(text)
    }

    private fun assertSheetError() {
        val underSheet = hasAnyAncestor(hasTestTag(SHEET))
        val error = SemanticsMatcher.keyIsDefined(SemanticsProperties.Error)
        compose.waitUntil(TIMEOUT) {
            compose.onAllNodes(underSheet and error, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun assertRevealIsReadOnly() {
        val password = hasTestTag(DEMO_PASSWORD) or hasAnyAncestor(hasTestTag(DEMO_PASSWORD))
        fun displayedPassword(): List<String> {
            node(DEMO_PASSWORD).assertIsDisplayed()
            assertTrue(compose.onAllNodes(password and hasSetTextAction(), useUnmergedTree = true)
                .fetchSemanticsNodes().isEmpty())
            return compose.onAllNodes(password, useUnmergedTree = true).fetchSemanticsNodes().flatMap { item ->
                val config = item.config
                config.getOrNull(SemanticsProperties.ContentDescription)
                    ?: config.getOrNull(SemanticsProperties.EditableText)?.let { listOf(it.text) }
                    ?: config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
            }
        }
        val masked = displayedPassword()
        assertTrue(masked.isNotEmpty())
        node(REVEAL).assertHasClickAction().performClick()
        val visible = displayedPassword()
        assertNotEquals(masked, visible)
        node(REVEAL).performClick()
        assertEquals(masked, displayedPassword())
    }

    private fun receipt(bot: BotUserActionDeviceFixture): JsonObject {
        compose.waitUntil(TIMEOUT) { bot.receipts.isNotEmpty() }
        val message = bot.receipts.single()
        assertEquals(BotUserActionDeviceFixture.ACTION_CALL, message.toolCallId)
        return json(message.content)
    }

    private fun assertStatusOnly(receipt: JsonObject, request: BotActionRequest, completed: Boolean) {
        val expected = json(botActionReceipt(request, BotActionAnswer(completed)))
        assertEquals(expected, receipt)
        assertEquals(if (completed) "completed" else "cancelled", receipt.getValue("status").jsonPrimitive.content)
        assertEquals(setOf("status"), receipt.keys)
        assertFalse("values" in receipt)
    }

    private fun assertRejected(bot: BotUserActionDeviceFixture, request: BotActionRequest) {
        compose.runOnIdle {
            assertFalse(bot.viewModel.botActionGate.resolve(request.id, BotActionAnswer(completed = true)))
        }
    }

    private fun json(raw: String) = Json.parseToJsonElement(raw).jsonObject

    private fun node(tag: String): SemanticsNodeInteraction = compose.onNodeWithTag(tag, useUnmergedTree = true)

    private fun fieldTag(field: BotActionField): String = "bot_action_field_${field.name.lowercase()}"

    private fun screenshot(tag: String, name: String) {
        val target = context.cacheDir.resolve("action85-$name.png")
        target.delete()
        val source = node(tag).assertIsDisplayed()
        val bitmap = runCatching { source.captureToImage().asAndroidBitmap() }
            .onFailure { failure ->
                Log.w("BotUserActionDeviceTest", "Capture unavailable for $name (${failure.javaClass.simpleName})")
            }
            .getOrNull() ?: return
        target.outputStream().use { output ->
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
        }
    }

    @Composable
    private fun ActionContent(language: String, content: @Composable () -> Unit) {
        RuntimeLocaleProvider(language) {
            MuseTheme(darkTheme = false) {
                Surface(Modifier.fillMaxSize()) {
                    Box(Modifier.statusBarsPadding()) { content() }
                }
            }
        }
    }

    private class RecordingWebsiteContext(base: Context, private val record: (String) -> Unit) : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this

        override fun startActivity(intent: Intent) {
            check(intent.action == Intent.ACTION_VIEW)
            record(requireNotNull(intent.dataString))
        }

        override fun startActivity(intent: Intent, options: Bundle?) = startActivity(intent)
    }

    private companion object {
        const val TIMEOUT = 15_000L
        const val CARD = "bot_action_card"
        const val CONTINUE = "bot_action_continue"
        const val SHEET = "bot_action_sheet"
        const val DEMO_PASSWORD = "bot_action_demo_password"
        const val REVEAL = "bot_action_reveal"
        const val OPEN_SITE = "bot_action_open_site"
        const val SUBMIT = "bot_action_submit"
        const val CANCEL = "bot_action_cancel"
        const val FORM_ARGUMENTS = """{"kind":"form","fields":[{"field":"city","required":true},{"field":"note","required":false}]}"""
        const val DEMO_ARGUMENTS = """{"kind":"demo"}"""
        const val SYNTHETIC_CITY = "松林测试城"
        const val CANCELLED_CITY = "取消草稿测试城"
        const val SYNTHETIC_PRIVATE_NOTE = "验证码：123456"
        const val DEMO_NAME = "本机演示昵称"
        const val DEMO_EMAIL = "action85@example.invalid"
        const val WEBSITE_HOST = "example.org"
        const val WEBSITE = "https://$WEBSITE_HOST/"
    }
}
