package io.zer0.muse.live

import io.zer0.common.AppJson
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveProtocolTest {
    @Test
    fun usesOnlyTheOfficialEndpointForCredentials() {
        assertTrue(LiveProtocol.isOfficialEndpoint("https://api.openai.com/v1/"))
        listOf(
            "https://api.openai.com.example.com/v1",
            "https://api.openai.com:444/v1",
            "http://api.openai.com/v1",
            "https://user@api.openai.com/v1",
            "https://api.openai.com/v1?q=1",
            "https://api.openai.com/v1/other",
        ).forEach { assertFalse(it, LiveProtocol.isOfficialEndpoint(it)) }
    }

    @Test
    fun configurationUsesPcmAndDefersResponsesUntilTheClientAddsContext() {
        val auto = AppJson.parseToJsonElement(LiveProtocol.configure(true, "Speak clearly.")).jsonObject
        val audio = auto.getValue("session").jsonObject.getValue("audio").jsonObject
        val input = audio.getValue("input").jsonObject
        assertEquals("24000", input.getValue("format").jsonObject.getValue("rate").toString())
        val vad = input.getValue("turn_detection").jsonObject
        assertEquals("false", vad.getValue("create_response").toString())
        assertEquals("false", vad.getValue("interrupt_response").toString())
        assertTrue(auto.toString().contains("Speak clearly."))
        assertTrue(LiveProtocol.configure(false).contains("\"turn_detection\":null"))
        assertFalse(LiveProtocol.changeTurnMode(false).contains("\"voice\""))
    }

    @Test
    fun initialVoiceUsesTheRoleSelectionAndRejectsUnsupportedIds() {
        assertTrue(LiveProtocol.configure(false, voice = "cedar").contains("\"voice\":\"cedar\""))
        assertTrue(LiveProtocol.configure(false, voice = "custom-voice").contains("\"voice\":\"marin\""))
        assertFalse(LiveProtocol.changeTurnMode(true).contains("\"voice\""))
    }

    @Test
    fun parsesVoiceCaptionAndToolEvents() {
        assertEquals(LiveEvent.Ready, LiveProtocol.read("""{"type":"session.updated"}"""))
        assertEquals(LiveEvent.Speech, LiveProtocol.read("""{"type":"input_audio_buffer.speech_started"}"""))
        assertEquals(LiveEvent.BufferCleared, LiveProtocol.read("""{"type":"input_audio_buffer.cleared"}"""))
        assertEquals(LiveEvent.Committed("u1"), LiveProtocol.read("""{"type":"input_audio_buffer.committed","item_id":"u1"}"""))
        assertEquals(
            LiveEvent.Caption("r1", LiveAudioItem("m1", 0), "hello", true),
            LiveProtocol.read(
                """{"type":"response.output_audio_transcript.done","response_id":"r1","item_id":"m1","transcript":"hello"}""",
            ),
        )
        assertEquals(
            LiveEvent.Finished("r1", true, listOf(LiveTool("c1", LIVE_CHECKLIST, "{}"))),
            LiveProtocol.read(
                """{"type":"response.done","response":{"id":"r1","status":"completed","output":[{"type":"function_call","call_id":"c1","name":"$LIVE_CHECKLIST","arguments":"{}"}]}}""",
            ),
        )
        assertNull(LiveProtocol.read("""{"type":"response.output_audio.delta","response_id":"r1","delta":"AAA"}"""))
    }

    @Test
    fun truncationReportsThePlayedDurationAndDoesNotResubmitAudio() {
        val fields = AppJson.parseToJsonElement(LiveProtocol.truncate(LiveAudioItem("item", 0), 456)).jsonObject
        assertEquals("\"conversation.item.truncate\"", fields.getValue("type").toString())
        assertEquals("456", fields.getValue("audio_end_ms").toString())
        assertEquals(setOf("type", "item_id", "content_index", "audio_end_ms"), fields.keys)
    }

    @Test
    fun approvalsAcceptOnlyBoundedChecklistFieldsAndUseStableIds() {
        assertEquals(LiveChecklist("Packing", listOf("Water")), LiveChecklist.parse("""{"title":" Packing ","items":["Water","Water"]}"""))
        assertNull(LiveChecklist.parse("""{"title":"Test","items":[1]}"""))
        assertNull(LiveChecklist.parse("""{"title":"Test","items":[],"command":"anything"}"""))
        val id = liveId("local", "checklist", "c1")
        assertEquals(id, liveId("local", "checklist", "c1"))
        assertFalse(id == liveId("reconnect", "checklist", "c1"))
        assertFalse(id == liveId("local", "assistant", "c1"))
    }

    @Test
    fun screenFramesAreFreshAndOwnedByAnExplicitSharingSession() {
        var time = 10L
        val frames = LiveScreenFrames { time }
        frames.start("a", LiveShareMode.ONCE)
        frames.offer("b", "unrelated")
        assertNull(frames.take("b"))
        assertTrue(frames.canCollect("a"))
        frames.offer("a", "jpeg")
        assertFalse(frames.canCollect("a"))
        assertEquals("jpeg", frames.take("a"))
        assertNull(frames.take("a"))
        frames.start("b", LiveShareMode.CONTINUOUS)
        frames.started("b")
        assertTrue(frames.continuing("b"))
        frames.offer("b", "next")
        time += 2_501
        assertNull(frames.take("b"))
        frames.clear("b")
        assertFalse(frames.continuing("b"))
        assertFalse(frames.canCollect("b"))
    }

    @Test
    fun newScreenConsentRejectsFramesAndRevocationFromThePreviousRequest() {
        val frames = LiveScreenFrames { 100L }
        val old = frames.start("call", LiveShareMode.CONTINUOUS)
        val current = frames.start("call", LiveShareMode.ONCE)
        frames.offer("call", "previous", old)
        frames.clear("call", request = old)
        assertNull(frames.take("call"))
        frames.offer("call", "authorized", current)
        assertEquals("authorized", frames.take("call"))
    }
}
