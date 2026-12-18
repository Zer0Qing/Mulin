package io.zer0.muse.ui.common

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.zer0.muse.R
import io.zer0.muse.data.DiscoveryPrefs
import io.zer0.muse.data.DiscoveryStory
import io.zer0.muse.schedule.DiscoveryResult
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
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
import io.zer0.muse.ui.theme.accentColors
import io.zer0.muse.ui.theme.headlineMediumStrong
import io.zer0.muse.ui.theme.largeCard
import io.zer0.muse.ui.theme.semiLarge
import io.zer0.muse.ui.theme.titleMediumStrong
import java.time.format.FormatStyle
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

@Composable
internal fun DiscoveryEdition(
    assistant: String,
    switch: (() -> Unit)?,
    items: List<DiscoveryStory>,
    prefs: DiscoveryPrefs,
    saved: Boolean,
    state: LazyListState,
    fetching: Boolean,
    result: DiscoveryResult?,
    configure: () -> Unit,
    toggleSaved: () -> Unit,
    refresh: () -> Unit,
    like: (DiscoveryStory) -> Unit,
    bookmark: (DiscoveryStory) -> Unit,
    open: (DiscoveryStory) -> Unit,
    menu: (DiscoveryStory) -> Unit,
    updates: @Composable () -> Unit,
) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            state = state,
            modifier = Modifier.widthIn(max = MusePageWidths.list).fillMaxSize(),
            contentPadding = PaddingValues(horizontal = MusePaddings.screen, vertical = MuseSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.md),
        ) {
            item(key = "masthead") {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = MuseIconSizes.touchTarget)
                            .clip(MuseShapes.small)
                            .then(if (switch == null) Modifier else Modifier.clickable(role = Role.Button, onClick = switch))
                            .padding(horizontal = MuseSpacing.xs),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                    ) {
                        Icon(MuseIcons.compass, null, Modifier.size(MuseIconSizes.iconMedium), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(
                            assistant,
                            Modifier.weight(1f, fill = false),
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (switch != null) {
                            Icon(
                                MuseIcons.chevronDown,
                                stringResource(R.string.discover_assistant),
                                Modifier.size(MuseIconSizes.iconSmall),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    DiscoveryButton(MuseIcons.bookmark, R.string.discover_later, saved, toggleSaved)
                    if (!saved && items.isNotEmpty()) {
                        if (fetching) Box(Modifier.size(MuseIconSizes.touchTarget), contentAlignment = Alignment.Center) { MuseSpinner() }
                        else DiscoveryButton(MuseIcons.refresh, R.string.discover_refresh, false, refresh)
                    }
                }
            }
            if (saved || items.isNotEmpty()) item(key = "label") {
                Text(
                    when {
                        saved -> stringResource(R.string.discover_later)
                        prefs.day.isBlank() -> stringResource(R.string.discover_new)
                        else -> stringResource(R.string.discover_issue, briefingDateLabel(prefs.day, FormatStyle.MEDIUM), items.size)
                    },
                    modifier = Modifier.semantics { heading() }, style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val message = when (result) {
                DiscoveryResult.FAILED -> R.string.discover_offline
                DiscoveryResult.UNAVAILABLE -> R.string.discover_blocked
                DiscoveryResult.NO_NEW -> R.string.discover_no_news
                DiscoveryResult.EMPTY -> R.string.discover_none
                DiscoveryResult.PARTIAL -> R.string.discover_partial
                DiscoveryResult.BUSY -> R.string.discover_busy
                DiscoveryResult.NO_NOTE -> R.string.discover_plain
                DiscoveryResult.UPDATED, null -> null
            }
            if (!saved && message != null) item(key = "status") {
                val colors = MaterialTheme.colorScheme
                MuseSurface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MuseShapes.semiLarge,
                    color = colors.surfaceContainer,
                    border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
                ) {
                    Text(
                        stringResource(message),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = MuseSpacing.md, vertical = MuseSpacing.sm),
                    )
                }
            }
            if (items.isEmpty()) item(key = "cover") {
                if (saved) {
                    val colors = MaterialTheme.colorScheme
                    MuseSurface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = MuseShapes.largeCard,
                        color = colors.surface,
                        border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(MuseSpacing.xl),
                            verticalArrangement = Arrangement.spacedBy(MuseSpacing.md),
                        ) {
                            Text(
                                stringResource(R.string.discover_no_saved),
                                style = MaterialTheme.typography.bodyLarge,
                                color = colors.onSurfaceVariant,
                            )
                            MuseCapsuleButton(
                                text = stringResource(R.string.discover_back),
                                onClick = toggleSaved,
                                variant = IosCapsuleButtonVariant.Secondary,
                                size = MuseButtonSize.Medium,
                                modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
                            )
                        }
                    }
                } else DiscoveryCover(fetching, refresh, configure)
            }
            itemsIndexed(items, key = { _, story -> story.id }) { index, story ->
                DiscoveryArticle(
                    story, featured = index == 0 && !saved, liked = story.id in prefs.likes,
                    saved = prefs.saved.any { it.id == story.id },
                    like = { like(story) }, bookmark = { bookmark(story) }, open = { open(story) }, menu = { menu(story) },
                )
            }
            if (!saved) item(key = "updates") { updates() }
        }
    }
}

@Composable
private fun DiscoveryCover(fetching: Boolean, refresh: () -> Unit, configure: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    MuseSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = MuseShapes.largeCard,
        color = colors.surface,
        border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(MuseSpacing.xl),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.md),
        ) {
            DiscoveryLandscape()
            Text(stringResource(R.string.discover_cover), style = MaterialTheme.typography.headlineMediumStrong)
            Text(stringResource(R.string.discover_intro), style = MaterialTheme.typography.bodyLarge, color = colors.onSurfaceVariant)
            Spacer(Modifier.height(MuseSpacing.xs))
            MuseCapsuleButton(
                text = stringResource(if (fetching) R.string.discover_load else R.string.discover_fetch),
                onClick = refresh,
                enabled = !fetching,
                loading = fetching,
                trailingIcon = MuseIcons.arrowRight,
                modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
            )
            MuseCapsuleButton(
                text = stringResource(R.string.discover_sources),
                onClick = configure,
                variant = IosCapsuleButtonVariant.Secondary,
                size = MuseButtonSize.Medium,
                modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
            )
            Text(stringResource(R.string.discover_fetch_help), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
    }
}

/** Layered ink ridges leave a quiet sky for the small sun, at any screen width. */
@Composable
private fun DiscoveryLandscape() {
    val colors = MaterialTheme.colorScheme
    val ink = colors.onSurface
    val sun = MaterialTheme.accentColors.accent
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(MuseIconSizes.iconEmpty + MuseSpacing.xxxl)
            .clip(MuseShapes.semiLarge)
            .background(colors.surfaceContainerLow)
            .border(MuseBorderWidth.hairline, colors.outlineVariant, MuseShapes.semiLarge)
            .clearAndSetSemantics { hideFromAccessibility() },
    ) {
        val w = size.width
        val h = size.height
        drawCircle(sun, h * .126f, Offset(w * .71f, h * .26f))
        repeat(3) { layer ->
            val y = h * (.46f + .16f * layer)
            val path = Path().apply {
                moveTo(0f, y)
                cubicTo(w * .22f, y - h * (.5f - .39f * layer), w * .32f, y + h * .42f, w * .58f, y + h * .04f)
                cubicTo(w * .74f, y - h * .15f, w * .86f, y + h * (.23f - layer * .22f), w, y - h * .12f)
            }
            drawPath(path, ink.copy(alpha = .3f), style = Stroke(width = h * .006f))
            path.lineTo(w, h)
            path.lineTo(0f, h)
            path.close()
            drawPath(path, ink.copy(alpha = .05f + layer * .045f))
        }
    }
}

@Composable
private fun DiscoveryArticle(
    story: DiscoveryStory, featured: Boolean, liked: Boolean, saved: Boolean,
    like: () -> Unit, bookmark: () -> Unit, open: () -> Unit, menu: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    val source = when (story.source) {
        "culture" -> stringResource(R.string.discover_culture)
        "history" -> stringResource(R.string.discover_history)
        "tech" -> stringResource(R.string.discover_tech)
        "wiki" -> stringResource(R.string.discover_wiki)
        else -> story.source.toHttpUrlOrNull()?.host.orEmpty()
    }
    MuseSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = MuseShapes.largeCard,
        color = colors.surface,
        border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = MuseSpacing.lg, vertical = MuseSpacing.md),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        ) {
            Column(
                Modifier.fillMaxWidth().clip(MuseShapes.small).clickable(role = Role.Button, onClick = open)
                    .padding(vertical = MuseSpacing.xs),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.md),
            ) {
                Text(
                    listOf(source, story.published).filter(String::isNotBlank).joinToString("  ·  "),
                    color = colors.onSurfaceVariant,
                    style = type.labelMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    story.title,
                    Modifier.semantics { heading() },
                    style = if (featured) type.headlineMediumStrong else type.titleMediumStrong,
                )
                if (story.excerpt.isNotBlank() && story.excerpt != story.title) {
                    Text(story.excerpt, style = if (featured) type.bodyLarge else type.bodyMedium, color = colors.onSurfaceVariant)
                }
                if (story.note.isNotBlank()) {
                    val ruleColor = colors.outlineVariant
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .drawBehind {
                                val barWidth = MuseSpacing.xxs.toPx()
                                drawLine(
                                    color = ruleColor,
                                    start = Offset(barWidth / 2f, 0f),
                                    end = Offset(barWidth / 2f, size.height),
                                    strokeWidth = barWidth,
                                )
                            }
                            .padding(start = MuseSpacing.md, top = MuseSpacing.xxs, bottom = MuseSpacing.xxs),
                        verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                    ) {
                        Text(stringResource(R.string.discover_ai), style = type.labelMedium, color = colors.onSurfaceVariant)
                        Text(story.note, style = type.bodyMedium, color = colors.onSurface.copy(alpha = 0.85f))
                    }
                }
            }
            MuseDivider(startIndent = 0.dp)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = MuseIconSizes.touchTarget)
                        .clip(MuseShapes.small)
                        .clickable(role = Role.Button, onClick = open)
                        .padding(horizontal = MuseSpacing.xs),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Text(
                        stringResource(R.string.discover_read),
                        style = type.labelLarge,
                        color = colors.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                DiscoveryButton(MuseIcons.heart, if (liked) R.string.discover_liked else R.string.discover_like, liked, like)
                DiscoveryButton(MuseIcons.bookmark, if (saved) R.string.discover_saved else R.string.discover_save, saved, bookmark)
                DiscoveryButton(MuseIcons.moreHorizontal, R.string.discover_other, false, menu)
            }
        }
    }
}

@Composable
private fun DiscoveryButton(icon: ImageVector, label: Int, active: Boolean, action: () -> Unit) {
    val accent = MaterialTheme.accentColors.accent
    Box(
        Modifier.size(MuseIconSizes.touchTarget).clip(CircleShape).semantics { selected = active }
            .clickable(role = Role.Button, onClick = action), contentAlignment = Alignment.Center,
    ) {
        if (active) Box(Modifier.size(MuseSpacing.xxxl).background(accent.copy(alpha = .14f), CircleShape))
        Icon(icon, stringResource(label), Modifier.size(MuseIconSizes.iconMedium),
            tint = if (active) accent else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
