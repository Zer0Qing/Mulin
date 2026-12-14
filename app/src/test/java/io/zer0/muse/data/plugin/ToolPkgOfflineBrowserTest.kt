package io.zer0.muse.data.plugin

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolPkgOfflineBrowserTest {
    private val owner = ToolPkgVisits.Owner("owner", "signed", "view:one", 1, 1)

    @Test fun declaredHtmlUsesOnlyTheCurrentPackagesCatalog() {
        val browser = ToolPkgBrowser()
        val page = ToolPkgBundle.Asset("help", "help.html", mime = "text/html")
        val other = ToolPkgBundle.Asset("script", "script.js")
        val catalog = ToolPkgBundle("owner", "1.2.0", resources = listOf(page, other))
        assertEquals(page, browser.asset("toolpkg:help", catalog))
        for (url in listOf("https://fixture.invalid/help", "file:///help.html", "toolpkg://other/help", "toolpkg:script")) {
            assertTrue(runCatching { browser.asset(url, catalog) }.isFailure)
        }
        assertTrue(runCatching { browser.asset("toolpkg:help", catalog.copy(resources = listOf(other))) }.isFailure)
    }

    @Test fun stableReferencesAreBoundToTheRenderedVisit() = runBlocking {
        val browser = ToolPkgBrowser()
        open(browser, "first")
        val surface = FixtureSurface()
        browser.attach(owner, surface)
        val snapshot = browser.execute(owner, options("snapshot", "selector" to "#target")) {}
        val element = (snapshot["elements"] as? JsonArray)?.single()?.jsonObject
        val ref = requireNotNull(element?.string("ref"))
        assertEquals("first", snapshot.string("text"))
        browser.execute(owner, options("hover", "ref" to ref)) {}
        assertEquals(1, surface.invocations)
        assertTrue(runCatching { browser.execute(owner.copy(pkg = "other"), options("hover", "ref" to ref)) {} }.isFailure)
        assertTrue(runCatching { browser.execute(owner.copy(permissionRevision = 2), options("hover", "ref" to ref)) {} }.isFailure)
        open(browser, "second", "navigate")
        browser.apply(owner, options("back"))
        assertTrue(runCatching { browser.execute(owner, options("hover", "ref" to ref)) {} }.isFailure)
        assertEquals(1, surface.invocations)
    }

    @Test fun waitsStopWhenCancelledRevokedOrSuperseded() = runBlocking {
        val browser = ToolPkgBrowser()
        open(browser, "first")
        var surface = FixtureSurface()
        browser.attach(owner, surface)
        val cancelled = async { browser.execute(owner, options("waitFor", "text" to "later")) {} }
        surface.reading.await()
        cancelled.cancelAndJoin()
        assertTrue(cancelled.isCancelled)

        surface = FixtureSurface()
        browser.attach(owner, surface)
        val superseded = async { runCatching { browser.execute(owner, options("waitFor", "text" to "later")) {} } }
        surface.reading.await()
        open(browser, "second", "navigate")
        surface.content.complete("later")
        assertTrue(superseded.await().isFailure)

        surface = FixtureSurface()
        browser.attach(owner, surface)
        var allowed = true
        val revoked = async {
            runCatching { browser.execute(owner, options("waitFor", "text" to "later")) { check(allowed) } }
        }
        surface.reading.await()
        allowed = false
        browser.close(owner)
        surface.content.complete("later")
        assertTrue(revoked.await().isFailure)
        assertFalse(browser.preview.value != null)
    }

    private fun open(browser: ToolPkgBrowser, text: String, op: String = "start") {
        browser.apply(owner, options(op), browser.navigatePage("toolpkg:$text", """<p id="target">$text</p>"""))
    }

    private fun options(op: String, vararg pairs: Pair<String, String>) = buildJsonObject {
        put("op", op)
        pairs.forEach { (name, value) -> put(name, value) }
    }

    private class FixtureSurface : ToolPkgBrowser.Surface {
        val reading = CompletableDeferred<Unit>()
        val content = CompletableDeferred<String>()
        var invocations = 0
        override suspend fun ready(page: ToolPkgBrowser.Preview) = true
        override suspend fun text(page: ToolPkgBrowser.Preview): String {
            reading.complete(Unit)
            return content.await()
        }
        override suspend fun act(
            page: ToolPkgBrowser.Preview,
            op: String,
            options: JsonObject,
            ref: String?,
            check: suspend () -> Unit,
        ): JsonObject {
            check()
            invocations++
            return buildJsonObject {}
        }
    }
}
