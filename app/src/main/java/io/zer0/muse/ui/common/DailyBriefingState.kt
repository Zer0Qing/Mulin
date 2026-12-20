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
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import io.zer0.common.Logger
import io.zer0.memory.fact.FactDao
import io.zer0.memory.fact.FactEntity
import io.zer0.muse.R
import io.zer0.muse.data.BriefingConversations
import io.zer0.muse.data.BriefingKind
import io.zer0.muse.data.DailyBriefingRecord
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.storedBody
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import io.zer0.muse.data.primaryLocale

private const val GREETING_NOTIFY_ID = 1010
private const val BRIEFING_CLOCK_REFRESH_MS = 30_000L
private val greetingCacheLock = Mutex()

internal class BriefingFeedRefresh(
    val memoryEnabled: Boolean?,
    val scheduleEnabled: Boolean?,
    val loading: Boolean,
    val failed: Boolean,
    val checked: Boolean,
    val retry: () -> Unit,
)

@Composable
internal fun rememberBriefingFeedRefresh(
    space: String?,
    settings: SettingsRepository,
    summaryService: DailySummaryService,
): BriefingFeedRefresh {
    val memoryEnabled by settings.memoryEnabledFlow.collectAsStateWithLifecycle(initialValue = null)
    val scheduleEnabled by settings.scheduleWorkEnabledFlow.collectAsStateWithLifecycle(initialValue = null)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var attempt by remember(space) { mutableStateOf(0) }
    val enabled = memoryEnabled == true && scheduleEnabled == true
    var loading by remember(space, enabled, attempt) { mutableStateOf(enabled) }
    var failed by remember(space, enabled, attempt) { mutableStateOf(false) }
    var checked by remember(space, enabled, attempt) { mutableStateOf(false) }
    LaunchedEffect(space, enabled, summaryService, lifecycle, attempt) {
        if (space == null || !enabled) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            loading = true
            failed = false
            checked = false
            try {
                summaryService.refreshLocalFeed()
                checked = attempt > 0
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Logger.w("DailyBriefing", "Could not load local feed items", error)
                failed = true
            } finally {
                loading = false
            }
        }
    }
    return BriefingFeedRefresh(
        memoryEnabled, scheduleEnabled, loading || memoryEnabled == null || scheduleEnabled == null, failed, checked,
    ) {
        if (enabled && space != null && !loading) {
            loading = true
            attempt++
        }
    }
}


@Composable
internal fun HomeBriefingCatchUp(settings: SettingsRepository) {
    val context = LocalContext.current.applicationContext
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(settings, owner, context) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            briefingOperation("Could not schedule a briefing") {
                catchUpHomeBriefing(settings) {
                    DailySummaryWorker.enqueueCatchUpIfDue(context, settings)
                }
            }
        }
    }
}

internal suspend fun catchUpHomeBriefing(settings: SettingsRepository, enqueue: suspend () -> Unit) {
    if (settings.scheduleWorkEnabledFlow.first()) enqueue()
}

internal suspend fun postGreetingOnce(settings: SettingsRepository, dateKey: String, post: () -> Boolean) {
    if (dateKey == settings.getLastGreetingNotifyDate()) return
    withContext(NonCancellable) {
        if (post()) settings.saveLastGreetingNotifyDate(dateKey)
    }
}

@Composable
internal fun rememberDailyBriefing(
    sessionUpdatedAt: Long?,
    factDao: FactDao = koinInject(),
    settings: SettingsRepository = koinInject(),
    notificationManager: MuseNotificationManager = koinInject(),
    greetingHintGenerator: GreetingHintGenerator = koinInject(),
    dailySummaryService: DailySummaryService = koinInject(),
    todos: SessionTodoRepository = koinInject(),
    conversations: BriefingConversations = koinInject(),
): DailyBriefing {
    val context = LocalContext.current
    val resources = LocalResources.current
    val languageTag = LocalConfiguration.current.primaryLocale().toLanguageTag()
    var now by remember { mutableStateOf(LocalDateTime.now()) }
    LaunchedEffect(Unit) {
        while (isActive) {
            now = LocalDateTime.now()
            delay(BRIEFING_CLOCK_REFRESH_MS)
        }
    }
    val today = now.toLocalDate()
    val archive by settings.dailyBriefingsForHomeFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val latest = archive.firstOrNull { it.date == today.toString() }
    val live = rememberBriefingContent(latest, conversations, includeImage = false) as? BriefingConversations.Content.Available
    val summary = latest?.briefingText(resources, live)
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
                if (hint != null) {
                    postGreetingOnce(settings, dateKey) {
                        notificationManager.notifyReminder(
                            title = resources.getStringArray(R.array.greeting_notify_titles).random(),
                            message = hint,
                            notificationId = GREETING_NOTIFY_ID,
                            target = MuseNotificationTarget.Home,
                        )
                    }
                }
            }
        }
    }

    return remember(today, now.hour, resources, languageTag, sessionUpdatedAt, latest, summary, generatedHint, facts, openTodoCount) {
        val dayStart = today.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        buildDailyBriefing(
            context = context,
            resources = resources,
            today = today,
            hour = now.hour,
            hasSessionToday = sessionUpdatedAt != null && sessionUpdatedAt >= dayStart,
            summaryText = summary,
            summaryDate = latest?.date,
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

@Composable
internal fun rememberBriefingContent(
    entry: DailyBriefingRecord?,
    conversations: BriefingConversations,
    includeImage: Boolean,
): BriefingConversations.Content? {
    val owner = LocalLifecycleOwner.current
    val source = entry?.takeIf { it.source != null }?.copy(read = false)
    var content by remember(source, includeImage, owner) {
        mutableStateOf<BriefingConversations.Content?>(null)
    }
    LaunchedEffect(source, includeImage, conversations, owner) {
        if (source == null) return@LaunchedEffect
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            try {
                conversations.observeContent(source, includeImage).collect { content = it }
            } finally {
                content = null
            }
        }
    }
    return content
}

internal fun DailyBriefingRecord.briefingText(resources: Resources, live: BriefingConversations.Content.Available?): String? {
    val stored = storedBody().takeIf { it.isNotBlank() }
    if (source == null) return stored
    val current = live ?: return null
    val excerpt = current.excerpt
    return when (kind) {
        BriefingKind.CONTENT -> current.article?.lead ?: stored.takeIf { excerpt.isNotBlank() }
            ?: excerpt.takeIf { it.isNotBlank() }
        BriefingKind.BEFORE_EVENT -> resources.getString(R.string.daily_briefing_before_event, excerpt)
        BriefingKind.AFTER_EVENT -> resources.getString(R.string.daily_briefing_after_event, excerpt)
        null -> stored
    }
}

@Composable
internal fun briefingStoryTitle(
    entry: DailyBriefingRecord,
    available: BriefingConversations.Content.Available?,
): String? = when {
    entry.source != null && available == null -> null
    available != null && entry.isFollowUp -> stringResource(R.string.ui106_daily_follow_ups)
    else -> available?.article?.title ?: available?.sourceTitle ?: stringResource(R.string.ui110_daily_recap_topic)
}
