package io.zer0.muse.ui.common

import android.icu.util.TimeZone
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.HomeSummaryRecord
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.devicecontext.CityReading
import io.zer0.muse.devicecontext.DeviceContextStore
import io.zer0.muse.tools.WeatherObservationClient
import io.zer0.muse.tools.WeatherResult
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.form.MuseDropdown
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.common.surface.MuseSurface
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.accentColors
import io.zer0.muse.ui.theme.briefingGreeting
import io.zer0.muse.ui.theme.briefingSummary
import io.zer0.muse.ui.theme.headlineMediumStrong
import io.zer0.muse.ui.theme.labelMediumStrong
import io.zer0.muse.ui.theme.labelSmallStrong
import io.zer0.muse.ui.theme.largeCard
import io.zer0.muse.ui.theme.pill
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import org.koin.compose.koinInject
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Date
import java.util.Locale
import android.icu.text.DateFormat as IcuDateFormat
import kotlin.math.roundToInt
import io.zer0.muse.data.primaryLocale

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HomeSummaryCard(
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    latestBriefingDate: String? = null,
    briefingUnread: Boolean = false,
    museClassicGreeting: Boolean = false,
    onOpenBriefing: (() -> Unit)? = null,
    settings: SettingsRepository = koinInject(),
    deviceContext: DeviceContextStore = koinInject(),
) {
    val resources = LocalResources.current
    val locale = LocalConfiguration.current.primaryLocale()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val storedRecords by settings.homeSummariesFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val briefings by settings.dailyBriefingsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val records = remember(storedRecords) { storedRecords.filter { it.text.isNotBlank() } }
    val unreadBriefingCount = remember(briefings, briefingUnread) {
        if (!briefingUnread) 0 else briefings.count { !it.read && it.placement == io.zer0.muse.data.BriefingPlacement.FEED }.coerceAtLeast(1)
    }
    val device by deviceContext.state.collectAsStateWithLifecycle()
    var now by remember { mutableStateOf(ZonedDateTime.now()) }
    LaunchedEffect(lifecycle, deviceContext) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                now = ZonedDateTime.now()
                deviceContext.clearExpiredCity()
                if (deviceContext.state.value.cityEnabled) {
                    deviceContext.refreshAuthorizedCityIfNeeded()
                }
                delay(5_000)
            }
        }
    }
    val today = now.toLocalDate()
    val visibleDate = records.firstOrNull()?.localTime(now.zone)?.toLocalDate()
    val visible = remember(records, visibleDate, now.zone) {
        records.filter { it.localTime(now.zone).toLocalDate() == visibleDate }
    }
    val hasEarlier = records.size > visible.size
    var showHistory by rememberSaveable(hasEarlier) { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme

    if (compact) {
        if (visible.isEmpty()) return
        MuseSurface(
            modifier = modifier
                .fillMaxWidth()
                .padding(bottom = MuseSpacing.md),
            shape = MuseShapes.large,
            color = colors.surfaceContainer,
            border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
        ) {
            HomeSummarySection(
                records = visible,
                hasEarlier = hasEarlier,
                locale = locale,
                zone = now.zone,
                showDate = visibleDate != today,
                compact = true,
                onShowHistory = { showHistory = true },
            )
        }
        if (hasEarlier && showHistory) HomeSummaryHistory(records, locale, now.zone) { showHistory = false }
        return
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = MuseSpacing.xs, bottom = MuseSpacing.md),
        verticalArrangement = Arrangement.spacedBy(MuseSpacing.md),
    ) {
        if (museClassicGreeting) {
            val isLateNight = GreetingHelper.isLateNightHour(now.hour)
            val greetingText = GreetingHelper.formatHomeGreeting(
                GreetingHelper.getTimeGreeting(now.hour, resources),
                isLateNight = isLateNight,
            )
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs)) {
                Text(
                    text = greetingText,
                    style = MaterialTheme.typography.headlineMediumStrong,
                    color = colors.onSurface,
                    maxLines = if (isLateNight) 1 else 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = GreetingHelper.getDateLine(today, resources),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        } else {
            val lunar = remember(today, now.zone, locale) { lunarDate(now, locale) }
            val weather = homeWeather(device.city.takeIf { device.cityEnabled }, locale, deviceContext)
            val isLateNight = GreetingHelper.isLateNightHour(now.hour)
            val greetingText = GreetingHelper.formatHomeGreeting(
                GreetingHelper.getTimeGreeting(now.hour, resources),
                isLateNight = isLateNight,
            )
            // 问候与日历直接落在画布底色上，保持轻盈留白，不再套一层外框卡片。
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = MuseSpacing.xs),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs),
                    maxLines = 2,
                ) {
                    Text(
                        text = GreetingHelper.getDateLine(today, resources),
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    MetaDot()
                    Text(
                        text = stringResource(R.string.home_summary_lunar, lunar),
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    AnimatedVisibility(
                        visible = weather != null,
                        enter = MuseMotion.scaleFadeEnter(MuseAnimation.FAST_MS),
                        exit = MuseMotion.fadeExit(MuseAnimation.FAST_MS),
                    ) {
                        weather?.let { current ->
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                MetaDot()
                                Text(
                                    text = stringResource(
                                        R.string.home_summary_weather,
                                        current.city,
                                        current.temperature,
                                    ),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = colors.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
                Text(
                    text = greetingText,
                    style = MaterialTheme.typography.briefingGreeting,
                    color = colors.onSurface,
                    maxLines = if (isLateNight) 1 else 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        if (visible.isNotEmpty()) {
            // 与顶部日期/农历/天气保持同一套轻盈裸字排版，直接落在画布底色上（位于「深夜了」下、「今日拾光」上）。
            HomeSummarySection(
                records = visible,
                hasEarlier = hasEarlier,
                locale = locale,
                zone = now.zone,
                showDate = visibleDate != today,
                compact = false,
                onShowHistory = { showHistory = true },
            )
        }
        if (onOpenBriefing != null) {
            BriefingCornerPeekCard(
                latestDate = latestBriefingDate,
                unreadCount = unreadBriefingCount,
                onClick = onOpenBriefing,
            )
        }
    }

    if (hasEarlier && showHistory) HomeSummaryHistory(records, locale, now.zone) { showHistory = false }
}

@Composable
private fun HomeSummarySection(
    records: List<HomeSummaryRecord>,
    hasEarlier: Boolean,
    locale: Locale,
    zone: ZoneId,
    showDate: Boolean,
    compact: Boolean,
    onShowHistory: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                horizontal = if (compact) MuseSpacing.md else MuseSpacing.xs,
                vertical = if (compact) MuseSpacing.mdTight else MuseSpacing.xxs,
            ),
        verticalArrangement = Arrangement.spacedBy(if (compact) MuseSpacing.md else MuseSpacing.xs),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.smTight),
        ) {
            if (!compact) {
                Box(
                    modifier = Modifier
                        .size(MuseSpacing.smTight)
                        .clip(CircleShape)
                        .background(MaterialTheme.accentColors.accent),
                )
            }
            Text(
                text = stringResource(R.string.home_summary_title),
                style = if (compact) MaterialTheme.typography.labelSmallStrong else MaterialTheme.typography.labelMediumStrong,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (records.any { it.thoughtId != null } && !compact) {
                Box(
                    modifier = Modifier
                        .clip(MuseShapes.pill)
                        .background(colors.surfaceContainerLow)
                        .border(MuseBorderWidth.hairline, colors.outlineVariant, MuseShapes.pill)
                        .padding(horizontal = MuseSpacing.smTight, vertical = MuseSpacing.xxs),
                ) {
                    Text(
                        text = stringResource(R.string.home_care_note_badge),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.accentColors.accent,
                        maxLines = 1,
                    )
                }
            }
            if (hasEarlier) {
                EarlierSummariesAction(onClick = onShowHistory)
            }
        }
        records.forEachIndexed { index, record ->
            if (index > 0) MuseDivider(startIndent = 0.dp)
            SelectionContainer {
                HomeSummaryItem(record, locale, zone, showDate = showDate)
            }
        }
    }
}

@Composable
private fun EarlierSummariesAction(onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .heightIn(min = MuseIconSizes.touchTarget)
            .clip(MuseShapes.small)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = MuseSpacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xxs),
    ) {
        Text(
            text = stringResource(R.string.agent_history_show_earlier),
            style = MaterialTheme.typography.labelSmall,
            color = colors.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Icon(
            imageVector = MuseIcons.chevronRight,
            contentDescription = null,
            tint = colors.onSurfaceVariant,
            modifier = Modifier.size(MuseIconSizes.iconTiny),
        )
    }
}

@Composable
private fun MetaDot() {
    Text(
        text = "·",
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.outline,
    )
}

@Composable
private fun HomeSummaryHistory(records: List<HomeSummaryRecord>, locale: Locale, zone: ZoneId, onClose: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    var selectedAssistantId by rememberSaveable { mutableStateOf("") }
    val assistants = remember(records) { records.distinctBy { it.assistantId }.map { it.assistantId to it.assistantName } }
    val assistantId = selectedAssistantId.takeIf { id -> assistants.any { it.first == id } }.orEmpty()
    val visible = remember(records, assistantId) { records.filter { assistantId.isEmpty() || it.assistantId == assistantId } }
    MuseBottomSheet(
        onDismissRequest = onClose,
        scrollContent = false,
        headerContent = { Text(stringResource(R.string.home_summary_title), style = MaterialTheme.typography.titleLarge) },
    ) {
        if (assistants.size > 1) {
            MuseDropdown(
                label = stringResource(R.string.home_summary_assistants),
                value = assistantId,
                options = listOf("" to stringResource(R.string.home_summary_all_assistants)) + assistants,
                onValueChange = { selectedAssistantId = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = MuseSpacing.sm),
            )
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
            items(visible, key = { it.id }) { record ->
                MuseSurface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MuseShapes.extraLarge,
                    color = colors.surfaceContainer,
                    border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
                ) {
                    Box(Modifier.padding(horizontal = MuseSpacing.lg, vertical = MuseSpacing.md)) {
                        SelectionContainer { HomeSummaryItem(record, locale, zone, showDate = true) }
                    }
                }
            }
        }
    }
}

@Composable
private fun HomeSummaryItem(record: HomeSummaryRecord, locale: Locale, zone: ZoneId, showDate: Boolean) {
    val time = remember(record.createdAt, locale, zone, showDate) {
        val format = if (showDate) {
            DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
        } else {
            DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)
        }
        format.withLocale(locale).format(record.localTime(zone))
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(MuseSpacing.smTight)) {
        Text(
            text = record.text,
            style = MaterialTheme.typography.briefingSummary,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = stringResource(R.string.home_summary_attribution, record.assistantName, time),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private fun HomeSummaryRecord.localTime(zone: ZoneId) = Instant.ofEpochMilli(createdAt).atZone(zone)

internal fun lunarDate(now: ZonedDateTime, locale: Locale): String {
    val lunarLocale = Locale.Builder().setLocale(locale).setUnicodeLocaleKeyword("ca", "chinese").build()
    val format = IcuDateFormat.getInstanceForSkeleton("MMMMd", lunarLocale)
    format.timeZone = TimeZone.getTimeZone(now.zone.id)
    return format.format(Date.from(now.toInstant()))
}

internal fun parseTemperatureCelsius(raw: String?): Int? {
    val cleaned = raw?.trim()?.takeIf(String::isNotEmpty) ?: return null
    val match = Regex("""^[+-]?\d+(?:\.\d+)?""").find(cleaned) ?: return null
    val numeric = match.value.toDoubleOrNull()?.takeIf { it.isFinite() } ?: return null
    return numeric.roundToInt()
}

private data class HomeWeather(val city: String, val temperature: Int)

@Composable
private fun homeWeather(city: CityReading?, locale: Locale, store: DeviceContextStore): HomeWeather? {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var weather by remember(city?.name, locale) { mutableStateOf<HomeWeather?>(null) }
    LaunchedEffect(lifecycle, city, locale, store) {
        if (city == null) {
            weather = null
            return@LaunchedEffect
        }
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive && store.authorizedCity() == city) {
                val result = resultOf { WeatherObservationClient.lookup(city.name, locale.language) }.getOrNull()
                val observation = (result as? WeatherResult.Available)?.weather
                val temperature = parseTemperatureCelsius(observation?.temperatureCelsius)
                if (store.authorizedCity() != city) {
                    weather = null
                    break
                }
                if (temperature != null) {
                    weather = HomeWeather(city.name, temperature)
                }
                delay(15 * 60_000L)
            }
            if (store.authorizedCity() != city) weather = null
        }
    }
    return weather?.takeIf { city != null && store.authorizedCity() == city }
}
