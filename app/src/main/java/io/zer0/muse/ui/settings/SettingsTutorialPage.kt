package io.zer0.muse.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.zer0.muse.R
import io.zer0.muse.ui.common.form.LinearScrollGesture
import io.zer0.muse.ui.common.form.MuseSearchField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseEmptyState
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.CardGroupScope
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.theme.MuseBreakpoints
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSettingsSizes
import io.zer0.muse.ui.theme.MuseSpacing

private const val TUTORIAL_TITLE_LINES = Int.MAX_VALUE
internal const val TUTORIAL_LIST_TAG = "tutorial-list"

@Composable
internal fun SettingsTutorialPage(onBack: () -> Unit, onOpenTopic: (TutorialTopic) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var expandedChapters by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    val searching = query.isNotBlank()
    val browseState = rememberLazyListState()
    val searchState = rememberLazyListState()
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val resources = LocalResources.current
    val configuration = LocalConfiguration.current
    val searchIndex = remember(resources, configuration) { tutorialSearchIndex(resources::getString) }
    val matches = remember(query, searchIndex) { searchIndex.matchingTopics(query) }

    val clearSearch: () -> Unit = {
        query = ""
        focus.clearFocus()
        keyboard?.hide()
    }
    val openTopic: (TutorialTopic) -> Unit = { topic ->
        focus.clearFocus()
        keyboard?.hide()
        onOpenTopic(topic)
    }
    val toggleChapter: (TutorialChapter) -> Unit = { chapter ->
        val name = chapter.name
        expandedChapters = ArrayList(
            if (name in expandedChapters) expandedChapters - name else expandedChapters + name,
        )
    }
    BackHandler(enabled = searching, onBack = clearSearch)

    SettingsSubPageScaffold(
        title = stringResource(R.string.settings_tutorial_title),
        onBack = if (searching) clearSearch else onBack,
        body = {
            Column(Modifier.fillMaxSize()) {
                MuseSearchField(
                    query = query,
                    onQueryChange = {
                        query = it
                        searchState.requestScrollToItem(0)
                    },
                    placeholder = stringResource(R.string.settings_tutorial_search_placeholder),
                    modifier = Modifier.padding(horizontal = MuseSettingsSizes.horizontalPadding),
                    onSearch = { keyboard?.hide() },
                )

                BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
                    val showRail = !searching && maxWidth >= MuseBreakpoints.MEDIUM_DP.dp
                    Row(Modifier.fillMaxSize()) {
                        LazyColumn(
                            state = if (searching) searchState else browseState,
                            modifier = Modifier.weight(1f).fillMaxHeight().testTag(TUTORIAL_LIST_TAG),
                            contentPadding = PaddingValues(
                                horizontal = MuseSettingsSizes.horizontalPadding,
                                vertical = MuseSettingsSizes.groupGap,
                            ),
                            verticalArrangement = Arrangement.spacedBy(MuseSettingsSizes.groupGap),
                        ) {
                            if (searching) {
                                tutorialResults(matches, openTopic)
                            } else {
                                tutorialDirectory(expandedChapters, toggleChapter, openTopic)
                            }
                        }
                        if (showRail) {
                            LinearScrollGesture(
                                listState = browseState,
                                modifier = Modifier.padding(end = MusePaddings.tightGap),
                            )
                        }
                    }
                }
            }
        },
    )
}

private fun LazyListScope.tutorialResults(matches: List<TutorialTopic>, onOpenTopic: (TutorialTopic) -> Unit) {
    if (matches.isEmpty()) {
        item("empty") {
            MuseEmptyState(
                icon = MuseIcons.search,
                title = stringResource(R.string.settings_tutorial_search_empty),
            )
        }
    } else {
        item("results") {
            CardGroup {
                matches.forEach { topic -> topicRow(topic, onOpenTopic) }
            }
        }
    }
}

private fun LazyListScope.tutorialDirectory(
    expandedChapters: List<String>,
    onToggleChapter: (TutorialChapter) -> Unit,
    onOpenTopic: (TutorialTopic) -> Unit,
) {
    item("start") {
        CardGroup(title = { Text(stringResource(TutorialChapter.START.titleRes)) }) {
            TutorialChapter.START.topics.forEach { topic -> topicRow(topic, onOpenTopic) }
        }
    }
    items(TutorialChapter.directory, key = { it.name }) { chapter ->
        val expanded = chapter.name in expandedChapters
        CardGroup {
            navigationItem(
                title = stringResource(chapter.titleRes),
                icon = chapter.icon,
                titleMaxLines = TUTORIAL_TITLE_LINES,
                expanded = expanded,
                onClick = { onToggleChapter(chapter) },
            )
            if (expanded) chapter.topics.forEach { topic -> topicRow(topic, onOpenTopic) }
        }
    }
}

@Composable
internal fun SettingsTutorialTopicPage(
    topic: TutorialTopic,
    onBack: () -> Unit,
    onOpen: (TutorialDestination) -> Unit,
) {
    val body = stringResource(topic.bodyRes)
    SettingsSubPageScaffold(title = stringResource(R.string.settings_tutorial_title), onBack = onBack) {
        item("topic") {
            CardGroup(title = {
                Text(
                    text = stringResource(topic.titleRes),
                    style = MaterialTheme.typography.titleLarge,
                )
            }) {
                content {
                    Column(
                        modifier = Modifier.padding(MusePaddings.cardInner),
                        verticalArrangement = Arrangement.spacedBy(MuseSpacing.md),
                    ) {
                        body.split("\n\n").forEach { paragraph ->
                            Text(text = paragraph, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
        }
        if (topic.destinations.isNotEmpty()) {
            item("destinations") {
                CardGroup {
                    topic.destinations.forEach { destination ->
                        navigationItem(
                            title = stringResource(destination.titleRes),
                            key = destination.name,
                            titleMaxLines = TUTORIAL_TITLE_LINES,
                            onClick = { onOpen(destination) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CardGroupScope.topicRow(topic: TutorialTopic, onOpenTopic: (TutorialTopic) -> Unit) {
    navigationItem(
        title = stringResource(topic.titleRes),
        key = topic.name,
        icon = topic.icon,
        titleMaxLines = TUTORIAL_TITLE_LINES,
        onClick = { onOpenTopic(topic) },
    )
}
