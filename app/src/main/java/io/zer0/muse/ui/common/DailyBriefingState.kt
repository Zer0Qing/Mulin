package io.zer0.muse.ui.common

import android.content.Context
import android.content.res.Resources
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.memory.fact.FactDao
import io.zer0.memory.fact.FactEntity
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.todo.SessionTodoRepository
import io.zer0.muse.notification.MuseNotificationManager
import io.zer0.muse.notification.MuseNotificationTarget
import io.zer0.muse.schedule.DailySummaryService
import io.zer0.muse.schedule.DailySummaryWorker
import io.zer0.muse.schedule.GreetingHintGenerator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

private const val GREETING_NOTIFY_ID = 1010
private const val BRIEFING_CLOCK_REFRESH_MS = 30_000L
private val greetingCacheLock = Mutex()

@Composable
internal fun rememberDailyBriefing(
    sessionUpdatedAt: Long?,
    factDao: FactDao = koinInject(),
    settings: SettingsRepository = koinInject(),
    notificationManager: MuseNotificationManager = koinInject(),
    greetingHintGenerator: GreetingHintGenerator = koinInject(),
    dailySummaryService: DailySummaryService = koinInject(),
    todos: SessionTodoRepository = koinInject(),
): DailyBriefing {
    val context = LocalContext.current
    val resources = LocalResources.current
    val languageTag = LocalConfiguration.current.locales[0].toLanguageTag()
    var now by remember { mutableStateOf(LocalDateTime.now()) }
    LaunchedEffect(Unit) {
        while (isActive) {
            now = LocalDateTime.now()
            delay(BRIEFING_CLOCK_REFRESH_MS)
        }
    }
    val today = now.toLocalDate()
    val dailySummary by settings.dailySummaryFlow.collectAsStateWithLifecycle(initialValue = null)
    var facts by remember(today) { mutableStateOf(emptyList<FactEntity>()) }
    var generatedHint by remember(today, languageTag) { mutableStateOf<String?>(null) }
    var openTodoCount by remember(today) { mutableStateOf(0) }

    LaunchedEffect(today, now.hour, context, settings, dailySummaryService) {
        briefingOperation("Could not refresh the daily summary") {
            DailySummaryWorker.enqueueCatchUpIfDue(context, settings)
            withContext(Dispatchers.IO) { dailySummaryService.generateCurrentSlotIfDue() }
        }
    }
    LaunchedEffect(today, languageTag, factDao, todos) {
        openTodoCount = briefingOperation("Could not count open todos") { todos.countSessionsWithOpenItems() } ?: 0
        val currentFacts = briefingOperation("Could not read facts for the reminder") { factDao.getAll("main").take(100) }.orEmpty()
        facts = currentFacts
        greetingCacheLock.withLock {
            generatedHint = briefingOperation("Could not generate the greeting reminder") {
                val cachePrefix = GreetingHelper.hintCachePrefix(today, languageTag)
                val cached = settings.getGreetingHintCache()
                if (cached?.startsWith(cachePrefix) == true) {
                    GreetingHelper.compactGreetingText(
                        cached.removePrefix(cachePrefix),
                        GreetingHelper.PERSONALIZED_HINT_MAX_LENGTH,
                    )
                } else {
                    greetingHintGenerator.generate(currentFacts, resources)?.also { hint ->
                        settings.saveGreetingHintCache("$cachePrefix$hint")
                    }
                }
            }
            briefingOperation("Could not post the greeting reminder") {
                val hint = generatedHint ?: GreetingHelper.getMemoryHint(currentFacts, res = resources)
                val dateKey = today.toString()
                if (hint != null && dateKey != settings.getLastGreetingNotifyDate()) {
                    // Keep the daily marker paired with a notification already posted when the screen closes.
                    withContext(NonCancellable) {
                        notificationManager.notifyReminder(
                            title = resources.getStringArray(R.array.greeting_notify_titles).random(),
                            message = hint,
                            notificationId = GREETING_NOTIFY_ID,
                            target = MuseNotificationTarget.Home,
                        )
                        settings.saveLastGreetingNotifyDate(dateKey)
                    }
                }
            }
        }
    }

    val summary = dailySummary
    return remember(today, now.hour, resources, languageTag, sessionUpdatedAt, summary, generatedHint, facts, openTodoCount) {
        val dayStart = today.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        buildDailyBriefing(
            context = context,
            resources = resources,
            today = today,
            hour = now.hour,
            hasSessionToday = sessionUpdatedAt != null && sessionUpdatedAt >= dayStart,
            summaryText = summary?.text,
            summaryDate = summary?.date,
            reminder = generatedHint ?: GreetingHelper.getMemoryHint(facts, res = resources),
            todoReminder = GreetingHelper.getOpenTodoHint(openTodoCount, res = resources),
        )
    }
}

internal fun buildDailyBriefing(
    context: Context,
    resources: Resources,
    today: LocalDate,
    hour: Int,
    hasSessionToday: Boolean,
    summaryText: String?,
    summaryDate: String?,
    reminder: String?,
    todoReminder: String?,
): DailyBriefing {
    val greeting = GreetingHelper.getTimeGreeting(hour, resources)
    val summary = GreetingHelper.getDrawerSummaryHint(context, summaryText, summaryDate, today)
        ?.takeUnless { hasSessionToday && looksLikeEmptyDayHint(it) }
    val personalizedReminder = GreetingHelper.compactGreetingText(reminder, GreetingHelper.PERSONALIZED_HINT_MAX_LENGTH)
        ?.removePrefix(greeting)?.trimStart('，', ',', ' ')?.trim()
        ?.takeIf { it.isNotEmpty() && it != summary }
    return DailyBriefing(
        greeting = greeting,
        date = GreetingHelper.getDateLine(today, resources),
        dailySummaryHint = summary,
        reminder = personalizedReminder ?: todoReminder?.takeUnless { it == summary },
    )
}

private suspend fun <T> briefingOperation(action: String, block: suspend () -> T): T? = try {
    block()
} catch (error: CancellationException) {
    throw error
} catch (error: Exception) {
    Logger.w("DailyBriefing", action, error)
    null
}

private val EmptyDayMarkers = listOf(
    "\u4eca\u5929\u8fd8\u6ca1\u804a",
    "\u4eca\u5929\u8fd8\u6ca1\u6709",
    "\u60f3\u5230\u4ec0\u4e48\u968f\u65f6\u627e\u6211",
)

internal fun looksLikeEmptyDayHint(text: String): Boolean = EmptyDayMarkers.any { text.contains(it) }
