package io.zer0.muse.ui.common

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.schedule.Ui107WebApproval
import io.zer0.muse.schedule.Ui107WebArticleState
import io.zer0.muse.schedule.Ui107WebFeed
import io.zer0.muse.schedule.Ui107WebLoadMoreResult
import io.zer0.muse.schedule.Ui107WebOutcome
import io.zer0.muse.schedule.Ui107WebScope
import io.zer0.muse.schedule.Ui107WebTopicState
import io.zer0.muse.schedule.Ui107WebUpdate
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseSelectionSheet
import io.zer0.muse.ui.common.form.MuseSwitch
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.common.surface.MuseSurface
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseButtonSize
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePageWidths
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.labelMediumStrong
import io.zer0.muse.ui.theme.largeCard
import io.zer0.muse.ui.theme.semiLarge
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import io.zer0.muse.data.primaryLocale

private data class WebConfirmation(val approval: Ui107WebApproval, val automatic: Boolean)

@Composable
internal fun Ui107WebTopicAction(spaceId: String, assistantId: String, topicId: String) {
    key(spaceId, assistantId, topicId) { WebTopicAction(Ui107WebScope(spaceId, assistantId, topicId)) }
}

@Composable
private fun WebTopicAction(topic: Ui107WebScope) {
    val context = LocalContext.current
    val feed = remember(context.applicationContext) { Ui107WebFeed.get(context) }
    val topicFlow = remember(feed, topic) { feed.observeTopic(topic) }
    val state by topicFlow.collectAsStateWithLifecycle(initialValue = Ui107WebTopicState())
    val scope = rememberCoroutineScope()
    var confirmation by remember(topic) { mutableStateOf<WebConfirmation?>(null) }
    var busy by remember(topic) { mutableStateOf(false) }
    var outcome by remember(topic) { mutableStateOf<Ui107WebOutcome?>(null) }
    if (!state.authorized) return

    fun runAction(hideSuccess: Boolean, action: suspend () -> Ui107WebOutcome) {
        if (busy) return
        busy = true
        outcome = null
        scope.launch {
            try {
                val result = action()
                outcome = result.takeUnless { hideSuccess && it == Ui107WebOutcome.UPDATED }
            } finally {
                busy = false
            }
        }
    }

    val approval = state.approval
    val colors = MaterialTheme.colorScheme
    MuseSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = MuseShapes.semiLarge,
        color = colors.surfaceContainer,
        border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(MuseSpacing.md),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        ) {
            if (approval != null) {
                MuseCapsuleButton(
                    text = stringResource(R.string.ui107_webfeed_check_now),
                    onClick = { confirmation = WebConfirmation(approval, automatic = false) },
                    enabled = !busy,
                    loading = busy,
                    variant = IosCapsuleButtonVariant.Secondary,
                    size = MuseButtonSize.Medium,
                    modifier = Modifier.fillMaxWidth().heightIn(min = MuseIconSizes.touchTarget),
                    labelMaxLines = 2,
                )
            } else {
                WebStatus(
                    stringResource(if (state.validQuery) R.string.ui107_webfeed_unavailable else R.string.ui107_webfeed_edit_words),
                )
            }
            val automaticLabel = stringResource(R.string.ui107_webfeed_automatic)
            val toggleAutomatic: ((Boolean) -> Unit)? = when {
                busy -> null
                state.automaticEnabled -> { _ -> runAction(hideSuccess = true) { feed.setAutomatic(topic, null) } }
                approval != null && state.automaticAvailable -> { _ -> confirmation = WebConfirmation(approval, automatic = true) }
                else -> null
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = MuseIconSizes.touchTarget)
                    .clip(MuseShapes.small)
                    .then(
                        if (toggleAutomatic != null) {
                            Modifier.toggleable(
                                value = state.automaticEnabled,
                                role = Role.Switch,
                                onValueChange = toggleAutomatic,
                            )
                        } else {
                            Modifier
                        },
                    ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            ) {
                Text(
                    automaticLabel,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                MuseSwitch(
                    checked = state.automaticEnabled,
                    onCheckedChange = null,
                    modifier = Modifier.clearAndSetSemantics {},
                )
            }
            if (state.hasAutomaticGrant && !state.automaticEnabled) {
                MuseCapsuleButton(
                    text = stringResource(R.string.ui107_webfeed_remove_automatic),
                    enabled = !busy,
                    onClick = { runAction(hideSuccess = true) { feed.setAutomatic(topic, null) } },
                    variant = IosCapsuleButtonVariant.Text,
                    size = MuseButtonSize.Medium,
                    modifier = Modifier.fillMaxWidth().heightIn(min = MuseIconSizes.touchTarget),
                    labelMaxLines = 2,
                )
            }
            if (busy) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                ) {
                    MuseSpinner(size = MuseIconSizes.iconSmall)
                    WebStatus(stringResource(R.string.ui107_webfeed_working))
                }
            }
            outcome?.let { WebStatus(stringResource(it.label())) }
        }
    }
    val pending = confirmation ?: return
    val matches = approval != null && approval.binding == pending.approval.binding && approval.grant == pending.approval.grant &&
        approval.config == pending.approval.config && approval.restoreGeneration == pending.approval.restoreGeneration
    if (!matches) return
    MuseDialog(
        title = stringResource(if (pending.automatic) R.string.ui107_webfeed_automatic else R.string.ui107_webfeed_check_now),
        onDismissRequest = { confirmation = null },
        confirmText = stringResource(if (pending.automatic) R.string.ui107_webfeed_enable else R.string.ui107_webfeed_check_now),
        confirmEnabled = !busy && (!pending.automatic || state.automaticAvailable),
        onConfirm = {
            confirmation = null
            runAction(hideSuccess = pending.automatic) {
                if (pending.automatic) feed.setAutomatic(topic, pending.approval) else feed.refresh(pending.approval)
            }
        },
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                Text(
                    stringResource(
                        R.string.ui107_webfeed_send,
                        pending.approval.provider.name,
                        pending.approval.provider.host,
                        pending.approval.query,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    stringResource(if (pending.automatic) R.string.ui107_webfeed_schedule_terms else R.string.ui107_webfeed_once_terms),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
    )
}

internal enum class Ui107WebLoadState { IDLE, LOADING, NO_MORE, FAILED }

@Composable
internal fun Ui107WebUpdates(
    spaceId: String,
    assistantId: String,
    onOpenArticle: ((Ui107WebUpdate) -> Unit)? = null,
) = Ui107WebUpdates(spaceId, listOf(assistantId), onOpenArticle)

@Composable
internal fun Ui107WebUpdates(
    spaceId: String,
    assistantIds: List<String>,
    onOpenArticle: ((Ui107WebUpdate) -> Unit)? = null,
) {
    key(spaceId, assistantIds) { WebUpdateList(spaceId, assistantIds, onOpenArticle) }
}

@Composable
private fun WebUpdateList(
    spaceId: String,
    assistantIds: List<String>,
    onOpenArticle: ((Ui107WebUpdate) -> Unit)?,
) {
    val context = LocalContext.current
    val feed = remember(context.applicationContext) { Ui107WebFeed.get(context) }
    val flow = remember(feed, spaceId, assistantIds) { feed.observeCached(spaceId, assistantIds) }
    val updates by flow.collectAsStateWithLifecycle(initialValue = emptyList())
    val scope = rememberCoroutineScope()
    var loadState by remember(spaceId, assistantIds) { mutableStateOf(Ui107WebLoadState.IDLE) }
    var inlineArticle by remember(spaceId, assistantIds) { mutableStateOf<Ui107WebUpdate?>(null) }

    fun triggerLoadMore() {
        if (loadState == Ui107WebLoadState.LOADING) return
        loadState = Ui107WebLoadState.LOADING
        scope.launch {
            loadState = when (feed.loadMore(spaceId, assistantIds)) {
                is Ui107WebLoadMoreResult.Loaded -> Ui107WebLoadState.IDLE
                Ui107WebLoadMoreResult.NoMore, Ui107WebLoadMoreResult.Unavailable -> Ui107WebLoadState.NO_MORE
                Ui107WebLoadMoreResult.RateLimited, Ui107WebLoadMoreResult.Failed -> Ui107WebLoadState.FAILED
            }
        }
    }

    if (updates.isEmpty()) return

    val locale = LocalConfiguration.current.primaryLocale()
    val date = remember(locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale) }
    val dateTime = remember(locale) { DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT).withLocale(locale) }
    val colors = MaterialTheme.colorScheme
    val visibleUpdates = remember(updates) { updates.mapNotNull { u -> u.url.toHttpUrlOrNull()?.host?.let { u to it } } }
    if (visibleUpdates.isEmpty()) return

    Column(
        modifier = Modifier.fillMaxWidth().padding(bottom = MuseSpacing.md),
        verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
    ) {
        Text(
            stringResource(R.string.ui107_webfeed_title),
            style = MaterialTheme.typography.labelMediumStrong,
            color = colors.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = MuseSpacing.xs).semantics { heading() },
        )
        MuseSurface(
            modifier = Modifier.fillMaxWidth(),
            shape = MuseShapes.largeCard,
            color = colors.surface,
            border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                visibleUpdates.forEachIndexed { index, (update, host) ->
                    val openInApp = {
                        if (onOpenArticle != null) onOpenArticle(update) else inlineArticle = update
                    }
                    if (index > 0) MuseDivider(startIndent = MuseSpacing.lg)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = MuseIconSizes.touchTarget)
                            .clickable(role = Role.Button, onClick = openInApp)
                            .padding(horizontal = MuseSpacing.lg, vertical = MuseSpacing.md),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.md),
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                        ) {
                            Text(
                                update.title,
                                style = MaterialTheme.typography.titleMedium,
                                color = colors.onSurface,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (update.excerpt.isNotBlank()) {
                                Text(
                                    update.excerpt,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.onSurfaceVariant,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Text(
                                stringResource(
                                    R.string.ui107_webfeed_source_dates,
                                    host,
                                    date.format(LocalDate.parse(update.publishedOn)),
                                    dateTime.format(Instant.ofEpochMilli(update.checkedAt).atZone(ZoneId.systemDefault())),
                                ),
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Icon(
                            imageVector = MuseIcons.chevronRight,
                            contentDescription = null,
                            tint = colors.onSurfaceVariant,
                            modifier = Modifier.size(MuseIconSizes.iconSmall),
                        )
                    }
                }
                MuseDivider(startIndent = 0.dp)
                Box(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = MuseSpacing.lg, vertical = MuseSpacing.sm),
                ) {
                    Ui107WebFeedFooter(
                        state = loadState,
                        onLoadMore = ::triggerLoadMore,
                    )
                }
            }
        }
    }

    inlineArticle?.let { article ->
        MuseSelectionSheet(
            title = article.title,
            onDismissRequest = { inlineArticle = null },
            maxHeightFraction = 0.9f,
            scrollContent = false,
        ) {
            Ui107WebArticleReader(
                update = article,
                spaceId = spaceId,
                assistantIds = assistantIds,
                onClose = { inlineArticle = null },
                showBackAction = false,
            )
        }
    }
}

@Composable
internal fun Ui107WebFeedFooter(
    state: Ui107WebLoadState,
    onLoadMore: () -> Unit,
) {
    when (state) {
        Ui107WebLoadState.IDLE -> MuseCapsuleButton(
            text = stringResource(R.string.ui107_webfeed_load_more),
            onClick = onLoadMore,
            variant = IosCapsuleButtonVariant.Secondary,
            size = MuseButtonSize.Medium,
            modifier = Modifier.fillMaxWidth().heightIn(min = MuseIconSizes.touchTarget),
            labelMaxLines = 1,
        )
        Ui107WebLoadState.LOADING -> Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = MuseIconSizes.touchTarget),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm, Alignment.CenterHorizontally),
        ) {
            MuseSpinner(size = MuseIconSizes.iconSmall)
            WebStatus(stringResource(R.string.ui107_webfeed_loading_more))
        }
        Ui107WebLoadState.NO_MORE -> Box(
            modifier = Modifier.fillMaxWidth().padding(vertical = MuseSpacing.xs),
            contentAlignment = Alignment.Center,
        ) {
            WebStatus(stringResource(R.string.ui107_webfeed_no_more))
        }
        Ui107WebLoadState.FAILED -> Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            WebStatus(stringResource(R.string.ui107_webfeed_load_more_failed))
            MuseCapsuleButton(
                text = stringResource(R.string.common_retry),
                onClick = onLoadMore,
                variant = IosCapsuleButtonVariant.Secondary,
                size = MuseButtonSize.Medium,
                modifier = Modifier.fillMaxWidth().heightIn(min = MuseIconSizes.touchTarget),
                labelMaxLines = 1,
            )
        }
    }
}

@Composable
internal fun Ui107WebArticleReader(
    update: Ui107WebUpdate,
    spaceId: String,
    assistantIds: List<String>,
    onClose: () -> Unit,
    loader: (suspend (Ui107WebUpdate) -> Ui107WebArticleState)? = null,
    canOpenExternal: (suspend (Ui107WebUpdate) -> Boolean)? = null,
    isStillAuthorized: Boolean? = null,
    showBackAction: Boolean = true,
) {
    val context = LocalContext.current
    val feed = remember(context.applicationContext, loader) { if (loader == null) Ui107WebFeed.get(context) else null }
    val cachedFlow = remember(feed, spaceId, assistantIds) { feed?.observeCached(spaceId, assistantIds) }
    val cachedUpdates by (cachedFlow?.collectAsStateWithLifecycle(initialValue = null)
        ?: remember { mutableStateOf<List<Ui107WebUpdate>?>(null) })
    val revoked = when {
        isStillAuthorized != null -> !isStillAuthorized
        cachedUpdates != null -> cachedUpdates.orEmpty().none {
            it.url == update.url && it.scope == update.scope && it.grant == update.grant
        }
        else -> false
    }

    var retryNonce by remember(update.url, update.grant) { mutableIntStateOf(0) }
    var state by remember(update.url, update.grant) { mutableStateOf<Ui107WebArticleState>(Ui107WebArticleState.Loading) }
    LaunchedEffect(update.url, update.grant, retryNonce, revoked) {
        if (revoked) {
            state = Ui107WebArticleState.Unavailable
            return@LaunchedEffect
        }
        state = Ui107WebArticleState.Loading
        state = if (loader != null) loader(update) else feed?.loadArticle(update) ?: Ui107WebArticleState.Unavailable
    }

    val uriHandler = LocalUriHandler.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    val host = update.url.toHttpUrlOrNull()?.host.orEmpty()

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            modifier = Modifier
                .widthIn(max = MusePageWidths.list)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(
                    horizontal = if (showBackAction) MusePaddings.screen else 0.dp,
                    vertical = MuseSpacing.md,
                ),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.md),
        ) {
            when (val current = state) {
                Ui107WebArticleState.Loading -> Column(
                    modifier = Modifier.fillMaxWidth().padding(vertical = MuseSpacing.xl),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                ) {
                    MuseSpinner()
                    WebStatus(stringResource(R.string.ui107_webfeed_reader_loading))
                }
                Ui107WebArticleState.Unavailable -> MuseSurface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MuseShapes.largeCard,
                    color = colors.surface,
                    border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(MuseSpacing.lg),
                        verticalArrangement = Arrangement.spacedBy(MuseSpacing.md),
                    ) {
                        Text(
                            stringResource(R.string.ui107_webfeed_reader_unavailable),
                            style = MaterialTheme.typography.bodyLarge,
                            color = colors.onSurfaceVariant,
                        )
                        if (!revoked) {
                            MuseCapsuleButton(
                                text = stringResource(R.string.common_retry),
                                onClick = { retryNonce++ },
                                variant = IosCapsuleButtonVariant.Secondary,
                                size = MuseButtonSize.Medium,
                                modifier = Modifier.fillMaxWidth().heightIn(min = MuseIconSizes.touchTarget),
                            )
                        }
                        if (showBackAction) {
                            MuseCapsuleButton(
                                text = stringResource(R.string.action_back),
                                onClick = onClose,
                                variant = IosCapsuleButtonVariant.Text,
                                size = MuseButtonSize.Medium,
                                modifier = Modifier.fillMaxWidth().heightIn(min = MuseIconSizes.touchTarget),
                            )
                        }
                    }
                }
                is Ui107WebArticleState.Ready -> {
                    val publishedLabel = if (update.publishedOn.isNotBlank()) {
                        briefingDateLabel(update.publishedOn, FormatStyle.LONG)
                    } else {
                        null
                    }
                    MuseSurface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = MuseShapes.largeCard,
                        color = colors.surface,
                        border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(MuseSpacing.lg),
                            verticalArrangement = Arrangement.spacedBy(MuseSpacing.md),
                        ) {
                            Text(
                                listOfNotNull(
                                    host.takeIf(String::isNotBlank),
                                    publishedLabel,
                                ).joinToString(" · "),
                                style = MaterialTheme.typography.labelLarge,
                                color = colors.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                current.title,
                                style = MaterialTheme.typography.headlineMedium,
                                color = colors.onSurface,
                                modifier = Modifier.semantics { heading() },
                            )
                            BriefingDoubleRule(strong = colors.onSurface, soft = colors.outlineVariant)
                            SelectionContainer {
                                Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.md)) {
                                    current.paragraphs.forEach { paragraph ->
                                        Text(
                                            text = paragraph,
                                            style = MaterialTheme.typography.bodyLarge,
                                            color = colors.onSurface,
                                        )
                                    }
                                }
                            }
                            BriefingRule(colors.outlineVariant)
                            MuseCapsuleButton(
                                text = stringResource(R.string.ui107_webfeed_open_source),
                                trailingIcon = MuseIcons.externalLink,
                                variant = IosCapsuleButtonVariant.Secondary,
                                size = MuseButtonSize.Medium,
                                modifier = Modifier.fillMaxWidth().heightIn(min = MuseIconSizes.touchTarget),
                                onClick = {
                                    scope.launch {
                                        val allowed = if (canOpenExternal != null) {
                                            canOpenExternal(update)
                                        } else {
                                            feed?.canOpen(update) == true
                                        }
                                        if (!allowed) {
                                            state = Ui107WebArticleState.Unavailable
                                            MuseToast.show(resources.getString(R.string.ui107_webfeed_source_unavailable))
                                            return@launch
                                        }
                                        try {
                                            uriHandler.openUri(update.url)
                                        } catch (_: IllegalArgumentException) {
                                            Logger.w("Ui107WebFeed", "No browser accepted the public source")
                                            MuseToast.show(resources.getString(R.string.ui107_webfeed_source_unavailable))
                                        }
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WebStatus(message: String) {
    Text(
        message,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

private fun Ui107WebOutcome.label(): Int = when (this) {
    Ui107WebOutcome.UPDATED -> R.string.ui107_webfeed_updated
    Ui107WebOutcome.NO_EVIDENCE -> R.string.ui107_webfeed_empty
    Ui107WebOutcome.ALREADY_CHECKED -> R.string.ui107_webfeed_already
    Ui107WebOutcome.DAILY_LIMIT -> R.string.ui107_webfeed_limit
    Ui107WebOutcome.UNAVAILABLE -> R.string.ui107_webfeed_unavailable
    Ui107WebOutcome.RATE_LIMITED -> R.string.ui107_webfeed_rate_limit
    Ui107WebOutcome.FAILED -> R.string.ui107_webfeed_failed
}
