package io.zer0.muse.ui.screen

import io.zer0.muse.ui.theme.MuseInlineTextStyles
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.buildAnnotatedString
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.data.knowledge.KnowledgeDocDao
import io.zer0.muse.data.knowledge.KnowledgeLibraryMatchRow
import io.zer0.muse.rag.KnowledgeFolderBrowser
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.navigation.MuseTopBar
import io.zer0.muse.ui.common.state.MuseEmptyState
import io.zer0.muse.ui.common.state.MuseErrorStateBox
import io.zer0.muse.ui.common.state.MuseLoadingState
import io.zer0.muse.ui.common.surface.MusePageScaffold
import io.zer0.muse.ui.common.surface.museBottomBarInsets
import io.zer0.muse.ui.knowledge.citationPositionLabel
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.statusColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import org.koin.compose.koinInject

private val QueryTermSeparator = Regex("""\s+""")

internal data class KnowledgeSearchPassage(val text: String, val locator: String?)

internal data class KnowledgeSearchMatch(
    val id: String,
    val title: String,
    val path: String,
    val terms: List<String>,
    val passages: List<KnowledgeSearchPassage>,
)

internal fun KnowledgeDocDao.observeSearchMatches(query: String, documentId: String? = null) =
    searchLibraryMatches(
        query.split(QueryTermSeparator).filter(String::isNotBlank).distinct().joinToString(" "),
        documentId,
    ).map { rows ->
        rows.groupBy(KnowledgeLibraryMatchRow::id).values.map { matches ->
            val doc = matches.first()
            val folder = KnowledgeFolderBrowser.folderPath(doc.filePath, doc.metadataJson)
            val path = listOfNotNull(doc.libraryName, folder).filter(String::isNotBlank).joinToString(" / ")
            val passages = buildList<KnowledgeSearchPassage> {
                matches.forEach { match ->
                    if (match.excerpt.isNotBlank() &&
                        none { it.locator == match.locator && it.text.contains(match.term, ignoreCase = true) }
                    ) {
                        add(KnowledgeSearchPassage(match.excerpt, match.locator))
                    }
                }
            }
            KnowledgeSearchMatch(doc.id, doc.title, path, matches.map { it.term }, passages)
        }
    }

@Composable
internal fun KnowledgeSearchMatchScreen(
    documentId: String,
    query: String,
    onBack: () -> Unit,
    onOpenDocument: () -> Unit,
    documents: KnowledgeDocDao = koinInject(),
) {
    var retry by remember { mutableIntStateOf(0) }
    val matchingDocument = remember(documents, documentId, query, retry) {
        documents.observeSearchMatches(query, documentId)
            .map { it.singleOrNull() }
            .searchSource()
            .flowOn(Dispatchers.Default)
    }
    val result = key(documentId, query, retry) {
        matchingDocument.collectAsStateWithLifecycle(initialValue = null).value
    }
    val match = result?.getOrNull()

    MusePageScaffold(
        modifier = Modifier.museBottomBarInsets(),
        topBar = { MuseTopBar(stringResource(R.string.search_knowledge_match_title), onBack = onBack) },
    ) { padding ->
        val page = Modifier.fillMaxSize().padding(padding)
        when {
            result == null -> MuseLoadingState(modifier = page)
            result.isFailure -> MuseErrorStateBox(
                message = stringResource(R.string.common_load_failed),
                onRetry = { retry++ },
                modifier = page.padding(MuseSpacing.lg),
            )
            match == null -> MuseEmptyState(
                title = stringResource(R.string.search_knowledge_match_missing),
                modifier = page,
            )
            else -> LazyColumn(
                modifier = page,
                contentPadding = PaddingValues(MuseSpacing.lg),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.lg),
            ) {
                item {
                    Text(
                        highlightKnowledgeTerms(match.title.ifBlank { stringResource(R.string.knowledge_title) }, match.terms),
                        style = MaterialTheme.typography.headlineSmall,
                    )
                    if (match.path.isNotBlank()) {
                        Text(
                            match.path,
                            modifier = Modifier.padding(top = MuseSpacing.xs),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                items(match.passages) { passage ->
                    citationPositionLabel(passage.locator)?.let { position ->
                        Text(
                            position,
                            modifier = Modifier.padding(bottom = MuseSpacing.xs),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    SelectionContainer {
                        Text(highlightKnowledgeTerms(passage.text, match.terms), style = MaterialTheme.typography.bodyLarge)
                    }
                }
                item {
                    MuseCapsuleButton(
                        text = stringResource(R.string.search_knowledge_open_document),
                        onClick = onOpenDocument,
                        variant = IosCapsuleButtonVariant.Secondary,
                        fillWidth = false,
                    )
                }
            }
        }
    }
}

@Composable
internal fun highlightKnowledgeTerms(text: String, terms: List<String>): AnnotatedString {
    val highlight = MuseInlineTextStyles.strong.copy(background = MaterialTheme.statusColors.highlight)
    return remember(text, terms, highlight) {
        buildAnnotatedString {
            append(text)
            for (term in terms) {
                if (term.isEmpty()) continue
                var start = text.indexOf(term, ignoreCase = true)
                while (start >= 0) {
                    val end = start + term.length
                    addStyle(highlight, start, end)
                    start = text.indexOf(term, startIndex = end, ignoreCase = true)
                }
            }
        }
    }
}
