package io.zer0.muse.quicktask

import android.Manifest
import android.app.Activity
import android.app.Instrumentation
import android.app.NotificationManager
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.CalendarContract
import android.util.SizeF
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.FileProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.zer0.muse.R
import io.zer0.muse.backup.BackupImportMode
import io.zer0.muse.backup.BackupService
import io.zer0.muse.data.agentbot.TeamReviewStore
import io.zer0.muse.tools.TeamReplyComparison
import io.zer0.muse.tools.TeamReplyExcerpt
import io.zer0.muse.tools.reminder.ReminderStore
import io.zer0.muse.widget.MuseQuickWidgetReceiver
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.io.File
import java.time.Clock
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class QuickTaskAndroidTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val store get() = QuickTaskStore(context)

    @Test
    fun unreadableShareDoesNotReusePreviousDraftAfterRecreation() {
        val old = "Old draft " + System.nanoTime()
        try {
            openSharedTask(old).use { scenario ->
                waitForTaskText(old)
                scenario.onActivity { activity ->
                    // Share an unreadable text file. ActivityScenario tracks the recreated
                    // activity by intent filter, which includes the MIME type and excludes extras.
                    activity.startActivity(
                        Intent(activity, QuickTaskActivity::class.java).apply {
                            action = Intent.ACTION_SEND
                            type = "text/plain"
                            putExtra(Intent.EXTRA_STREAM, android.net.Uri.parse("content://invalid.example/denied"))
                            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        },
                    )
                }
                val warning = context.resources.getQuantityString(R.plurals.quick_task_share_incomplete, 1, 1)
                waitForTaskText(warning)
                scenario.recreate()
                waitForTaskText(warning)
                assertTrue(compose.onAllNodes(hasText(old) and hasSetTextAction()).fetchSemanticsNodes().isEmpty())
                assertEquals(1, runBlocking { store.library.first().materials.count { it.text == old } })
            }
        } finally {
            cleanSharedTask(old)
        }
    }

    @Test
    fun systemShareCanPrepareCalendarDraftWithoutModelAndReopenReceipt() {
        val date = LocalDate.now().plusDays(3)
        val title = "Craft event ${System.nanoTime()}"
        val source = "$title\n$date 14:00-16:00\nLocation: Community hall"
        val intent = Intent(context, QuickTaskActivity::class.java)
            .setAction(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, source)
        try {
            ActivityScenario.launch<QuickTaskActivity>(intent).use { scenario ->
                val calendar = context.getString(R.string.quick_task_calendar)
                compose.waitUntil(20_000) { compose.onAllNodesWithText(calendar).fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText(calendar).performClick()
                val receiptTitle = context.getString(R.string.quick_task_receipt)
                compose.waitUntil(20_000) { compose.onAllNodesWithText(receiptTitle).fetchSemanticsNodes().isNotEmpty() }
                val before = runBlocking { store.library.first().receipts.single { it.source == source } }
                assertEquals(QuickTaskStatus.REVIEW, before.status)
                assertEquals(title, before.draft.title)
                assertEquals("$date 14:00", before.draft.whenText)
                assertEquals("$date 16:00", before.draft.endText)
                assertEquals("Community hall", before.draft.location)
                scenario.recreate()
                compose.waitUntil(20_000) { compose.onAllNodesWithText(receiptTitle).fetchSemanticsNodes().isNotEmpty() }
                val after = runBlocking { store.library.first().receipts.single { it.source == source } }
                assertEquals(before, after)
            }
        } finally {
            runBlocking {
                store.library.first().receipts.firstOrNull { it.source == source }?.let { store.remove(it.id) }
            }
        }
    }

    @Test
    fun calendarAndChecklistKeepTheirReturnPathAndUnsavedFields() {
        val day = LocalDate.now().plusDays(3)
        val title = "Linked calendar ${System.nanoTime()}"
        val source = "$title\n$day 14:00-16:00\nLocation: Original hall"
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val map = AtomicReference<Intent>()
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                if (intent.action != Intent.ACTION_VIEW || intent.data?.scheme != "geo") return null
                map.set(Intent(intent))
                return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
            }
        }
        instrumentation.addMonitor(monitor)
        try {
            openSharedTask(source).use { scenario ->
                tapTaskAction(R.string.quick_task_calendar)
                fun field(text: String) = compose.onNode(hasText(text) and hasSetTextAction())
                waitForTaskText("$day 16:00")
                val prepared = runBlocking { store.library.first().receipts.single { it.source == source } }
                assertTrue(prepared.materialId != null)
                field("$day 16:00").performScrollTo().performTextReplacement("$day 12:00")
                waitForTaskText(context.getString(R.string.quick_task_calendar_end_after_start))
                compose.onNodeWithText(context.getString(R.string.quick_task_open_calendar)).assertIsNotEnabled()
                field("$day 12:00").performScrollTo().performTextReplacement("tomorrow evening")
                waitForTaskText(context.getString(R.string.quick_task_calendar_date_format))
                field("tomorrow evening").performScrollTo().performTextReplacement("$day 17:00")
                compose.onNodeWithText(context.getString(R.string.quick_task_open_calendar)).assertIsEnabled()

                field("Original hall").performScrollTo().performTextReplacement("Edited hall & foyer")
                tapTaskAction(R.string.quick_task_inbox_map)
                compose.waitUntil(10_000) { map.get() != null }
                assertEquals("geo:0,0?q=Edited%20hall%20%26%20foyer", map.get().dataString)

                tapTaskAction(R.string.quick_task_checklist)
                tapTaskAction(R.string.quick_task_save_list)
                scenario.recreate()
                waitForTaskText(context.getString(R.string.quick_task_edit_list))
                scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
                waitForTaskText("$day 17:00")
                waitForTaskText("Edited hall & foyer")
                tapTaskAction(R.string.quick_task_inbox_checklist)
                tapTaskAction(R.string.quick_task_inbox_calendar)
                waitForTaskText("$day 17:00")
                tapTaskAction(R.string.quick_task_save_draft)

                compose.waitUntil(10_000) {
                    runBlocking {
                        store.library.first().receipts.any { it.source == source && it.draft.endText == "$day 17:00" }
                    }
                }
                val receipts = runBlocking { store.library.first().receipts.filter { it.source == source } }
                assertEquals(setOf(QuickTaskAction.CALENDAR, QuickTaskAction.CHECKLIST), receipts.map { it.action }.toSet())
                assertEquals(2, receipts.size)
                assertEquals(1, receipts.map(QuickTaskReceipt::materialId).distinct().size)
                assertTrue(receipts.all { it.materialId != null })
            }
        } finally {
            instrumentation.removeMonitor(monitor)
            cleanSharedTask(source)
        }
    }

    @Test
    fun aSavedChecklistCanCreateItsCalendarAndBackReturnsToTheSameList() {
        val day = LocalDate.now().plusDays(5)
        val title = "Checklist before calendar ${System.nanoTime()}"
        val source = "$title\n$day 15:00\n- Bring gloves"
        try {
            openSharedTask(source).use { scenario ->
                tapTaskAction(R.string.quick_task_checklist)
                tapTaskAction(R.string.quick_task_save_list)
                tapTaskAction(R.string.quick_task_calendar)
                waitForTaskText("$day 15:00")
                scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
                waitForTaskText(context.getString(R.string.quick_task_edit_list))
                tapTaskAction(R.string.quick_task_inbox_calendar)
                waitForTaskText("$day 15:00")
                val receipts = runBlocking { store.library.first().receipts.filter { it.source == source } }
                assertEquals(2, receipts.size)
                assertEquals(1, receipts.map(QuickTaskReceipt::materialId).distinct().size)
                assertTrue(receipts.all { it.materialId != null })
            }
        } finally {
            cleanSharedTask(source)
        }
    }

    @Test
    fun calendarLaunchFailureKeepsTheEditedDraftOpen() {
        val day = LocalDate.now().plusDays(6)
        val title = "Calendar without handler ${System.nanoTime()}"
        val source = "$title\n$day 15:00\nLocation: Original hall"
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val attempted = AtomicBoolean(false)
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                if (intent.action == Intent.ACTION_INSERT && intent.data == CalendarContract.Events.CONTENT_URI) {
                    attempted.set(true)
                    throw ActivityNotFoundException()
                }
                return null
            }
        }
        instrumentation.addMonitor(monitor)
        try {
            openSharedTask(source).use {
                tapTaskAction(R.string.quick_task_calendar)
                waitForTaskText("Original hall")
                compose.onNode(hasText("Original hall") and hasSetTextAction())
                    .performScrollTo().performTextReplacement("New hall")
                val review = compose.onNodeWithText(context.getString(R.string.quick_task_open_calendar))
                review.performScrollTo().assertIsEnabled().performSemanticsAction(SemanticsActions.OnClick)
                compose.waitUntil(10_000) { attempted.get() }
                waitForTaskText(context.getString(R.string.quick_task_calendar_unavailable))
                compose.onNodeWithText(context.getString(R.string.quick_task_calendar_unavailable)).assertIsDisplayed()
                compose.onNodeWithText(context.getString(R.string.quick_task_open_calendar)).assertIsEnabled()
                val receipt = runBlocking { store.library.first().receipts.single { it.source == source } }
                assertEquals(QuickTaskStatus.REVIEW, receipt.status)
                assertEquals("New hall", receipt.draft.location)
            }
        } finally {
            instrumentation.removeMonitor(monitor)
            cleanSharedTask(source)
        }
    }

    @Test
    fun allowingNotificationsCompletesTheCalendarReminderAndItCanBeCancelled() {
        assumeTrue(
            "Run with quickTaskPermissionPromptFixture=true on a fresh notification permission prompt",
            InstrumentationRegistry.getArguments().getString("quickTaskPermissionPromptFixture") == "true",
        )
        check(Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) { "Notification permission prompts require API 33+" }
        assertFalse(NotificationManagerCompat.from(context).areNotificationsEnabled())
        val day = LocalDate.now().plusDays(4)
        val source = "Permission prompt fixture ${System.nanoTime()}\n$day 15:00"
        val alarmStore = ReminderStore(context)
        try {
            openSharedTask(source).use {
                tapTaskAction(R.string.quick_task_calendar)
                waitForTaskText(context.getString(R.string.quick_task_notifications_off))
                waitForTaskText(context.getString(R.string.quick_task_open_notification_settings))
                compose.onNodeWithText(context.getString(R.string.quick_task_set_reminder))
                    .performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
                val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
                val controllers = setOf("com.android.permissioncontroller", "com.google.android.permissioncontroller")
                val latest = SystemClock.uptimeMillis() + 10_000L
                var clicked = false
                while (!clicked && SystemClock.uptimeMillis() < latest) {
                    val root = automation.rootInActiveWindow
                    if (root != null && root.packageName?.toString().orEmpty() in controllers) {
                        val allow = controllers.firstNotNullOfOrNull { controller ->
                            root.findAccessibilityNodeInfosByViewId("$controller:id/permission_allow_button").singleOrNull()
                        }
                        clicked = allow?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
                    }
                    if (!clicked) SystemClock.sleep(50L)
                }
                assertTrue("The OS notification permission dialog appeared", clicked)
                compose.waitUntil(10_000) { NotificationManagerCompat.from(context).areNotificationsEnabled() }

                fun loadReceipt() = runBlocking { store.library.first().receipts.single { it.source == source } }
                compose.waitUntil(12_000) {
                    val receipt = loadReceipt()
                    receipt.reminderAt != null && alarmStore.get("quick-task-${receipt.id}")?.alarmLive == true
                }
                val armed = loadReceipt()
                assertEquals(armed.reminderAt, alarmStore.get("quick-task-${armed.id}")?.triggerAtMillis)
                assertEquals(1, alarmStore.list().count { it.id == "quick-task-${armed.id}" })
                tapTaskAction(R.string.quick_task_cancel_reminder)
                waitForTaskText(context.getString(R.string.quick_task_reminder_cancelled))
                assertEquals(null, alarmStore.get("quick-task-${armed.id}"))
                assertEquals(null, loadReceipt().reminderAt)
            }
        } finally {
            runBlocking {
                store.library.first().receipts.filter { it.source == source }
                    .forEach { QuickTaskPlatform(context).cancelReminder(it.id) }
            }
            cleanSharedTask(source)
        }
    }

    @Test
    fun aFailedScheduleShowsScheduleRetryAndCanBeCancelledWithoutSending() {
        val day = LocalDate.now().plusDays(4)
        val source = "Schedule failure fixture ${System.nanoTime()}\n$day 15:00"
        val clock = Clock.systemDefaultZone()
        val draft = QuickTaskDrafts.build(QuickTaskAction.CALENDAR, source, clock, null)
        val at = checkNotNull(draft.draft.start(clock)) - draft.reminderMinutes * 60_000L
        val receipt = draft.copy(reminderAt = at)
        val alarms = ReminderStore(context)
        val id = "quick-task-${receipt.id}"
        try {
            runBlocking { store.add(receipt) }
            alarms.add("Schedule failure fixture", "", at, id)
            alarms.markScheduleFailed(id, "fixture")
            val route = Intent(context, QuickTaskActivity::class.java)
                .putExtra(QuickTaskActivity.EXTRA_RECEIPT_ID, receipt.id)
            ActivityScenario.launch<QuickTaskActivity>(route).use {
                waitForTaskText(context.getString(R.string.quick_task_reminder_failed))
                waitForTaskText(context.getString(R.string.quick_task_retry_reminder_schedule))
                assertTrue(
                    compose.onAllNodesWithText(context.getString(R.string.quick_task_reminder_retry)).fetchSemanticsNodes().isEmpty(),
                )
                tapTaskAction(R.string.quick_task_cancel_reminder)
                waitForTaskText(context.getString(R.string.quick_task_reminder_cancelled))
                assertEquals(null, alarms.get(id))
            }
        } finally {
            runBlocking { QuickTaskPlatform(context).cancelReminder(receipt.id) }
            cleanSharedTask(source)
        }
    }

    @Test
    fun aFailedDeliveryCanBeRetriedFromTheReceipt() {
        assumeTrue("Enable notifications for reminder delivery", NotificationManagerCompat.from(context).areNotificationsEnabled())
        val day = LocalDate.now().plusDays(3)
        val source = "Delivery retry fixture ${System.nanoTime()}\n$day 15:00"
        val reminders = ReminderStore(context)
        val notifications = checkNotNull(context.getSystemService(NotificationManager::class.java))
        try {
            openSharedTask(source).use {
                tapTaskAction(R.string.quick_task_calendar)
                waitForTaskText("$day 15:00")
                val receipt = runBlocking { store.library.first().receipts.single { it.source == source } }
                val at = System.currentTimeMillis() - 5_000L
                val key = "quick-task-${receipt.id}"
                reminders.add("Delivery retry fixture", "", at, key)
                reminders.markScheduled(key, true, at - 60_000L)
                reminders.markDelivery(key, false, at)
                runBlocking { store.change(receipt.id) { it.copy(reminderAt = at) } }

                waitForTaskText(context.getString(R.string.quick_task_reminder_delivery_failed))
                compose.onNodeWithText(context.getString(R.string.quick_task_reminder_retry))
                    .performScrollTo().assertIsEnabled().performSemanticsAction(SemanticsActions.OnClick)
                compose.waitUntil(10_000) {
                    reminders.get(key)?.retainedDelivery == true && notifications.activeNotifications.any { it.id == key.hashCode() }
                }
                compose.waitUntil(10_000) {
                    compose.onAllNodesWithText(context.getString(R.string.quick_task_reminder_retry)).fetchSemanticsNodes().isEmpty()
                }
                assertEquals(1, notifications.activeNotifications.count { it.id == key.hashCode() })
            }
        } finally {
            runBlocking {
                store.library.first().receipts.filter { it.source == source }
                    .forEach { QuickTaskPlatform(context).cancelReminder(it.id) }
            }
            cleanSharedTask(source)
        }
    }

    private fun openSharedTask(source: String): ActivityScenario<QuickTaskActivity> = ActivityScenario.launch(
        Intent(context, QuickTaskActivity::class.java).setAction(Intent.ACTION_SEND)
            .setType("text/plain").putExtra(Intent.EXTRA_TEXT, source),
    )

    @Test
    fun savingATemplateAtCapacityKeepsTheNameAndCanBeRetried() {
        val prefix = "Template limit ${System.nanoTime()}"
        val requested = "$prefix custom"
        val source = "Prepare something for $prefix"
        val existing = runBlocking { store.library.first().templates.size }
        assumeTrue(existing < QuickTaskStore.MAX_TEMPLATES)
        val fixtures = mutableListOf<QuickTaskTemplate>()
        try {
            runBlocking {
                repeat(QuickTaskStore.MAX_TEMPLATES - existing) { index ->
                    fixtures += store.saveTemplate("$prefix $index", QuickTaskAction.CHECKLIST, QuickTaskTemplateOptions())
                }
            }
            openSharedTask(source).use {
                val checklist = context.getString(R.string.quick_task_checklist)
                compose.onNode(hasText(checklist) and hasClickAction()).performScrollTo().assertIsEnabled()
                    .performSemanticsAction(SemanticsActions.OnClick)
                tapTaskAction(R.string.quick_task_save_template)
                val initial = context.getString(R.string.quick_task_checklist)
                compose.onNode(hasText(initial) and hasSetTextAction()).performTextReplacement(requested)
                fun save() = compose.onNodeWithText(context.getString(R.string.quick_task_save))
                    .assertIsEnabled().performSemanticsAction(SemanticsActions.OnClick)
                save()
                waitForTaskText(context.getString(R.string.quick_task_template_full))
                compose.onNode(hasText(requested) and hasSetTextAction()).fetchSemanticsNode()
                runBlocking { store.removeTemplate(fixtures.last().id) }
                save()
                compose.waitUntil(12_000) { runBlocking { store.library.first().templates.any { it.name == requested } } }
            }
        } finally {
            runBlocking {
                store.library.first().templates.filter { it.name.startsWith(prefix) }.forEach { store.removeTemplate(it.id) }
            }
            cleanSharedTask(source)
        }
    }

    @Test
    fun templateImportKeepsTheNameAcrossRecreationAndAppliesTheSavedTemplate() {
        val name = "Imported fixture ${System.nanoTime()}"
        val options = QuickTaskTemplateOptions(QuickTaskMaterial.TEXT, showSource = true)
        val cache = File(context.cacheDir, "quick-task-share").apply { mkdirs() }
        val file = File.createTempFile("import-template-", QuickTaskTemplateFile.EXTENSION, cache)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                if (intent.action != Intent.ACTION_OPEN_DOCUMENT) return null
                return Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(uri))
            }
        }
        instrumentation.addMonitor(monitor)
        try {
            file.writeText(QuickTaskTemplateFile.encode(QuickTaskTemplate("fixture", "Local only", QuickTaskAction.CHECKLIST, options)))
            ActivityScenario.launch<QuickTaskActivity>(Intent(context, QuickTaskActivity::class.java)).use { scenario ->
                tapTaskAction(R.string.quick_task_import)
                waitForTaskText(context.getString(R.string.quick_task_import_use))
                val initial = context.getString(R.string.quick_task_checklist)
                compose.onNode(hasText(initial) and hasSetTextAction()).performTextReplacement(name)
                scenario.recreate()
                waitForTaskText(name)
                tapTaskAction(R.string.quick_task_import_use)
                waitForTaskText(context.getString(R.string.quick_task_using_template, name))
                assertEquals(options, runBlocking { store.library.first().templates.single { it.name == name }.options })
            }
        } finally {
            instrumentation.removeMonitor(monitor)
            runBlocking { store.library.first().templates.filter { it.name == name }.forEach { store.removeTemplate(it.id) } }
            file.delete()
        }
    }

    @Test
    fun desktopWidgetKeepsItsTemplateIdentityAcrossEditingUntilExplicitlyCleared() {
        assumeTrue(
            "Run on an isolated host with quickWidgetFixture=true",
            InstrumentationRegistry.getArguments().getString("quickWidgetFixture") == "true",
        )
        assumeTrue("Exact widget size options require API 31+", Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
        val source = "Material for widget ${System.nanoTime()}"
        val title = "Widget fixture ${System.nanoTime()}"
        val renamed = "Renamed $title"
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val manager = AppWidgetManager.getInstance(context)
        val provider = ComponentName(context, MuseQuickWidgetReceiver::class.java)
        val host = AppWidgetHost(context, 702_461)
        val originalLibrary = runBlocking { store.library.first() }
        val originalWidgetTemplate = originalLibrary.widgetTemplateId
        val newChat = context.getString(R.string.widget_new_session)
        val originalTitle = originalLibrary.templates.firstOrNull { it.id == originalWidgetTemplate }?.name ?: newChat
        check(originalLibrary.templates.size < QuickTaskStore.MAX_TEMPLATES) { "Widget fixture needs a free template slot" }
        val appWidgetId = host.allocateAppWidgetId()
        val view = AtomicReference<AppWidgetHostView>()
        var createdTemplateId: String? = null
        try {
            val template = runBlocking { store.saveTemplate(title, QuickTaskAction.CHECKLIST, QuickTaskTemplateOptions()) }
            createdTemplateId = template.id
            val automation = instrumentation.uiAutomation
            automation.adoptShellPermissionIdentity(Manifest.permission.BIND_APPWIDGET)
            try {
                assertTrue(manager.bindAppWidgetIdIfAllowed(appWidgetId, provider, widgetDimensions(320, 60)))
            } finally {
                automation.dropShellPermissionIdentity()
            }
            openSharedTask(source).use { scenario ->
                val screen = AtomicReference<QuickTaskActivity>()
                val launchIntent = AtomicReference<Intent>()
                scenario.onActivity { activity ->
                    screen.set(activity)
                    launchIntent.set(activity.intent)
                    host.startListening()
                    view.set(host.createView(activity, appWidgetId, checkNotNull(manager.getAppWidgetInfo(appWidgetId))))
                }
                try {
                    runBlocking { QuickTaskPlatform(context).updateWidget() }
                    awaitWidgetText(view, originalTitle)
                    waitForTaskText(title)
                    val addWidget = context.getString(R.string.quick_task_widget_add)
                    assertTrue(compose.onAllNodesWithText(addWidget).fetchSemanticsNodes().isEmpty())
                    tapTaskAction(R.string.quick_task_widget_use_template, template.id)
                    waitForTaskText(context.getString(R.string.quick_task_widget_template, title))
                    awaitWidgetText(view, title)
                    tapTaskAction(R.string.quick_task_edit_template, template.id)
                    val inDialog = hasAnyAncestor(isDialog())
                    compose.onNode(hasText(title) and hasSetTextAction() and inDialog).performTextReplacement(renamed)
                    compose.onNode(hasText(renamed) and hasSetTextAction() and inDialog).assertExists()
                    compose.onNode(hasText(context.getString(R.string.quick_task_save)) and inDialog)
                        .assertIsDisplayed().assertIsEnabled().performClick()
                    compose.waitUntil(12_000) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
                    waitForTaskText(context.getString(R.string.quick_task_widget_template, renamed))
                    awaitWidgetText(view, renamed)
                    assertEquals(template.id, runBlocking { store.library.first().widgetTemplateId })

                    val labels = listOf(
                        renamed,
                        newChat,
                        context.getString(R.string.widget_recent_sessions),
                        context.getString(R.string.widget_voice_input),
                    )
                    awaitWidgetLayout(view, labels, 320, 60, rows = 1)
                    manager.updateAppWidgetOptions(appWidgetId, widgetDimensions(220, 120))
                    awaitWidgetLayout(view, labels, 220, 120, rows = 2)

                    val inbox = hasText(context.getString(R.string.quick_task_inbox_title)) and hasClickAction()
                    compose.onNode(inbox).assertIsDisplayed().assertIsEnabled().performClick()
                    waitForTaskText(context.getString(R.string.quick_task_inbox_search))
                    instrumentation.runOnMainSync {
                        var button: View? = findWidgetText(checkNotNull(view.get()), renamed)
                        while (button != null && !button.hasOnClickListeners()) button = button.parent as? View
                        assertTrue(checkNotNull(button).performClick())
                    }
                    val activeLabel = context.getString(R.string.quick_task_using_template, renamed)
                    waitForTaskText(activeLabel)
                    waitForTaskText(source)
                    tapTaskAction(R.string.quick_task_exit_template)
                    assertTrue(compose.onAllNodesWithText(activeLabel).fetchSemanticsNodes().isEmpty())
                    waitForTaskText(source)

                    tapTaskAction(R.string.quick_task_widget_clear)
                    awaitWidgetText(view, newChat, absent = renamed)
                    assertEquals(null, runBlocking { store.library.first().widgetTemplateId })
                    tapTaskAction(R.string.quick_task_widget_use_template, template.id)
                    awaitWidgetText(view, renamed)
                    tapTaskAction(R.string.quick_task_remove, template.id)
                    waitForTaskText(context.getString(R.string.quick_task_remove_widget_template_body))
                    assertEquals(template.id, runBlocking { store.library.first().widgetTemplateId })
                    compose.onNode(hasText(context.getString(R.string.quick_task_remove)) and inDialog and hasClickAction())
                        .assertIsDisplayed().assertIsEnabled().performClick()
                    awaitWidgetText(view, newChat, absent = renamed)
                    assertTrue(runBlocking { store.library.first().templates.none { it.id == template.id } })
                } finally {
                    // ActivityScenario matches lifecycle events against the original launch intent.
                    instrumentation.runOnMainSync { screen.get().intent = launchIntent.get() }
                }
            }
        } finally {
            instrumentation.runOnMainSync {
                host.stopListening()
                host.deleteAppWidgetId(appWidgetId)
            }
            runBlocking {
                createdTemplateId?.let { store.removeTemplate(it) }
                store.setWidgetTemplate(originalWidgetTemplate)
            }
            cleanSharedTask(source)
        }
    }

    private fun widgetDimensions(width: Int, height: Int) = Bundle().apply {
        putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, width)
        putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, width)
        putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, height)
        putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, height)
        putParcelableArrayList(AppWidgetManager.OPTION_APPWIDGET_SIZES, arrayListOf(SizeF(width.toFloat(), height.toFloat())))
    }

    private fun awaitWidgetLayout(view: AtomicReference<AppWidgetHostView>, labels: List<String>, width: Int, height: Int, rows: Int) {
        var measured = emptyList<Rect>()
        awaitWidgetState({ "Expected ${labels.size} labels in $rows row(s) at ${width}x$height dp, measured $measured" }) {
            compose.runOnIdle {
                val root = checkNotNull(view.get())
                val density = root.resources.displayMetrics.density
                val widthPx = (width * density).toInt()
                val heightPx = (height * density).toInt()
                root.measure(
                    View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.EXACTLY),
                )
                root.layout(0, 0, widthPx, heightPx)
                val bounds = labels.mapNotNull { label ->
                    findWidgetText(root, label)?.let { text ->
                        Rect(0, 0, text.width, text.height).also { root.offsetDescendantRectToMyCoords(text, it) }
                    }
                }
                measured = bounds
                bounds.size == labels.size && bounds.all {
                    !it.isEmpty && it.left >= 0 && it.right <= widthPx &&
                        it.top >= 0 && it.bottom <= heightPx
                } &&
                    bounds.map { it.centerY() >= heightPx / 2 }.distinct().size == rows
            }
        }
    }

    private fun awaitWidgetText(view: AtomicReference<AppWidgetHostView>, label: String, absent: String? = null) {
        awaitWidgetState({ "Widget label did not refresh (clearing template: ${absent != null})" }) {
            compose.runOnIdle {
                view.get()?.let { root -> findWidgetText(root, label) != null && (absent == null || findWidgetText(root, absent) == null) } == true
            }
        }
    }

    private fun awaitWidgetState(description: () -> String, ready: () -> Boolean) {
        try {
            compose.waitUntil(12_000) { ready() }
        } catch (failure: ComposeTimeoutException) {
            throw AssertionError(description(), failure)
        }
    }

    private fun findWidgetText(node: View, label: String): View? = when {
        node.visibility != View.VISIBLE -> null
        node is TextView && node.text.toString() == label -> node
        node.contentDescription?.toString() == label -> node // Compact layouts use labeled icons.
        node is ViewGroup -> (0 until node.childCount).firstNotNullOfOrNull { findWidgetText(node.getChildAt(it), label) }
        else -> null
    }

    private fun waitForTaskText(text: String) {
        compose.waitUntil(12_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun tapTaskAction(resource: Int) {
        val text = context.getString(resource)
        waitForTaskText(text)
        compose.onNodeWithText(text).performScrollTo().performClick()
    }

    private fun tapTaskAction(resource: Int, templateId: String) {
        val label = context.getString(resource)
        val button = hasText(label) and hasAnyAncestor(hasTestTag("quick-task-template:$templateId"))
        awaitWidgetState({ "Template action unavailable: ${context.resources.getResourceEntryName(resource)}" }) {
            compose.onAllNodes(button and hasClickAction() and isEnabled()).fetchSemanticsNodes().size == 1
        }
        compose.onNode(button and hasClickAction()).performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
    }

    private fun cleanSharedTask(source: String) = runBlocking {
        val library = store.library.first()
        library.receipts.filter { it.source == source }.forEach { store.remove(it.id) }
        library.materials.filter { it.text == source }.forEach { store.removeMaterial(it.id) }
    }

    @Test
    fun templateAndResultExportsContainTheIntendedPayload() = runBlocking {
        val platform = QuickTaskPlatform(context)
        val template = QuickTaskTemplate("qa-share", "private title", QuickTaskAction.CALENDAR, QuickTaskTemplateOptions(showSource = true))
        val exported = platform.shareTemplate(template)
        val templateUri = checkNotNull(exported.clipData?.getItemAt(0)?.uri)
        val imported = platform.readTemplate(templateUri)
        assertEquals(template.action, imported.action)
        assertEquals(template.options, imported.options)
        val result = platform.shareResultCard("Calendar", "Sample outcome", "Full text attached.")
        val resultUri = checkNotNull(result.clipData?.getItemAt(0)?.uri)
        val image = context.contentResolver.openInputStream(resultUri)?.use { android.graphics.BitmapFactory.decodeStream(it) }
        assertTrue(image != null && image.width == 1_080)
        image?.recycle()
        assertEquals("Sample outcome", result.getStringExtra(Intent.EXTRA_TEXT))
        val calendar = platform.calendarEditor(QuickTaskDraft("Event"), 100, 200)
        assertEquals(Intent.ACTION_INSERT, calendar.action)
        assertEquals(200L, calendar.getLongExtra(CalendarContract.EXTRA_EVENT_END_TIME, 0))
    }

    @Test
    fun screenshotCanProduceAnOfflineCalendarDraft() = runBlocking {
        val image = Bitmap.createBitmap(1_080, 420, Bitmap.Config.ARGB_8888)
        val source = File.createTempFile("quick-task-poster-", ".png", context.cacheDir)
        try {
            val canvas = Canvas(image)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK
                textSize = 52f
            }
            canvas.drawColor(Color.WHITE)
            canvas.drawText("Weekend Workshop", 60f, 100f, paint)
            canvas.drawText("2042-05-06 14:00", 60f, 210f, paint)
            canvas.drawText("Location: Community Hall", 60f, 320f, paint)
            source.outputStream().use { assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", source)
            val read = QuickTaskPlatform(context).pickContent(uri)
            val draft = QuickTaskDrafts.build(QuickTaskAction.CALENDAR, read.text, Clock.systemUTC(), null).draft

            assertEquals(0, read.missing)
            assertEquals("Weekend Workshop", draft.title)
            assertEquals("2042-05-06 14:00", draft.whenText)
            assertEquals("Community Hall", draft.location)
        } finally {
            image.recycle()
            source.delete()
        }
    }

    @Test
    fun rememberedRuleIsReusedAndReminderRetryKeepsOneAlarm() = runBlocking {
        assumeTrue("Enable notifications for reminder delivery", NotificationManagerCompat.from(context).areNotificationsEnabled())
        val prior = store.library.first().calendarLead
        val platform = QuickTaskPlatform(context)
        val receipt = QuickTaskDrafts.build(QuickTaskAction.CALENDAR, "Weekend workshop", Clock.systemUTC(), 120)
        val reminderId = "quick-task-${receipt.id}"
        try {
            store.setCalendarLead(120)
            val next = QuickTaskDrafts.build(
                QuickTaskAction.CALENDAR,
                "New event",
                Clock.systemUTC(),
                QuickTaskStore(context).library.first().calendarLead,
            )
            assertTrue(next.savedRuleApplied)
            assertEquals(120, next.reminderMinutes)
            store.add(receipt)
            val at = System.currentTimeMillis() + 86_400_000L
            assertTrue(platform.scheduleReminder(receipt, at))
            assertTrue(platform.scheduleReminder(receipt, at))
            val scheduled = ReminderStore(context).list().filter { it.id == reminderId }.single()
            assertEquals(at, scheduled.triggerAtMillis)
            assertTrue(scheduled.alarmScheduledAt > 0)
        } finally {
            platform.cancelReminder(receipt.id)
            store.remove(receipt.id)
            store.setCalendarLead(prior)
        }
    }

    @Test
    fun androidCompilesTheFocusReaderAndRegistersIndependentAutomationTools() {
        val appId = context.packageName
        val dump = "mTopFocusedDisplayId=0\nmCurrentFocus=Window{7c8 u0 $appId/.MainActivity}"
        assertTrue(io.zer0.muse.automation.localadb.museFocusedWindow(dump, appId)?.contains(appId) == true)
        val registry = GlobalContext.get().get<io.zer0.muse.tools.ToolRegistry>()
        compose.waitUntil(30_000) {
            val names = registry.listTools().mapTo(mutableSetOf()) { it.name }
            "screen_muse_local_debug" in names && "ui_agent" in names
        }
    }

    @Test
    fun deliveredReminderStaysInItsReceiptAndCannotDeliverTwice() = runBlocking {
        assumeTrue("Enable notifications for reminder delivery", NotificationManagerCompat.from(context).areNotificationsEnabled())
        val receipt = QuickTaskDrafts.build(QuickTaskAction.CALENDAR, "Reminder QA", Clock.systemUTC(), null)
        val platform = QuickTaskPlatform(context)
        val alarms = ReminderStore(context)
        val key = "quick-task-${receipt.id}"
        val at = System.currentTimeMillis() + 86_400_000L
        try {
            store.add(receipt.copy(reminderAt = at))
            assertTrue(platform.scheduleReminder(receipt, at))
            assertTrue(!alarms.deliverScheduled(key, at - 60_000L))
            assertTrue(!alarms.deliverScheduled(key, at, now = at - 1))
            assertTrue(alarms.deliverScheduled(key, at, now = at))
            val delivered = checkNotNull(alarms.get(key))
            assertTrue(delivered.retainedDelivery)
            assertEquals(receipt.id, delivered.quickTaskId)
            assertTrue(!alarms.deliverScheduled(key, at, now = at))
            assertEquals(delivered, alarms.get(key))
        } finally {
            platform.cancelReminder(receipt.id)
            store.remove(receipt.id)
        }
    }

    @Test
    fun portableBackupRestoresTaskDataWithoutArmingImportedReminders() = runBlocking {
        assumeTrue(
            "Use disposableBackupFixture=true only on an isolated backup fixture",
            InstrumentationRegistry.getArguments().getString("disposableBackupFixture") == "true",
        )
        val backup = GlobalContext.get().get<BackupService>()
        val teamReviews = TeamReviewStore(context)
        val file = File.createTempFile("quick-task-backup-", ".ndjson", context.cacheDir)
        val source = "Backup receipt ${System.nanoTime()}"
        val receipt = QuickTaskDrafts.build(QuickTaskAction.CALENDAR, source, Clock.systemUTC(), null)
        val reminderAt = System.currentTimeMillis() + 86_400_000L
        val teamRun = "team-${System.nanoTime()}"
        val replies = listOf(TeamReplyExcerpt("member", "Review", "Check the date"))
        val comparison = TeamReplyComparison(
            listOf(
                TeamReplyComparison.Finding(
                    TeamReplyComparison.Kind.UNVERIFIED,
                    "Confirm the date",
                    listOf(TeamReplyComparison.Quote(1, "Check the date")),
                ),
            ),
        )
        val previousReviews = teamReviews.backupSnapshot()
        try {
            store.add(receipt.copy(reminderAt = reminderAt))
            store.saveTemplate(source, QuickTaskAction.CALENDAR, QuickTaskTemplateOptions())
            teamReviews.restoreSnapshot("{}")
            teamReviews.save("oldest", "first-source", comparison)
            delay(20)
            repeat(63) { number -> teamReviews.save("run-$number", "source-$number", comparison) }
            teamReviews.save(teamRun, "current-source", comparison)
            assertEquals(null, teamReviews.get("oldest", "first-source", replies))
            assertEquals(comparison, teamReviews.get("run-0", "source-0", replies))
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            backup.exportStreaming(context, uri)
            store.remove(receipt.id)
            store.library.first().templates.single { it.name == source }.let { store.removeTemplate(it.id) }
            teamReviews.restoreSnapshot("{}")
            backup.prepareImport(context, uri, null).use { prepared ->
                assertTrue(prepared.preview.counts.quickTaskReceipts > 0)
                assertTrue(prepared.preview.counts.quickTaskTemplates > 0)
                backup.importPrepared(context, prepared, BackupImportMode.OVERWRITE)
            }
            val restored = store.library.first()
            assertTrue(restored.templates.any { it.name == source })
            assertTrue(restored.receipts.single { it.id == receipt.id }.reminderNeedsReview)
            assertTrue(ReminderStore(context).get("quick-task-${receipt.id}") == null)
            assertEquals(comparison, teamReviews.get(teamRun, "current-source", replies))
            assertEquals(null, teamReviews.get(teamRun, "changed-source", replies))
        } finally {
            store.remove(receipt.id)
            store.library.first().templates.firstOrNull { it.name == source }?.let { store.removeTemplate(it.id) }
            teamReviews.restoreSnapshot(previousReviews)
            file.delete()
        }
    }
}
