package io.zer0.muse.ui.knowledge

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.data.knowledge.KnowledgeDocDao
import io.zer0.muse.ui.common.form.MuseSearchField
import io.zer0.muse.ui.common.navigation.MuseTopBar
import io.zer0.muse.ui.common.state.MuseEmptyState
import io.zer0.muse.ui.common.state.MuseErrorStateBox
import io.zer0.muse.ui.common.state.MuseLoadingState
import io.zer0.muse.ui.common.surface.MusePageScaffold
import io.zer0.muse.ui.screen.observeSearchMatches
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private sealed interface KnowledgeBodySearchState {
    data object Loading : KnowledgeBodySearchState
    data object Failed : KnowledgeBodySearchState
    data class Ready(
        val passages: List<Ui106ReaderMatch>,
        val path: String = "",
        val outsidePreview: Boolean = false,
    ) : KnowledgeBodySearchState
}

@Composable
internal fun KnowledgeReaderBodySearch(
    documentId: String,
    title: String,
    dao: KnowledgeDocDao,
    query: String,
    onQueryChange: (String) -> Unit,
    onBack: () -> Unit,
) {
    Ui106ReaderBodySearch(documentId, title, dao, query, onQueryChange, onBack, onOpenPassage = null)
}

@Composable
internal fun Ui106ReaderBodySearch(
    documentId: String,
    title: String,
    dao: KnowledgeDocDao,
    query: String,
    onQueryChange: (String) -> Unit,
    onBack: () -> Unit,
    onOpenPassage: ((Ui106ReaderMatch) -> Unit)?,
    reading: KnowledgeReaderText? = null,
) {
    val terms = query.trim()
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val close = {
        focusManager.clearFocus()
        keyboard?.hide()
        onBack()
    }
    var retry by remember(documentId, terms) { mutableIntStateOf(0) }
    BackHandler(onBack = close)
    MusePageScaffold(
        modifier = Modifier.navigationBarsPadding().imePadding(),
        topBar = { MuseTopBar(stringResource(R.string.ux89_knowledge_search_body), onBack = close) },
    ) { insets ->
        Column(Modifier.fillMaxSize().padding(insets)) {
            Text(
                title,
                modifier = Modifier.padding(horizontal = MusePaddings.screen),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            MuseSearchField(
                query = query,
                onQueryChange = onQueryChange,
                placeholder = stringResource(R.string.ux89_knowledge_search_keywords),
                modifier = Modifier.padding(horizontal = MusePaddings.screen, vertical = MuseSpacing.sm),
                minHeight = MusePaddings.touchTarget,
            )
            if (terms.isNotEmpty()) {
                key(documentId, terms, retry, reading) {
                    val result by produceState<KnowledgeBodySearchState>(KnowledgeBodySearchState.Loading, dao) {
                        delay(250)
                        try {
                            val local = reading?.let { text -> withContext(Dispatchers.Default) { text.search(terms) } }.orEmpty()
                            if (local.isNotEmpty()) {
                                value = KnowledgeBodySearchState.Ready(local)
                            } else {
                                dao.observeSearchMatches(terms, documentId = documentId).collect { matches ->
                                    val match = matches.singleOrNull()
                                    val passages = match?.passages.orEmpty().mapNotNull { passage ->
                                        if (reading == null) {
                                            Ui106ReaderMatch(passage, match?.terms.orEmpty())
                                        } else {
                                            reading.locateMatch(passage)?.first?.let { offset ->
                                                Ui106ReaderMatch(passage, match?.terms.orEmpty(), offset)
                                            }
                                        }
                                    }
                                    value = KnowledgeBodySearchState.Ready(
                                        passages = passages,
                                        path = match?.path.orEmpty(),
                                        outsidePreview = reading != null && passages.isEmpty() && !match?.passages.isNullOrEmpty(),
                                    )
                                }
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            Logger.w("KnowledgeReader", "Could not search this document", error)
                            value = KnowledgeBodySearchState.Failed
                        }
                    }
                    when (val current = result) {
                        KnowledgeBodySearchState.Loading -> MuseLoadingState()
                        KnowledgeBodySearchState.Failed -> MuseErrorStateBox(
                            message = stringResource(R.string.ux89_knowledge_search_failed),
                            onRetry = { retry++ },
                        )
                        is KnowledgeBodySearchState.Ready -> {
                            if (current.passages.isEmpty()) {
                                val label = if (current.outsidePreview) {
                                    R.string.ui107_reader_position_unavailable
                                } else {
                                    R.string.ux89_knowledge_search_empty
                                }
                                MuseEmptyState(title = stringResource(label))
                            } else {
                                Ui106ReaderBodyMatches(current, onOpenPassage?.let { open ->
                                    { selected ->
                                        focusManager.clearFocus()
                                        keyboard?.hide()
                                        open(selected)
                                    }
                                })
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Ui106ReaderBodyMatches(match: KnowledgeBodySearchState.Ready, onOpenPassage: ((Ui106ReaderMatch) -> Unit)?) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = MusePaddings.screen, vertical = MuseSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(MuseSpacing.md),
    ) {
        if (match.path.isNotBlank()) {
            item {
                Text(match.path, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        items(match.passages) { selected ->
            val position = citationPositionLabel(selected.passage.locator) ?: stringResource(R.string.ux89_knowledge_body_excerpt)
            Column(Modifier.fillMaxWidth()) {
                Ui106ReaderPassage(position, selected.passage, selected.terms)
                if (onOpenPassage != null) {
                    Ui106ReaderTextAction(
                        label = stringResource(R.string.ui106_reader_view_passage),
                        onClick = { onOpenPassage(selected) },
                    )
                }
            }
        }
    }
}
