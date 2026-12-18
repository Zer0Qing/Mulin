package io.zer0.muse.widget

import android.Manifest
import android.app.Activity
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.RemoteViews
import android.widget.TextView
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.glance.appwidget.updateAll
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import io.zer0.muse.MainActivity
import io.zer0.muse.R
import io.zer0.muse.data.HomeLayoutMode
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.session.MessageEntity
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.intent.ShareIntentHandler
import io.zer0.muse.quicktask.QuickTaskActivity
import io.zer0.muse.ui.settings.awaitClassicHomeTab
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class WidgetAssistantAndroidTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val manager = AppWidgetManager.getInstance(context)
    private val db by lazy { MuseDb.get(context) }

    @Test
    fun reconfiguredChatWidgetFollowsItsAssistantAndNewRepliesWithoutRebinding() {
        requireWidgetFixture()
        val first = assistant("First")
        val second = assistant("Second")
        val firstSession = insertReply(first, "First artist replied")
        val secondSession = insertReply(second, "Second artist replied")
        try {
            withWidgets(WidgetAssistantSlot.CHAT, WidgetAssistantSlot.CHAT) { firstWidget, secondWidget ->
                WidgetAssistantSlot.CHAT.save(context, firstWidget.id, first.id)
                WidgetAssistantSlot.CHAT.saveChatConfig(
                    context,
                    secondWidget.id,
                    WidgetChatConfig(second.id, WidgetChatPreviewMode.RECENT_REPLY),
                )
                runBlocking { MuseChatWidget().updateAll(context) }
                awaitText(firstWidget, first.name)
                compose.runOnIdle { assertEquals(null, findText(firstWidget.view, "First artist replied")) }
                config<MuseChatWidgetConfigureActivity>(firstWidget.id).use { scenario ->
                    awaitOption(context.getString(R.string.ux89_widget_name_only)).assertIsSelected()
                    select(context.getString(R.string.ux89_widget_recent_reply))
                    scenario.recreate()
                    awaitOption(context.getString(R.string.ux89_widget_recent_reply)).assertIsSelected()
                    confirm()
                    assertEquals(Activity.RESULT_OK, scenario.result.resultCode)
                }
                awaitText(firstWidget, "First artist replied")
                awaitText(secondWidget, "Second artist replied")
                insertMessage(secondSession, "Second artist replied again", System.currentTimeMillis() + 1_000)
                runBlocking { MuseWidgetRefresher.refreshAll(context) }
                awaitText(secondWidget, "Second artist replied again")
                awaitText(firstWidget, "First artist replied")

                config<MuseChatWidgetConfigureActivity>(firstWidget.id).use { scenario ->
                    select(second.name)
                    scenario.recreate()
                    awaitOption(second.name).assertIsSelected()
                    confirm()
                    assertEquals(Activity.RESULT_OK, scenario.result.resultCode)
                    assertEquals(firstWidget.id, scenario.result.resultData.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, -1))
                }
                awaitText(firstWidget, "Second artist replied again")
                awaitText(secondWidget, "Second artist replied again")
                config<MuseChatWidgetConfigureActivity>(firstWidget.id).use { scenario ->
                    awaitOption(second.name).assertIsSelected()
                    select(first.name)
                    scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
                    assertEquals(Activity.RESULT_CANCELED, scenario.result.resultCode)
                }
                assertEquals(second.id, WidgetAssistantSlot.CHAT.read(context, firstWidget.id))

                val sessions = GlobalContext.get().get<SessionRepository>()
                runBlocking { sessions.setArchived(secondSession, true) }
                awaitText(firstWidget, context.getString(R.string.ux89_widget_no_reply))
                awaitText(secondWidget, context.getString(R.string.ux89_widget_no_reply))
                runBlocking { sessions.setArchived(secondSession, false) }
                awaitText(secondWidget, "Second artist replied again")
                runBlocking { sessions.softDeleteSession(secondSession) }
                awaitText(firstWidget, context.getString(R.string.ux89_widget_no_reply))
                awaitText(secondWidget, context.getString(R.string.ux89_widget_no_reply))
                runBlocking { sessions.restoreSession(secondSession) }
                awaitText(firstWidget, "Second artist replied again")
                awaitText(secondWidget, "Second artist replied again")
            }
        } finally {
            runBlocking {
                db.sessionDao().deleteById(firstSession)
                db.sessionDao().deleteById(secondSession)
                db.assistantDao().deleteById(first.id)
                db.assistantDao().deleteById(second.id)
            }
        }
    }

    @Test
    fun quickWidgetUsesReconfiguredAssistantForItsLiveShortcutAndRejectsOtherWidgetIds() {
        requireWidgetFixture()
        val first = assistant("Existing")
        val second = assistant("Chosen")
        val padding = List(16) { index -> assistant("List row $index", sortIndex = Int.MIN_VALUE + index) }
        val sessions = listOf(first, second).associate { it.id to UUID.randomUUID().toString() }
        try {
            runBlocking {
                db.assistantDao().insertAll(listOf(first, second) + padding)
                sessions.forEach { (assistantId, sessionId) ->
                    db.sessionDao().insert(SessionEntity(sessionId, "New Chat", 1, 1, assistantId = assistantId))
                }
            }
            withWidgets(WidgetAssistantSlot.QUICK, WidgetAssistantSlot.CHAT) { quick, chat ->
                WidgetAssistantSlot.QUICK.save(context, quick.id, first.id)
                runBlocking { MuseQuickWidget().updateAll(context) }
                val newChat = context.getString(R.string.widget_new_session)
                awaitText(quick, newChat)

                config<MuseQuickWidgetConfigureActivity>(chat.id).use { scenario ->
                    assertEquals(Activity.RESULT_CANCELED, scenario.result.resultCode)
                    assertEquals("default", WidgetAssistantSlot.QUICK.read(context, chat.id))
                }
                val previousUpdate = compose.runOnIdle { quick.view.updates }
                config<MuseQuickWidgetConfigureActivity>(quick.id).use { scenario ->
                    select(second.name)
                    confirm()
                    assertEquals(Activity.RESULT_OK, scenario.result.resultCode)
                }
                assertEquals(second.id, WidgetAssistantSlot.QUICK.read(context, quick.id))
                compose.waitUntil(12_000) { compose.runOnIdle { quick.view.updates > previousUpdate } }
                val launch = clickWidgetAndReadLaunch(quick, newChat)
                assertEquals(second.id, launch.getStringExtra(ShareIntentHandler.EXTRA_WIDGET_ASSISTANT_ID))
                assertEquals(ShareIntentHandler.WIDGET_ACTION_NEW_SESSION, launch.getStringExtra(ShareIntentHandler.EXTRA_WIDGET_ACTION))
            }
        } finally {
            runBlocking {
                sessions.values.forEach { db.sessionDao().deleteById(it) }
                (listOf(first, second) + padding).forEach { db.assistantDao().deleteById(it.id) }
            }
        }
    }

    @Test
    fun recentSessionsOpensTheChatListWithoutChangingTheGroupDefault() {
        requireWidgetFixture()
        val settings = GlobalContext.get().get<SettingsRepository>()
        // The shortcut opens the home screen after the isolated guest has completed onboarding.
        runBlocking {
            if (!settings.onboardingShownFlow.first()) settings.saveOnboardingShown()
            assertTrue(settings.onboardingShownFlow.first())
        }
        val appearance = settings.appearance
        val original = runBlocking { appearance.homeLaunchPreferencesFlow.first() }
        try {
            runBlocking {
                appearance.saveHomeLayoutMode(HomeLayoutMode.CLASSIC)
                appearance.saveDefaultHomePage(2)
            }
            withWidgets(WidgetAssistantSlot.QUICK, WidgetAssistantSlot.CHAT) { quick, _ ->
                runBlocking { MuseQuickWidget().updateAll(context) }
                val recent = context.getString(R.string.widget_recent_sessions)
                awaitText(quick, recent)
                val launch = clickWidgetAndReadLaunch(quick, recent) { activity ->
                    compose.awaitClassicHomeTab(activity.getString(R.string.home_drawer_navigation_title))
                }
                assertEquals(ShareIntentHandler.WIDGET_ACTION_OPEN_CHATS, launch.getStringExtra(ShareIntentHandler.EXTRA_WIDGET_ACTION))
                assertEquals(2, runBlocking { appearance.defaultHomePageFlow.first() })
            }
        } finally {
            runBlocking {
                appearance.saveHomeLayoutMode(original.layout)
                appearance.saveDefaultHomePage(original.defaultPage)
            }
        }
    }

    private fun requireWidgetFixture() {
        assumeTrue(
            "Run on an isolated widget host with quickWidgetFixture=true",
            InstrumentationRegistry.getArguments().getString("quickWidgetFixture") == "true",
        )
    }

    private fun assistant(label: String, sortIndex: Int = Int.MAX_VALUE): AssistantEntity {
        val id = UUID.randomUUID().toString()
        return AssistantEntity(id, "Widget $label ${id.take(6)}", sortIndex = sortIndex)
    }

    private fun insertReply(assistant: AssistantEntity, text: String): String = runBlocking {
        val id = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        db.assistantDao().upsert(assistant)
        db.sessionDao().insert(SessionEntity(id, assistant.name, now, now, assistantId = assistant.id))
        insertMessage(id, text, now)
        id
    }

    private fun insertMessage(sessionId: String, text: String, createdAt: Long) = runBlocking {
        db.messageDao().upsert(MessageEntity(UUID.randomUUID().toString(), sessionId, "ASSISTANT", text, createdAt = createdAt))
    }

    private fun clickWidgetAndReadLaunch(widget: BoundWidget, label: String, verifyScreen: ((MainActivity) -> Unit)? = null): Intent {
        val resumed = CountDownLatch(1)
        val activity = AtomicReference<MainActivity>()
        val callback = ActivityLifecycleCallback { screen, stage ->
            if (stage == Stage.RESUMED && screen is MainActivity) {
                activity.set(screen)
                resumed.countDown()
            }
        }
        val monitor = ActivityLifecycleMonitorRegistry.getInstance()
        try {
            instrumentation.runOnMainSync {
                monitor.addLifecycleCallback(callback)
                var button: View? = findText(widget.view, label)
                while (button != null && !button.hasOnClickListeners()) button = button.parent as? View
                assertTrue(checkNotNull(button).performClick())
            }
            assertTrue("The widget did not open Muse", resumed.await(12, TimeUnit.SECONDS))
            val screen = checkNotNull(activity.get())
            val launch = Intent(screen.intent)
            verifyScreen?.invoke(screen)
            return launch
        } finally {
            // The launcher callback is observable before unrelated home screen work finishes.
            instrumentation.runOnMainSync {
                monitor.removeLifecycleCallback(callback)
                activity.get()?.finish()
            }
        }
    }

    private inline fun <reified T : Activity> config(widgetId: Int): ActivityScenario<T> = ActivityScenario.launchActivityForResult(
        Intent(context, T::class.java).apply {
            action = AppWidgetManager.ACTION_APPWIDGET_CONFIGURE
            putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
        },
    )

    private fun awaitOption(name: String) = compose.onNode(hasText(name) and hasClickAction()).also {
        compose.waitUntil(12_000) { compose.onAllNodes(hasScrollAction()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasScrollAction()).performScrollToNode(hasText(name))
    }

    private fun select(name: String) = awaitOption(name).performClick()

    private fun confirm() = compose.onNodeWithText(context.getString(R.string.common_confirm)).assertIsEnabled().performClick()

    private fun withWidgets(first: WidgetAssistantSlot, second: WidgetAssistantSlot, test: (BoundWidget, BoundWidget) -> Unit) {
        val host = object : AppWidgetHost(context, 702_462) {
            override fun onCreateView(
                context: Context,
                appWidgetId: Int,
                appWidget: android.appwidget.AppWidgetProviderInfo,
            ): AppWidgetHostView = TestWidgetView(context)
        }
        val firstId = host.allocateAppWidgetId()
        val secondId = host.allocateAppWidgetId()
        try {
            val automation = instrumentation.uiAutomation
            automation.adoptShellPermissionIdentity(Manifest.permission.BIND_APPWIDGET)
            try {
                assertTrue(manager.bindAppWidgetIdIfAllowed(firstId, ComponentName(context, first.provider)))
                assertTrue(manager.bindAppWidgetIdIfAllowed(secondId, ComponentName(context, second.provider)))
            } finally {
                automation.dropShellPermissionIdentity()
            }
            ActivityScenario.launch<QuickTaskActivity>(Intent(context, QuickTaskActivity::class.java)).use { scenario ->
                val views = AtomicReference<Pair<BoundWidget, BoundWidget>>()
                scenario.onActivity { activity ->
                    host.startListening()
                    fun view(id: Int): BoundWidget {
                        val view = host.createView(activity, id, checkNotNull(manager.getAppWidgetInfo(id)))
                        return BoundWidget(id, checkNotNull(view as? TestWidgetView))
                    }
                    views.set(view(firstId) to view(secondId))
                }
                val (firstWidget, secondWidget) = checkNotNull(views.get())
                test(firstWidget, secondWidget)
            }
        } finally {
            instrumentation.runOnMainSync {
                host.stopListening()
                host.deleteAppWidgetId(firstId)
                host.deleteAppWidgetId(secondId)
            }
            first.clear(context, firstId)
            second.clear(context, secondId)
        }
    }

    private fun awaitText(widget: BoundWidget, label: String) {
        compose.waitUntil(12_000) { compose.runOnIdle { findText(widget.view, label) != null } }
    }

    private fun findText(view: View, label: String): View? = when (view) {
        is TextView -> view.takeIf { it.text.toString() == label }
        is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { findText(view.getChildAt(it), label) }
        else -> view.takeIf { it.contentDescription?.toString() == label }
    }

    private class TestWidgetView(context: Context) : AppWidgetHostView(context) {
        var updates = 0
            private set

        override fun updateAppWidget(remoteViews: RemoteViews?) {
            super.updateAppWidget(remoteViews)
            if (remoteViews != null) updates++
        }
    }

    private data class BoundWidget(val id: Int, val view: TestWidgetView)
}
