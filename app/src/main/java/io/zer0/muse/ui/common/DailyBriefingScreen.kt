package io.zer0.muse.ui.common

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.data.BriefingConversations
import io.zer0.muse.data.DailyBriefingRecord
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.navigation.MuseTopBar
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.common.surface.MusePageScaffold
import io.zer0.muse.ui.common.surface.MuseSurface
import io.zer0.muse.ui.theme.MuseAlpha
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseElevation
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.accentColors
import io.zer0.muse.ui.theme.briefingSummary
import io.zer0.muse.ui.theme.drawerNavLabel
import io.zer0.muse.ui.theme.labelLargeStrong
import io.zer0.muse.ui.theme.labelMediumStrong
import io.zer0.muse.ui.theme.largeCard
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@Composable
internal fun DailyBriefingEntry(
    latestDate: String?,
    unread: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    inCard: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val unreadLabel = stringResource(R.string.daily_briefing_unread)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = MuseIconSizes.touchTarget)
            .then(if (inCard) Modifier else Modifier.clip(MuseShapes.small))
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { if (unread) stateDescription = unreadLabel }
            .padding(
                horizontal = if (inCard) MuseSpacing.lg else MuseSpacing.xs,
                vertical = if (inCard) MuseSpacing.md else MuseSpacing.smTight,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (inCard) MuseSpacing.sm else MuseSpacing.md),
    ) {
        Icon(
            imageVector = MuseIcons.fileText,
            contentDescription = null,
            tint = if (inCard && !unread) colors.onSurfaceVariant else colors.onSurface,
            modifier = Modifier.size(if (inCard) MuseIconSizes.iconSmall else MuseIconSizes.iconMedium),
        )
        Text(
            text = stringResource(R.string.daily_briefing_title),
            modifier = Modifier.weight(1f),
            style = if (inCard) MaterialTheme.typography.titleSmall else MaterialTheme.typography.drawerNavLabel,
            color = colors.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (latestDate != null) {
            Text(
                text = briefingDateLabel(latestDate, FormatStyle.SHORT),
                style = if (inCard) MaterialTheme.typography.labelMedium else MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant,
                maxLines = 1,
            )
        }
        if (unread) {
            Box(
                Modifier
                    .size(MuseSpacing.smTight)
                    .background(MaterialTheme.accentColors.accent, CircleShape),
            )
        }
        if (inCard) {
            Icon(
                imageVector = MuseIcons.chevronRight,
                contentDescription = null,
                tint = colors.onSurfaceVariant,
                modifier = Modifier.size(MuseIconSizes.iconSmallTiny),
            )
        }
    }
}

@Composable
internal fun DailyBriefingScreen(
    onBack: () -> Unit,
    onOpenSession: suspend (String) -> Boolean,
    settings: SettingsRepository = koinInject(),
    assistantRepository: AssistantRepository = koinInject(),
    conversations: BriefingConversations = koinInject(),
) {
    val colors = MaterialTheme.colorScheme
    val records by settings.dailyBriefingsFlow.collectAsStateWithLifecycle(initialValue = null)
    val assistants by assistantRepository.observeAll.collectAsStateWithLifecycle(initialValue = null)
    val scope = rememberCoroutineScope()
    val resources = LocalResources.current
    val title = stringResource(R.string.daily_briefing_title)
    val listState = rememberLazyListState()
    var busy by remember { mutableStateOf(false) }
    var choice by remember { mutableStateOf<DailyBriefingRecord?>(null) }
    val continueWith: (DailyBriefingRecord, String) -> Unit = { entry, assistantId ->
        if (!busy) {
            busy = true
            scope.launch {
                try {
                    val sessionId = conversations.continueWith(entry, assistantId, title)
                    if (sessionId == null && assistantRepository.getById(assistantId)?.enabled != true) {
                        choice = entry
                    } else if (sessionId == null || !onOpenSession(sessionId)) {
                        MuseToast.show(resources.getString(R.string.chat_open_session_failed))
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Logger.w("DailyBriefing", "Could not open a briefing conversation", error)
                    MuseToast.show(resources.getString(R.string.chat_open_session_failed))
                } finally {
                    busy = false
                }
            }
        }
    }
    LaunchedEffect(listState, settings) {
        snapshotFlow {
            listState.layoutInfo.visibleItemsInfo.mapNotNull { item ->
                (item.key as? String)?.takeUnless { it.startsWith("date:") }
            }.toSet()
        }.collect { visible ->
            io.zer0.common.resultOf { settings.markDailyBriefingsRead(visible) }
                .onError { _, error -> Logger.w("DailyBriefing", "Could not mark the viewed briefing as read", error) }
        }
    }

    MusePageScaffold(
        containerColor = colors.background,
        topBar = { MuseTopBar(title = title, onBack = onBack) },
    ) { insets ->
        val entries = records
        when {
            entries == null -> Box(Modifier.fillMaxSize().padding(insets), contentAlignment = Alignment.Center) {
                MuseSpinner()
            }
            entries.isEmpty() -> Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(insets)
                    .padding(MuseSpacing.xl),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                ) {
                    Icon(
                        imageVector = MuseIcons.fileText,
                        contentDescription = null,
                        tint = colors.onSurfaceVariant.copy(alpha = MuseAlpha.disabled),
                        modifier = Modifier.size(MuseIconSizes.iconLarge),
                    )
                    Text(
                        text = stringResource(R.string.daily_briefing_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
            else -> LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize().padding(insets),
                contentPadding = PaddingValues(horizontal = MusePaddings.screen, vertical = MuseSpacing.md),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            ) {
                for ((date, datedEntries) in entries.groupBy { it.date }) {
                    item(key = "date:$date") {
                        Text(
                            text = briefingDateLabel(date, FormatStyle.MEDIUM),
                            modifier = Modifier
                                .padding(top = MuseSpacing.sm, start = MuseSpacing.xs)
                                .semantics { heading() },
                            style = MaterialTheme.typography.labelMediumStrong,
                            color = colors.onSurfaceVariant,
                        )
                    }
                    items(datedEntries, key = { it.id }) { entry ->
                        BriefingMessage(entry, canContinue = !busy && assistants != null) {
                            val original = assistants.orEmpty().firstOrNull { it.id == entry.assistantId && it.enabled }
                            if (original == null) choice = entry else continueWith(entry, original.id)
                        }
                    }
                }
            }
        }
    }

    choice?.let { entry ->
        val available = assistants.orEmpty().filter { it.enabled }
        val message = when {
            available.isEmpty() -> R.string.daily_briefing_no_assistants
            entry.assistantId == null -> R.string.daily_briefing_unknown_assistant
            else -> R.string.daily_briefing_assistant_unavailable
        }
        MuseDialog(
            onDismissRequest = { choice = null },
            title = stringResource(R.string.daily_briefing_pick_assistant),
            onConfirm = null,
            dismissText = stringResource(R.string.common_cancel),
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                    Text(
                        text = stringResource(message),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant,
                    )
                    available.forEach { assistant ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = MuseIconSizes.touchTarget)
                                .clip(MuseShapes.medium)
                                .clickable(role = Role.Button) {
                                    choice = null
                                    continueWith(entry, assistant.id)
                                }
                                .padding(horizontal = MuseSpacing.sm, vertical = MuseSpacing.sm),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                        ) {
                            Text(
                                text = assistant.name,
                                style = MaterialTheme.typography.titleSmall,
                                color = colors.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Icon(
                                imageVector = MuseIcons.chevronRight,
                                contentDescription = null,
                                tint = colors.onSurfaceVariant,
                                modifier = Modifier.size(MuseIconSizes.iconSmallTiny),
                            )
                        }
                    }
                }
            },
        )
    }
}

@Composable
private fun BriefingMessage(entry: DailyBriefingRecord, canContinue: Boolean, onContinue: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val locale = LocalConfiguration.current.locales[0]
    val time = entry.time()?.format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale))
    val actionColor = if (canContinue) MaterialTheme.accentColors.accent else colors.onSurfaceVariant

    MuseSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = MuseShapes.largeCard,
        color = colors.surface,
        border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = MuseSpacing.lg, vertical = MuseSpacing.md),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                ) {
                    Text(
                        text = entry.assistantName ?: stringResource(R.string.daily_briefing_unknown_name),
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (time != null) {
                        Text(
                            text = time,
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                }
                SelectionContainer {
                    Text(
                        text = entry.text,
                        style = MaterialTheme.typography.briefingSummary,
                        color = colors.onSurface,
                    )
                }
            }
            MuseDivider(startIndent = MuseElevation.none)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = MuseIconSizes.touchTarget)
                    .clickable(enabled = canContinue, role = Role.Button, onClick = onContinue)
                    .padding(horizontal = MuseSpacing.lg, vertical = MuseSpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            ) {
                Text(
                    text = stringResource(R.string.daily_briefing_continue),
                    style = MaterialTheme.typography.labelLargeStrong,
                    color = actionColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = MuseIcons.arrowRight,
                    contentDescription = null,
                    tint = actionColor,
                    modifier = Modifier.size(MuseIconSizes.iconSmallTiny),
                )
            }
        }
    }
}

@Composable
private fun briefingDateLabel(date: String, style: FormatStyle): String =
    LocalDate.parse(date).format(DateTimeFormatter.ofLocalizedDate(style).withLocale(LocalConfiguration.current.locales[0]))
