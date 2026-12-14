package io.zer0.muse.data.plugin

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolPkgNativeTargetTest {
    private class Fixture {
        var foreground = true
        var index = 0
        val clicks = mutableListOf<Int>()
        val target = ToolPkgNativeTarget(
            ToolPkgIdentity("fixture", "signed"),
            "fixture.host",
            "FixtureActivity",
            { foreground },
            { listOf(ToolPkgNativeTarget.Control(index, "Control $index")) },
            { clicks.add(it) },
            {
                index += it
                true
            },
        )
    }

    @Test fun consentBindsObservedNodeAndConsumesVersion() = runBlocking {
        val fixture = Fixture()
        val target = fixture.target
        val read = async(start = CoroutineStart.UNDISPATCHED) { target.perform("call", read()) {} }
        assertFalse(read.isCompleted)
        target.answer(requireNotNull(target.prompt.value), true)
        val page = read.await()
        val request = action("click", page)
        assertTrue(runCatching { target.perform("different call", request) {} }.isFailure)
        val forged = buildJsonObject {
            put("op", "click")
            put("version", page.string("version"))
            put("node", "forged")
        }
        assertTrue(runCatching { target.perform("call", forged) {} }.isFailure)
        val tap = async(start = CoroutineStart.UNDISPATCHED) { target.perform("call", request) {} }
        assertEquals("Control 0", target.prompt.value?.control?.label)
        assertTrue(fixture.clicks.isEmpty())
        target.answer(requireNotNull(target.prompt.value), true)
        assertFalse(tap.await().bool("observationValid"))
        assertEquals(listOf(0), fixture.clicks)
        assertTrue(runCatching { target.perform("call", request) {} }.isFailure)
        val next = async(start = CoroutineStart.UNDISPATCHED) { target.perform("call", read()) {} }
        target.answer(requireNotNull(target.prompt.value), true)
        val latest = next.await()
        assertNotEquals(page["version"], latest["version"])
        val scroll = async(start = CoroutineStart.UNDISPATCHED) { target.perform("call", action("down", latest)) {} }
        target.answer(requireNotNull(target.prompt.value), true)
        assertEquals("scroll", scroll.await().string("actionType"))
        assertEquals(1, fixture.index)
    }

    @Test fun declineBackgroundRevocationAndCancellationYieldNoAction() = runBlocking {
        val fixture = Fixture()
        val target = fixture.target
        val denied = async(start = CoroutineStart.UNDISPATCHED) { runCatching { target.perform("call", read()) {} } }
        val stalePrompt = requireNotNull(target.prompt.value)
        target.answer(stalePrompt, false)
        assertTrue(denied.await().isFailure)
        val pending = async(start = CoroutineStart.UNDISPATCHED) { target.perform("call", read()) {} }
        target.answer(stalePrompt, true)
        assertFalse(pending.isCompleted)
        pending.cancelAndJoin()
        assertNull(target.prompt.value)
        val read = async(start = CoroutineStart.UNDISPATCHED) { target.perform("call", read()) {} }
        target.answer(requireNotNull(target.prompt.value), true)
        val request = action("click", read.await())
        val revoked = async(start = CoroutineStart.UNDISPATCHED) {
            runCatching { target.perform("call", request) { error("Revoked") } }
        }
        target.answer(requireNotNull(target.prompt.value), true)
        assertTrue(revoked.await().isFailure)
        val repeat = async(start = CoroutineStart.UNDISPATCHED) { target.perform("call", read()) {} }
        target.answer(requireNotNull(target.prompt.value), true)
        val latest = action("click", repeat.await())
        val leave = async(start = CoroutineStart.UNDISPATCHED) { runCatching { target.perform("call", latest) {} } }
        val prompt = requireNotNull(target.prompt.value)
        fixture.foreground = false
        target.stop()
        fixture.foreground = true
        target.answer(prompt, true)
        assertTrue(leave.await().isFailure)
        assertTrue(fixture.clicks.isEmpty())
    }

    private fun read() = buildJsonObject { put("op", "read") }

    private fun action(op: String, page: JsonObject) = buildJsonObject {
        put("op", op)
        put("version", page.string("version"))
        if (op == "click") {
            val node = page.getValue("uiElements").jsonObject.getValue("children").jsonArray.first().jsonObject
            put("node", node.string("handle"))
        }
    }
}
