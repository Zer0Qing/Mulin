package io.zer0.muse.data.agentbot

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BotUserActionTest {
    private val identity = AgentTurnIdentity("bot", "session", "question", 1)
    private val city = BotActionSpec(BotActionField.CITY, required = true)
    private val note = BotActionSpec(BotActionField.NOTE, required = false)
    private val cancelled = BotActionAnswer(completed = false)
    private val completed = BotActionAnswer(completed = true)

    @Test
    fun decodesOnlyHostOwnedIdentityAndPredefinedFields() {
        val request = parseBotAction(
            """{"fields":[{"required":true,"field":"city"},{"field":"note","required":false}],"kind":"form"}""",
            identity,
            "action",
        )
        assertEquals(form("action", city, note), request)
        val demo = parseBotAction("""{"kind":"demo","fields":[]}""", identity, "demo")
        assertEquals(
            BotActionRequest(
                "demo",
                "bot",
                "session",
                "question",
                BotActionKind.DEMO,
                listOf(BotActionSpec(BotActionField.NICKNAME, true), BotActionSpec(BotActionField.EMAIL, false)),
            ),
            demo,
        )
        assertEquals(demo, parseBotAction("""{"kind":"demo"}""", identity, "demo"))
        assertNull(parseBotAction("""{"kind":"demo"}""", identity.copy(requestId = ""), "demo"))
    }

    @Test
    fun refusesMixedParametersDuplicateKeysAndHiddenFieldDefinitions() {
        val invalidArguments = listOf(
            """{"kind":"website","website":"https://login.example/"}""",
            """{"kind":"demo","title":"Continue"}""",
            """{"kind":"demo","fields":[{"field":"nickname","required":true}]}""",
            """{"kind":"demo","fields":null}""",
            """{"kind":"demo","kind":"demo"}""",
            """{"kind":"website","k\u0069nd":"demo"}""",
            """{"kind":"form","fields":[]}""",
            """{"kind":"form","fields":[{"field":"CITY","required":true}]}""",
            """{"kind":"form","fields":[{"field":"password","required":true}]}""",
            """{"kind":"form","fields":[{"field":"city","required":"true"}]}""",
            """{"kind":"form","fields":[{"field":"city","required":true,"value":"Paris"}]}""",
            """{"kind":"form","fields":[{"field":"password","field":"city","required":true}]}""",
            """{"kind":"form","fields":[{"field":"city","required":true,"requ\u0069red":false}]}""",
            """{"kind":"form","fields":[{"field":"city","required":true},{"field":"city","required":false}]}""",
            """{"kind":"demo"} {"kind":"demo"}""",
        )
        invalidArguments.forEach { assertNull(it, parseBotAction(it, identity, "action")) }
    }

    @Test
    fun validatesOrdinaryValuesAndRejectsObviousSecretsInMixedText() {
        assertNull(validateBotField(city, "  新加坡  "))
        assertEquals(BotFieldError.REQUIRED, validateBotField(city, "  "))
        assertEquals(BotFieldError.INVALID, validateBotField(city, "a".repeat(101)))
        assertNull(validateBotField(note, "Please use the side entrance.\nThe front door is closed."))
        assertEquals(BotFieldError.PRIVATE, validateBotField(note, "Paris\npassword = mock-example"))
        assertEquals(BotFieldError.PRIVATE, validateBotField(note, "Paris，验证码 １２３４５６"))
        assertEquals(BotFieldError.PRIVATE, validateBotField(note, "123-456"))
        assertEquals(BotFieldError.PRIVATE, validateBotField(note, "Paris Xy!7Example"))
        val date = BotActionSpec(BotActionField.DATE, required = true)
        assertNull(validateBotField(date, "2028-02-29"))
        assertEquals(BotFieldError.INVALID, validateBotField(date, "2027-02-29"))
        assertEquals(BotFieldError.INVALID, validateBotField(date, "123-456"))
        assertEquals(BotFieldError.INVALID, validateBotField(date, "2028-13-01"))
        assertEquals(BotFieldError.INVALID, validateBotField(date, "2028-04-31"))
        assertEquals(BotFieldError.INVALID, validateBotField(date, "2028-00-00"))
        assertEquals(BotFieldError.PRIVATE, validateBotField(note, "888-999"))
        val quantity = BotActionSpec(BotActionField.QUANTITY, required = false)
        assertNull(validateBotField(quantity, "123456"))
        assertEquals(BotFieldError.INVALID, validateBotField(quantity, "-2"))
        val email = BotActionSpec(BotActionField.EMAIL, required = false)
        assertNull(validateBotField(email, "sample+tag@example.test"))
        assertEquals(BotFieldError.INVALID, validateBotField(email, "sample..part@example.test"))
    }

    @Test
    fun serializesOnlyValidCompletedFormValues() {
        val request = form("action", city, note)
        val cityAnswer = completed.copy(values = mapOf(BotActionField.CITY to " Paris ", BotActionField.NOTE to " "))
        assertEquals("""{"status":"completed","values":{"city":"Paris"}}""", botActionReceipt(request, cityAnswer))
        assertEquals("""{"status":"cancelled"}""", botActionReceipt(request, completed))
        assertEquals("""{"status":"cancelled"}""", botActionReceipt(request, cityAnswer.copy(completed = false)))
        assertEquals(
            """{"status":"cancelled"}""",
            botActionReceipt(request, completed.copy(values = mapOf(BotActionField.CITY to "Paris", BotActionField.NOTE to "otp: 123456"))),
        )
        val demo = requireNotNull(parseBotAction("""{"kind":"demo"}""", identity, "demo"))
        assertEquals("""{"status":"completed"}""", botActionReceipt(demo, completed))
        assertEquals("""{"status":"cancelled"}""", botActionReceipt(demo, cityAnswer))
        assertEquals("""{"status":"completed"}""", botActionReceipt(website(), completed))
        assertEquals("""{"status":"cancelled"}""", botActionReceipt(website(), cityAnswer))
    }

    @Test
    fun gateIgnoresStaleAndInvalidAnswersAndConsumesTheRequestOnce() = runTest {
        val gate = BotActionGate()
        val request = form("current", city)
        val waiting = async(start = CoroutineStart.UNDISPATCHED) { gate.await(request) }
        assertEquals(request, gate.pending.value)
        assertEquals(cancelled, gate.await(form("overlap", note)))
        val values = mutableMapOf(BotActionField.CITY to " Paris ")
        assertFalse(gate.resolve("stale", completed.copy(values = values)))
        assertFalse(gate.resolve(request.id, cancelled.copy(values = values)))
        assertFalse(gate.resolve(request.id, completed))
        assertFalse(gate.resolve(request.id, completed.copy(values = values + (BotActionField.NOTE to "extra"))))
        assertEquals(request, gate.pending.value)
        assertTrue(gate.resolve(request.id, completed.copy(values = values)))
        values[BotActionField.CITY] = "changed after confirmation"
        assertFalse(gate.resolve(request.id, completed))
        assertNull(gate.pending.value)
        assertEquals(completed.copy(values = mapOf(BotActionField.CITY to "Paris")), waiting.await())
        assertEquals(cancelled, gate.await(request))
    }

    @Test
    fun gateRejectsForgedWebsiteAndInvalidDemoState() = runTest {
        val gate = BotActionGate()
        assertEquals(cancelled, gate.await(website()))
        assertEquals(cancelled, gate.await(website().copy(website = "https://login.example@other.example/")))
        assertEquals(cancelled, gate.await(form("demo", city).copy(kind = BotActionKind.DEMO)))
        assertNull(gate.pending.value)
        val demo = requireNotNull(parseBotAction("""{"kind":"demo"}""", identity, "fixed-demo"))
        val waiting = async(start = CoroutineStart.UNDISPATCHED) { gate.await(demo) }
        assertFalse(gate.resolve(demo.id, completed.copy(values = mapOf(BotActionField.NICKNAME to "Sample"))))
        assertTrue(gate.resolve(demo.id, completed))
        assertEquals(completed, waiting.await())
    }

    @Test
    fun cancellationFencesLateDeliveryAndCannotClearTheNextCard() = runTest {
        val gate = BotActionGate()
        val request = form("old", note)
        val old = async(start = CoroutineStart.UNDISPATCHED) { gate.await(request) }
        assertTrue(gate.resolve(request.id, completed))
        gate.cancel()

        val nextRequest = form("new", note).copy(sessionId = "next-session")
        val next = async(start = CoroutineStart.UNDISPATCHED) { gate.await(nextRequest) }
        assertEquals(cancelled, old.await())
        assertEquals(nextRequest, gate.pending.value)
        assertFalse(gate.resolve(request.id, completed))
        next.cancelAndJoin()
        assertNull(gate.pending.value)
        assertFalse(gate.resolve(nextRequest.id, completed))
        assertEquals(cancelled, gate.await(nextRequest))
    }

    @Test
    fun anExpiredRequestCannotReturnOrReopen() = runTest {
        val gate = BotActionGate()
        val request = form("expires", note)
        val waiting = async(start = CoroutineStart.UNDISPATCHED) { gate.await(request) }
        testScheduler.advanceUntilIdle()
        assertEquals(cancelled, waiting.await())
        assertNull(gate.pending.value)
        assertFalse(gate.resolve(request.id, completed))
        assertEquals(cancelled, gate.await(request))
    }

    private fun form(id: String, vararg fields: BotActionSpec) =
        BotActionRequest(id, "bot", "session", "question", BotActionKind.FORM, fields.toList())

    private fun website() = BotActionRequest(
        "site",
        "bot",
        "session",
        "question",
        BotActionKind.WEBSITE,
        website = "https://login.example/",
        host = "login.example",
    )
}
