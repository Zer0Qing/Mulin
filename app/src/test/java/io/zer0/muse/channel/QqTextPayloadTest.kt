package io.zer0.muse.channel

import io.zer0.common.AppJson
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QqTextPayloadTest {
    @Test
    fun retriesKeepTheOriginalMessageAndSequence() {
        val original = qqTextPayload("reply", "original", 1)
        val retried = qqTextPayload("reply", "original", 1)
        assertEquals(original, retried)
        val parsed = AppJson.parseToJsonElement(retried).jsonObject
        assertEquals("original", parsed["msg_id"]?.jsonPrimitive?.content)
        assertEquals("1", parsed["msg_seq"]?.jsonPrimitive?.content)
    }

    @Test
    fun aPartialAnchorCannotBecomeAProactiveMessage() {
        assertTrue(runCatching { qqTextPayload("reply", "", 1) }.isFailure)
        assertTrue(runCatching { qqTextPayload("reply", "original", 2) }.isFailure)
        assertTrue(runCatching { qqTextPayload("reply", null, 1) }.isFailure)
        val proactive = AppJson.parseToJsonElement(qqTextPayload("notice", null, null)).jsonObject
        assertFalse("msg_id" in proactive)
        assertFalse("msg_seq" in proactive)
    }
}
