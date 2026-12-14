package io.zer0.muse.data.plugin

import io.zer0.common.AppJson
import io.zer0.muse.ui.plugin.ToolPkgDesktopWidgets
import io.zer0.muse.ui.plugin.toolPkgExternalUrl
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolPkgSurfaceTest {
    private val signed = ToolPkgWindows.Permission("a", "digest-a", "A")
    private val updated = signed.copy(identity = "digest-a2")
    private val other = ToolPkgWindows.Permission("b", "digest-b", "B")
    private val screen = json("""{"state":{},"route":"demo","tree":{"type":"Text","text":"hello"}}""")

    @Test fun androidPermissionAndSignedRevisionConsentAreBothRequired() {
        val store = ToolPkgWindows()
        store.attach(true)
        store.systemAvailable = { true }
        assertEquals("application", store.action(signed, "capabilities").jsonObject.string("scope"))
        assertFalse(store.action(signed, "capabilities").jsonObject.bool("permissionGranted"))
        assertTrue(runCatching { store.action(signed, "requestPermission") }.isFailure)
        assertEquals(JsonPrimitive(false), store.action(signed, "requestPermission", user = true))
        assertEquals(signed, store.permissionRequest.value)
        store.authorize(signed)
        assertEquals("system", store.action(signed, "capabilities").jsonObject.string("scope"))
        assertEquals("application", store.action(updated, "capabilities").jsonObject.string("scope"))
        store.action(signed, "open")
        store.action(other, "open")
        assertEquals(1, store.action(signed, "list").jsonArray.size)
        assertEquals(listOf(true, false), store.windows.value.map { it.system })
        store.systemAvailable = { false }
        assertEquals("application", store.action(signed, "capabilities").jsonObject.string("scope"))
        assertEquals(other.owner, store.windows.value.single().owner)
        assertTrue(store.systemGrants.value.isEmpty())
    }

    @Test fun lateCloseCannotRemoveReopenedIdAndDragPreservesContentUpdates() {
        val store = ToolPkgWindows()
        store.attach(true)
        store.action(signed, "open")
        val old = store.windows.value.single()
        store.action(signed, "close")
        store.action(signed, "open")
        val current = store.windows.value.single()
        assertNotEquals(old.instance, current.instance)
        store.close(old)
        store.drag(old, 2, 3)
        assertEquals(current, store.windows.value.single())
        store.drag(current, 40, 60)
        assertTrue(store.update(current, screen))
        assertFalse(store.update(current, screen))
        assertEquals(JsonPrimitive(40), store.windows.value.single().options["x"])
    }

    @Test fun aNativeAttachFailureNeverReportsAnOpenSystemWindow() {
        val store = ToolPkgWindows()
        store.attach(true)
        store.systemAvailable = { true }
        store.authorize(signed)
        store.present = { items -> check(items.none { it.system }) { "Window manager refused attachment" } }
        assertTrue(runCatching { store.action(signed, "open") }.isFailure)
        assertTrue(store.windows.value.isEmpty())
    }

    @Test fun windowRegistrationsAreScopedToSourceAndHideInvalidatesPendingReplies() {
        val store = ToolPkgWindows()
        store.attach(true)
        fun command(source: String?, action: String) = store.handle(
            signed,
            buildJsonObject {
                put("action", action)
                put("id", "same")
                put("screen", screen)
            },
            uiEvent = false,
            source = source,
        )
        command("chat-a", "open")
        command("chat-b", "open")
        val first = store.windows.value.first()
        assertEquals(1, command("chat-a", "list").jsonArray.size)
        assertEquals(0, command(null, "list").jsonArray.size)
        command("chat-a", "hide")
        command("chat-a", "show")
        assertFalse(store.active(first))
        assertFalse(store.update(first, screen))
        assertTrue(store.active(store.windows.value.first()))
        command("chat-b", "close")
        assertEquals("chat-a", store.windows.value.single().source)
    }

    @Test fun externalNavigationAllowsPublicHttpsAndRejectsLocalAndPrivilegedSchemes() {
        assertTrue(toolPkgExternalUrl("https://example.com/help"))
        listOf(
            "http://example.com/help", "file:///data/example", "content://settings",
            "intent://example.com", "https://user@example.com", "https://127.0.0.1",
            "https://[::1]", "https://foo.localhost.", "https://app.invalid", "https://unit.test",
        ).forEach { assertFalse(it, toolPkgExternalUrl(it)) }
    }

    @Test fun exceedingVisibleWindowLimitPreservesCurrentlyOpenWindows() {
        val store = ToolPkgWindows()
        store.attach(true)
        store.systemAvailable = { true }
        val third = ToolPkgWindows.Permission("c", "digest-c", "C")
        listOf(signed, other, third).forEach(store::authorize)
        store.action(signed, "open")
        store.action(other, "open")
        val original = store.windows.value
        assertTrue(runCatching { store.action(third, "open") }.isFailure)
        assertEquals(original, store.windows.value)
        store.action(other, "hide")
        store.action(third, "open")
        assertEquals(2, store.windows.value.count { it.visible })
    }

    @Test fun launcherProjectionUsesTextAndProgressAndIgnoresWebContent() {
        val result = ToolPkgDesktopWidgets.snapshot(
            json(
                """{
            "type":"Column","children":[
                {"type":"Text","text":"Today"},
                {"type":"WebView","html":"<b>hidden</b>"},
                {"type":"LinearProgressIndicator","progress":0.31},
                {"type":"Button","text":"Open"}
            ]
        }""",
            ),
        )
        assertEquals(listOf("Today", "Open"), result.lines)
        assertEquals(31, result.progress)
    }

    private fun ToolPkgWindows.action(permission: ToolPkgWindows.Permission, action: String, user: Boolean = false) = handle(
        permission,
        buildJsonObject {
            put("action", action)
            put("id", "one")
            put("screen", screen)
        },
        user,
    )

    private fun json(text: String): JsonObject = AppJson.parseToJsonElement(text).jsonObject
}
