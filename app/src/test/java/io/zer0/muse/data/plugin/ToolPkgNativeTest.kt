package io.zer0.muse.data.plugin

import io.zer0.common.AppJson
import io.zer0.muse.tools.script.SkillBridge.HandleResult
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class ToolPkgNativeTest {
    @Test fun rawDeviceToolsAreRejectedBeforeDispatch() {
        for (name in listOf("execute_shell", "get_page_info", "capture_screenshot", "browser_evaluate")) {
            assertThrows(IllegalArgumentException::class.java) { ToolPkgNative.checkTool(name, false) }
        }
        assertThrows(IllegalArgumentException::class.java) { ToolPkgNative.checkTool("screen_read", true) }
        ToolPkgNative.checkTool("open_app", true)
        ToolPkgNative.checkTool("fixture_progress", false)
    }

    @Test fun progressRetainsBoundedEventsInOrderAndPreservesFailure() {
        val progress = ToolPkgNative.Progress()
        progress.record("first")
        progress.record("x".repeat(1536))
        repeat(32) { progress.record("later-$it") }
        val response = progress.attach(HandleResult.Output("""{"receipt":"done"}"""))
        check(response is HandleResult.Output)
        val payload = AppJson.parseToJsonElement(response.json).jsonObject
        val events = payload.getValue("intermediate").jsonArray
        assertEquals(16, events.size)
        assertEquals(JsonPrimitive("first"), events.first())
        assertEquals(1024, events[1].jsonPrimitive.content.length)
        assertEquals(JsonPrimitive("later-13"), events.last())
        assertEquals(JsonPrimitive("""{"receipt":"done"}"""), payload["output"])
        val failure = HandleResult.Failure("revoked")
        assertSame(failure, progress.attach(failure))
    }

    @Test fun publicHostDescriptorHasOnlyBuildMetadata() {
        val descriptor = ToolPkgNative.publicHostApp("fixture.host", "test", 7)
        assertEquals(setOf("packageName", "versionName", "versionCode"), descriptor.keys)
        assertEquals(JsonPrimitive("fixture.host"), descriptor["packageName"])
        assertEquals(JsonPrimitive(7), descriptor["versionCode"])
    }
}
