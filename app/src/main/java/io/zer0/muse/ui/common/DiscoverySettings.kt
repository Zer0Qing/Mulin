package io.zer0.muse.ui.common

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.muse.R
import io.zer0.muse.data.DiscoveryPrefs
import io.zer0.muse.data.discoveryChannels
import io.zer0.muse.schedule.DiscoverySources
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MusePropertyOptions
import io.zer0.muse.ui.common.form.MuseSlider
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.destructiveItem
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.common.surface.switchItem
import io.zer0.muse.ui.theme.MuseButtonSize
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSettingsSizes
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.bodyMediumStrong
import io.zer0.muse.ui.theme.labelLargeStrong
import io.zer0.muse.ui.theme.pill
import kotlin.math.roundToInt

private const val DISCOVERY_MAX_EXPLORATION = 60
private const val DISCOVERY_MIN_COUNT = 3
private const val DISCOVERY_MAX_COUNT = 6
private const val DISCOVERY_MAX_CUSTOM_SOURCES = 6
private const val DISCOVERY_MAX_URL_CHARS = 1_024

/**
 * 发现偏好整页内容。外层已提供顶栏与返回，这里只负责内部可滚动区域。
 * 所有改动都经 [onChange] 立即写回。
 */
@Composable
internal fun DiscoverySettings(
    prefs: DiscoveryPrefs,
    onChange: ((DiscoveryPrefs) -> DiscoveryPrefs) -> Unit,
    onInterests: () -> Unit,
) {
    var confirmingClear by rememberSaveable { mutableStateOf(false) }
    var feedUrl by rememberSaveable { mutableStateOf("") }
    var feedError by remember { mutableStateOf<Int?>(null) }
    val customFeeds = prefs.sources.filter { it !in discoveryChannels }
    val clearedMessage = stringResource(R.string.discover_cfg_clear_done)
    val unblockLabel = stringResource(R.string.discover_cfg_unblock)

    fun submitFeed() {
        val url = feedUrl.trim()
        if (url.isEmpty()) return
        val nextError = when {
            url in prefs.sources -> R.string.discover_cfg_custom_duplicate
            customFeeds.size >= DISCOVERY_MAX_CUSTOM_SOURCES -> R.string.discover_cfg_custom_limit
            !DiscoverySources.validFeed(url) -> R.string.discover_cfg_custom_invalid
            else -> null
        }
        feedError = nextError
        if (nextError == null) {
            onChange { it.copy(sources = it.sources + url, blockedSources = it.blockedSources - url) }
            feedUrl = ""
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = MuseSettingsSizes.horizontalPadding,
            end = MuseSettingsSizes.horizontalPadding,
            top = MuseSpacing.xs,
            bottom = MuseSpacing.xxxl,
        ),
        verticalArrangement = Arrangement.spacedBy(MuseSettingsSizes.groupGap),
    ) {
        item(key = "discover_cfg_taste") {
            CardGroup(
                title = { Text(stringResource(R.string.discover_cfg_section_taste)) },
                footer = { Text(stringResource(R.string.discover_cfg_explore_note)) },
            ) {
                content(key = "exploration") {
                    ExplorationBlock(prefs.exploration, onChange)
                }
                content(key = "count") {
                    CountBlock(prefs.count, onChange)
                }
            }
        }

        item(key = "discover_cfg_interests") {
            CardGroup {
                navigationItem(
                    key = "interests",
                    title = stringResource(R.string.discover_cfg_interests_title),
                    icon = MuseIcons.heart,
                    onClick = onInterests,
                )
            }
        }

        item(key = "discover_cfg_sources") {
            CardGroup(
                title = { Text(stringResource(R.string.discover_cfg_sources_title)) },
            ) {
                val failedLabel = stringResource(R.string.discover_cfg_source_failed)
                val blockedLabel = stringResource(R.string.discover_cfg_source_blocked)
                discoveryChannels.forEach { key ->
                    val blocked = key in prefs.blockedSources
                    val note = buildList {
                        if (key in prefs.failures) add(failedLabel)
                        if (blocked) add(blockedLabel)
                    }.joinToString(" · ").ifEmpty { null }
                    switchItem(
                        key = "source_$key",
                        title = channelLabel(key),
                        subtitle = note, // essential: 动态失败或屏蔽状态
                        checked = key in prefs.sources && !blocked,
                        onCheckedChange = { enabled ->
                            onChange { current ->
                                if (enabled) {
                                    current.copy(
                                        sources = current.sources + key,
                                        blockedSources = current.blockedSources - key,
                                    )
                                } else {
                                    current.copy(sources = current.sources - key)
                                }
                            }
                        },
                    )
                }
            }
        }

        item(key = "discover_cfg_custom_sources") {
            val failedLabel = stringResource(R.string.discover_cfg_source_failed)
            val customBlockedLabel = stringResource(R.string.discover_cfg_custom_blocked)
            CardGroup(
                title = { Text(stringResource(R.string.discover_cfg_custom_title)) },
            ) {
                if (customFeeds.isEmpty()) {
                    item(
                        key = "custom_empty",
                        headlineContent = {
                            Text(
                                text = stringResource(R.string.discover_cfg_custom_empty),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        },
                    )
                }
                customFeeds.forEach { url ->
                    val notes = buildList {
                        if (url in prefs.failures) add(failedLabel)
                        if (url in prefs.blockedSources) add(customBlockedLabel)
                    }
                    item(
                        key = "custom_$url",
                        headlineContent = {
                            Text(text = url, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        },
                        supportingContent = if (notes.isNotEmpty()) { // essential: 动态失败或屏蔽状态
                            { Text(notes.joinToString(" · ")) }
                        } else null,
                        trailingContent = {
                            MuseTactileButton(
                                icon = MuseIcons.trash,
                                onClick = {
                                    onChange { current ->
                                        current.copy(
                                            sources = current.sources - url,
                                            blockedSources = current.blockedSources - url,
                                            failures = current.failures - url,
                                        )
                                    }
                                },
                                contentDescription = stringResource(R.string.discover_cfg_custom_remove),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        },
                    )
                }
                content(key = "custom_input") {
                    val errorText = feedError?.let { stringResource(it) }
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(MusePaddings.cardInner),
                        verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                    ) {
                        MuseTextField(
                            value = feedUrl,
                            onValueChange = {
                                feedUrl = it.trim().take(DISCOVERY_MAX_URL_CHARS)
                                feedError = null
                            },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text(stringResource(R.string.discover_cfg_custom_url_label)) },
                            placeholder = { Text(stringResource(R.string.discover_cfg_custom_url_placeholder)) },
                            supportingText = {
                                Text(
                                    errorText ?: stringResource(
                                        R.string.discover_cfg_custom_count,
                                        customFeeds.size,
                                    ),
                                )
                            },
                            isError = feedError != null,
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Uri,
                                imeAction = ImeAction.Done,
                            ),
                            keyboardActions = KeyboardActions(onDone = { submitFeed() }),
                            singleLine = true,
                        )
                        MuseCapsuleButton(
                            text = stringResource(R.string.discover_cfg_custom_add),
                            onClick = { submitFeed() },
                            modifier = Modifier.align(Alignment.End).heightIn(min = MuseIconSizes.touchTarget),
                            enabled = feedUrl.isNotBlank(),
                            variant = IosCapsuleButtonVariant.Secondary,
                            fillWidth = false,
                            leadingIcon = MuseIcons.plus,
                            size = MuseButtonSize.Medium,
                        )
                    }
                }
            }
        }

        item(key = "discover_cfg_auto") {
            CardGroup(title = { Text(stringResource(R.string.discover_cfg_auto_title)) }) {
                switchItem(
                    key = "automatic",
                    title = stringResource(R.string.discover_cfg_auto_switch),
                    checked = prefs.automatic,
                    onCheckedChange = { enabled ->
                        onChange { it.copy(automatic = enabled) }
                    },
                )
                switchItem(
                    key = "wifi_only",
                    title = stringResource(R.string.discover_cfg_wifi_title),
                    checked = prefs.wifiOnly,
                    onCheckedChange = { enabled ->
                        onChange { it.copy(wifiOnly = enabled) }
                    },
                )
            }
        }

        item(key = "discover_cfg_commentary") {
            CardGroup(
                title = { Text(stringResource(R.string.discover_cfg_commentary_title)) },
                footer = { Text(stringResource(R.string.discover_cfg_commentary_note)) },
            ) {
                switchItem(
                    key = "commentary",
                    title = stringResource(R.string.discover_cfg_commentary_switch),
                    checked = prefs.commentary,
                    onCheckedChange = { enabled ->
                        onChange { it.copy(commentary = enabled) }
                    },
                )
            }
        }

        val blockedTopics = prefs.blockedTopics.filter { it.isNotBlank() }.sorted()
        if (blockedTopics.isNotEmpty()) {
            item(key = "discover_cfg_blocked_topics") {
                CardGroup(title = { Text(stringResource(R.string.discover_cfg_blocked_topics_title)) }) {
                    blockedTopics.forEach { topic ->
                        item(
                            key = "blocked_topic_$topic",
                            headlineContent = {
                                Text(text = topic, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            },
                            trailingContent = {
                                MuseCapsuleButton(
                                    text = unblockLabel,
                                    onClick = { onChange { it.copy(blockedTopics = it.blockedTopics - topic) } },
                                    variant = IosCapsuleButtonVariant.Secondary,
                                    size = MuseButtonSize.Compact,
                                    fillWidth = false,
                                    modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
                                )
                            },
                        )
                    }
                }
            }
        }

        val blockedSources = prefs.blockedSources.filter { it.isNotBlank() }.sorted()
        if (blockedSources.isNotEmpty()) {
            item(key = "discover_cfg_blocked_sources") {
                CardGroup(title = { Text(stringResource(R.string.discover_cfg_blocked_sources_title)) }) {
                    blockedSources.forEach { source ->
                        item(
                            key = "blocked_source_$source",
                            headlineContent = {
                                Text(
                                    text = if (source in discoveryChannels) channelLabel(source) else source,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            trailingContent = {
                                MuseCapsuleButton(
                                    text = unblockLabel,
                                    onClick = { onChange { it.copy(blockedSources = it.blockedSources - source) } },
                                    variant = IosCapsuleButtonVariant.Secondary,
                                    size = MuseButtonSize.Compact,
                                    fillWidth = false,
                                    modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
                                )
                            },
                        )
                    }
                }
            }
        }

        item(key = "discover_cfg_clear") {
            CardGroup(
                title = { Text(stringResource(R.string.discover_cfg_section_clear)) },
                footer = { Text(stringResource(R.string.discover_cfg_clear_subtitle)) },
            ) {
                destructiveItem(
                    key = "clear_preferences",
                    title = stringResource(R.string.discover_cfg_clear_title),
                    onClick = { confirmingClear = true },
                )
            }
        }
    }

    if (confirmingClear) {
        MuseDialog(
            onDismissRequest = { confirmingClear = false },
            title = stringResource(R.string.discover_cfg_clear_confirm_title),
            confirmText = stringResource(R.string.discover_cfg_clear_confirm),
            onConfirm = {
                confirmingClear = false
                onChange { it.copy(likes = emptyMap(), reduced = emptyMap(), history = emptyList(), seen = emptyList()) }
                MuseToast.show(clearedMessage)
            },
            destructive = true,
            content = { Text(stringResource(R.string.discover_cfg_clear_confirm_message)) },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ExplorationBlock(
    exploration: Int,
    onChange: ((DiscoveryPrefs) -> DiscoveryPrefs) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val value = exploration.coerceIn(0, DISCOVERY_MAX_EXPLORATION)
    val unfamiliar = value / 3
    val related = value - unfamiliar
    val familiar = 100 - value
    val exploreTitle = stringResource(R.string.discover_cfg_explore_title)
    val percentPattern = stringResource(R.string.discover_cfg_percent)
    val familiarLabel = stringResource(R.string.discover_cfg_familiar)
    val relatedLabel = stringResource(R.string.discover_cfg_related)
    val unfamiliarLabel = stringResource(R.string.discover_cfg_unfamiliar)
    val familiarColor = colors.onSurface
    val relatedColor = colors.onSurfaceVariant
    val unfamiliarColor = colors.outline
    val summary = listOf(
        "$familiarLabel ${percentPattern.format(familiar)}",
        "$relatedLabel ${percentPattern.format(related)}",
        "$unfamiliarLabel ${percentPattern.format(unfamiliar)}",
    ).joinToString(" · ")

    Column(
        modifier = Modifier.fillMaxWidth().padding(MusePaddings.cardInner),
        verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        ) {
            Text(
                text = exploreTitle,
                style = MaterialTheme.typography.titleSmall,
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = percentPattern.format(value),
                style = MaterialTheme.typography.labelLargeStrong,
                color = colors.primary,
                maxLines = 1,
            )
        }
        MuseSlider(
            value = value.toFloat(),
            onValueChange = { raw ->
                val next = raw.roundToInt().coerceIn(0, DISCOVERY_MAX_EXPLORATION)
                if (next != exploration) onChange { it.copy(exploration = next) }
            },
            modifier = Modifier.fillMaxWidth(),
            valueRange = 0f..DISCOVERY_MAX_EXPLORATION.toFloat(),
            steps = 5,
            showValueLabel = false,
            valueFormatter = { percentPattern.format(it.roundToInt()) },
            accessibilityLabel = exploreTitle,
            accessibilityValue = percentPattern.format(value),
        )
        ExplorationPreviewBar(
            familiar = familiar,
            related = related,
            unfamiliar = unfamiliar,
            familiarColor = familiarColor,
            relatedColor = relatedColor,
            unfamiliarColor = unfamiliarColor,
            summary = summary,
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
        ) {
            ShareLegend(familiarLabel, percentPattern.format(familiar), familiarColor)
            ShareLegend(relatedLabel, percentPattern.format(related), relatedColor)
            ShareLegend(unfamiliarLabel, percentPattern.format(unfamiliar), unfamiliarColor)
        }
    }
}

@Composable
private fun ExplorationPreviewBar(
    familiar: Int,
    related: Int,
    unfamiliar: Int,
    familiarColor: Color,
    relatedColor: Color,
    unfamiliarColor: Color,
    summary: String,
) {
    val colors = MaterialTheme.colorScheme
    val segments = listOf(
        familiar to familiarColor,
        related to relatedColor,
        unfamiliar to unfamiliarColor,
    ).filter { it.first > 0 }
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(MuseSpacing.sm)
            .clip(MuseShapes.pill)
            .background(colors.surfaceContainerHigh)
            .semantics { contentDescription = summary },
    ) {
        if (segments.isEmpty()) return@Canvas
        val gap = if (segments.size > 1) MuseSpacing.xxs.toPx() else 0f
        var start = 0f
        segments.forEachIndexed { index, (share, color) ->
            val rawWidth = if (index == segments.lastIndex) {
                size.width - start
            } else {
                size.width * share / 100f
            }
            val drawWidth = (if (index == segments.lastIndex) rawWidth else rawWidth - gap).coerceAtLeast(0f)
            if (drawWidth > 0f) {
                drawRect(
                    color = color,
                    topLeft = Offset(start, 0f),
                    size = Size(drawWidth, size.height),
                )
            }
            start += rawWidth
        }
    }
}

@Composable
private fun ShareLegend(label: String, percent: String, color: Color, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.smTight),
        ) {
            Box(Modifier.size(MuseSpacing.sm).clip(CircleShape).background(color))
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            text = percent,
            style = MaterialTheme.typography.bodyMediumStrong,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun CountBlock(
    count: Int,
    onChange: ((DiscoveryPrefs) -> DiscoveryPrefs) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val selected = count.coerceIn(DISCOVERY_MIN_COUNT, DISCOVERY_MAX_COUNT) - DISCOVERY_MIN_COUNT
    val title = stringResource(R.string.discover_cfg_count_title)
    val options = (DISCOVERY_MIN_COUNT..DISCOVERY_MAX_COUNT).map {
        stringResource(R.string.discover_cfg_count_option, it)
    }
    Column(
        modifier = Modifier.fillMaxWidth().padding(MusePaddings.cardInner),
        verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
    ) {
        Text(text = title, style = MaterialTheme.typography.titleSmall, color = colors.onSurface)
        MusePropertyOptions(
            title = title,
            options = options,
            selectedIndex = selected,
            onSelect = { index -> onChange { it.copy(count = index + DISCOVERY_MIN_COUNT) } },
        )
    }
}

@Composable
private fun channelLabel(key: String): String = when (key) {
    "culture" -> stringResource(R.string.discover_culture)
    "history" -> stringResource(R.string.discover_history)
    "tech" -> stringResource(R.string.discover_tech)
    "wiki" -> stringResource(R.string.discover_wiki)
    else -> key
}
