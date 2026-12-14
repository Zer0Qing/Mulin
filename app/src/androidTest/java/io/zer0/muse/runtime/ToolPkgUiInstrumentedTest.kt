package io.zer0.muse.runtime

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.zer0.muse.R
import io.zer0.muse.data.plugin.PluginCapabilityGateway
import io.zer0.muse.data.plugin.ToolPkgFeatures
import io.zer0.muse.data.plugin.ToolPkgHost
import io.zer0.muse.data.plugin.ToolPkgWindows
import io.zer0.muse.ui.plugin.ToolPkgApplicationLayer
import io.zer0.muse.ui.plugin.ToolPkgDesktopWidgetProvider
import io.zer0.muse.ui.plugin.ToolPkgEntry
import io.zer0.muse.ui.plugin.ToolPkgOverlayBinding
import io.zer0.muse.ui.plugin.ToolPkgWeb
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class ToolPkgUiInstrumentedTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun waitFor(text: String) {
        compose.waitUntil(15_000) { compose.onAllNodes(hasText(text) and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun userCanOpenTheFloatingWindowTapItsButtonAndRevokeAccess() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("toolPkgFixtures") == "yes")
        val context = compose.activity
        val host = requireNotNull(ToolPkgHost.current())
        val manager = host.manager
        val file = File(context.cacheDir, "sample-packages/floating_window_demo.toolpkg")
        val preview = runBlocking { manager.reviewFromFile(file, true).getOrThrow().preview }
        require(manager.findPlugin(preview.id) == null)
        val draft = runBlocking { manager.installDraftFromFile(file, preview, true).getOrThrow() }
        try {
            val plugin = runBlocking { manager.signAndEnableDraft(draft.id).getOrThrow() }
            host.ledger.grant(plugin.id, PluginCapabilityGateway.UI_INTERACTIVE, true, plugin.capabilities)
            host.ledger.grant(plugin.id, ToolPkgFeatures.OVERLAY, true, plugin.capabilities)
            compose.setContent {
                MuseTheme {
                    ToolPkgEntry(plugin)
                    ToolPkgApplicationLayer(manager, context)
                }
            }
            val open = context.getString(R.string.toolpkg_open)
            waitFor(open)
            compose.onNodeWithText(open).performClick()
            compose.waitUntil(15_000) {
                compose.onAllNodes(hasText("悬浮窗 API 控制") or hasText("Floating Window API Demo")).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNode(hasText("悬浮窗 API 控制") or hasText("Floating Window API Demo")).performScrollTo().performClick()
            waitFor("open()")
            compose.onNodeWithText("open()").performScrollTo().performClick()
            waitFor("count = 0")
            compose.onNodeWithText("窗口内自增 +1").performScrollTo().performClick()
            waitFor("count = 1")
            compose.onNodeWithText("count = 1").performScrollTo().assertIsDisplayed()
            host.ledger.grant(plugin.id, ToolPkgFeatures.OVERLAY, false, plugin.capabilities)
            compose.waitUntil(5000) { host.windows.windows.value.isEmpty() }
            compose.waitForIdle()
            assertTrue(compose.onAllNodes(hasText("count = 1")).fetchSemanticsNodes().isEmpty())
            compose.onNodeWithContentDescription(context.getString(R.string.common_close)).performClick()
            compose.waitUntil(5_000) { io.zer0.muse.ui.plugin.ToolPkgPanels.launch == null }
            compose.waitForIdle()
        } finally {
            compose.runOnIdle { io.zer0.muse.ui.plugin.ToolPkgPanels.launch = null }
            compose.waitForIdle()
            runBlocking { manager.uninstall(draft.id).getOrThrow() }
            compose.waitForIdle()
        }
    }

    @Test fun windowsSurviveRecreationAndUnexpectedFinishClearsTheirSessions() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val file = File(compose.activity.cacheDir, "sample-packages/floating_window_demo.toolpkg")
        assumeTrue(InstrumentationRegistry.getArguments().getString("toolPkgFixtures") == "yes" && file.isFile)
        val host = requireNotNull(ToolPkgHost.current())
        val manager = host.manager
        val review = runBlocking { manager.reviewFromFile(file, true).getOrThrow().preview }
        val draft = runBlocking { manager.installDraftFromFile(file, review, true).getOrThrow() }
        try {
            val plugin = runBlocking { manager.signAndEnableDraft(draft.id).getOrThrow() }
            host.ledger.grant(plugin.id, PluginCapabilityGateway.UI_INTERACTIVE, true, plugin.capabilities)
            host.ledger.grant(plugin.id, ToolPkgFeatures.OVERLAY, true, plugin.capabilities)
            val permission = ToolPkgWindows.Permission(plugin.id, plugin.contentSha256, plugin.name)
            val context = compose.activity
            compose.setContent { MuseTheme { ToolPkgOverlayBinding(host, context) } }
            compose.waitForIdle()
            val screen = buildJsonObject {
                put("route", "surface-test")
                put("state", JsonObject(emptyMap()))
                put(
                    "tree",
                    buildJsonObject {
                        put("type", "Text")
                        put("text", "Lifecycle test")
                    },
                )
            }
            fun call(id: String, action: String) = host.windows.handle(
                permission,
                buildJsonObject {
                    put("id", id)
                    put("action", action)
                    put("screen", screen)
                },
                uiEvent = false,
            )
            compose.runOnIdle {
                call("one", "open")
                call("two", "open")
                call("two", "hide")
            }
            val scenario = compose.activityRule.scenario
            scenario.recreate()
            scenario.onActivity { activity -> activity.setContent { MuseTheme { ToolPkgOverlayBinding(host, activity) } } }
            instrumentation.waitForIdleSync()
            scenario.onActivity {
                assertEquals(listOf("one", "two"), host.windows.windows.value.map { it.id })
                assertFalse(host.windows.windows.value.last().visible)
                call("two", "show")
                call("one", "close")
                call("one", "open")
            }
            scenario.moveToState(Lifecycle.State.DESTROYED)
            instrumentation.waitForIdleSync()
            assertTrue(host.windows.windows.value.isEmpty())
        } finally {
            runBlocking { manager.uninstall(draft.id).getOrThrow() }
        }
    }

    @Test fun launcherProviderOffersARealConfigurationActivity() {
        val context = compose.activity
        val provider = android.content.ComponentName(context, ToolPkgDesktopWidgetProvider::class.java)
        val info = android.appwidget.AppWidgetManager.getInstance(context).installedProviders.single { it.provider == provider }
        assertEquals("io.zer0.muse.ui.plugin.ToolPkgWidgetConfigureActivity", info.configure.className)
        assertEquals(1_800_000, info.updatePeriodMillis)
    }

    @Test fun localWebViewDeliversFinitePageEvents() {
        val received = AtomicReference<JsonElement>()
        val node = buildJsonObject {
            put("url", "https://local.test/demo/index.html")
            put("html", "<!doctype html><title>Surface fixture</title><p>Local page</p>")
            put("controller", "test")
            put("events", buildJsonObject { put("onPageFinished", "0:web-finished") })
        }
        compose.setContent {
            MuseTheme {
                ToolPkgWeb(node, true, Modifier) { action, payload, _ ->
                    if (action == "0:web-finished") received.set(payload)
                }
            }
        }
        compose.waitUntil(10_000) { received.get() != null }
        val page = received.get() as? JsonObject
        assertEquals("Surface fixture", page?.get("title")?.toString()?.trim('"'))
        assertEquals("https://local.test/demo/index.html", page?.get("url")?.toString()?.trim('"'))
    }

    @Test fun systemOverlayUsesWindowManagerAndSupportsVisibilityAndFocus() {
        val args = InstrumentationRegistry.getArguments()
        val context = compose.activity
        assumeTrue(args.getString("toolPkgSystemOverlay") == "yes" && android.os.Build.VERSION.SDK_INT >= 29)
        assumeTrue(android.provider.Settings.canDrawOverlays(context))
        val file = File(context.cacheDir, "sample-packages/floating_window_demo.toolpkg")
        assumeTrue(file.isFile)
        val host = requireNotNull(ToolPkgHost.current())
        val manager = host.manager
        val review = runBlocking { manager.reviewFromFile(file, true).getOrThrow().preview }
        val draft = runBlocking { manager.installDraftFromFile(file, review, true).getOrThrow() }
        try {
            val plugin = runBlocking { manager.signAndEnableDraft(draft.id).getOrThrow() }
            host.ledger.grant(plugin.id, PluginCapabilityGateway.UI_INTERACTIVE, true, plugin.capabilities)
            host.ledger.grant(plugin.id, ToolPkgFeatures.OVERLAY, true, plugin.capabilities)
            val permission = ToolPkgWindows.Permission(plugin.id, plugin.contentSha256, plugin.name)
            compose.setContent { MuseTheme { ToolPkgOverlayBinding(host, context) } }
            compose.waitForIdle()
            fun call(action: String) = host.windows.handle(
                permission,
                buildJsonObject {
                    put("action", action)
                    put("id", "native")
                    put(
                        "screen",
                        buildJsonObject {
                            put("route", "fixture")
                            put("state", JsonObject(emptyMap()))
                            put(
                                "tree",
                                buildJsonObject {
                                    put("type", "Text")
                                    put("text", "Fixture")
                                },
                            )
                        },
                    )
                    put(
                        "options",
                        buildJsonObject {
                            put("focusable", true)
                            put("draggable", true)
                            put("x", 36)
                            put("y", 44)
                        },
                    )
                },
                uiEvent = false,
            )
            fun params() = android.view.inspector.WindowInspector.getGlobalWindowViews().mapNotNull {
                it.layoutParams as? android.view.WindowManager.LayoutParams
            }.filter {
                it.type == android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY &&
                    it.title == context.getString(R.string.toolpkg_overlay_title)
            }
            compose.runOnIdle {
                host.windows.authorize(permission)
                call("open")
                val window = params().single()
                assertEquals(0, window.flags and android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
                assertTrue(window.x > 0 && window.y > 0)
                call("hide")
                assertTrue(params().isEmpty())
                call("show")
                assertEquals(1, params().size)
                host.windows.revoke(permission)
                assertTrue(params().isEmpty())
            }
        } finally {
            runBlocking { manager.uninstall(draft.id).getOrThrow() }
        }
    }
}
