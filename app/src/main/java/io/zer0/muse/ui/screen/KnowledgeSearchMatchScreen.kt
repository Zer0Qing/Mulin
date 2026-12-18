package io.zer0.muse.ui.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.buildAnnotatedString
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.data.knowledge.KnowledgeDocDao
import io.zer0.muse.data.knowledge.KnowledgeLibraryMatchRow
import io.zer0.muse.rag.KnowledgeFolderBrowser
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.navigation.MuseTopBar
import io.zer0.muse.ui.common.state.MuseEmptyState
import io.zer0.muse.ui.common.state.MuseErrorStateBox
import io.zer0.muse.ui.common.state.MuseLoadingState
import io.zer0.muse.ui.common.surface.MusePageScaffold
import io.zer0.muse.ui.common.surface.museBottomBarInsets
import io.zer0.muse.ui.knowledge.Ui106StudyEvidence
import io.zer0.muse.ui.knowledge.citationPositionLabel
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseInlineTextStyles
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.statusColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import org.koin.compose.koinInject

private val QueryTermSeparator = Regex("""\s+""")

internal data class KnowledgeSearchPassage(
    val text: String,
    val locator: String?,
    val jumpKey: String? = null,
    val bodyOffset: Int? = null,
    val matchedRange: IntRange? = null,
)

internal data class KnowledgeSearchMatch(
    val id: String,
    val title: String,
    val path: String,
    val terms: List<String>,
    val passages: List<KnowledgeSearchPassage>,
)

internal fun KnowledgeDocDao.observeSearchMatches(
    query: String,
    documentId: String? = null,
    permittedIds: List<String>? = null,
): Flow<List<KnowledgeSearchMatch>> {
    val terms = query.split(QueryTermSeparator).filter(String::isNotBlank).distinct()
    if (terms.isEmpty()) return flowOf(emptyList())
    if (documentId != null) {
        if (permittedIds != null && documentId !in permittedIds) return flowOf(emptyList())
        return observeKnowledgeBodyMatches(documentId, terms)
    }
    return searchLibraryMatches(
        terms.joinToString(" "),
        documentId = null,
        restrictDocuments = permittedIds != null,
        permittedIds = permittedIds.orEmpty(),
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
}

@Composable
internal fun KnowledgeSearchMatchScreen(
    documentId: String,
    query: String,
    onBack: () -> Unit,
    onOpenDocument: () -> Unit,
    documents: KnowledgeDocDao = koinInject(),
    onOpenPassage: ((KnowledgeSearchPassage) -> Unit)? = null,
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
                actionText = stringResource(R.string.action_back),
                onAction = onBack,
                modifier = page,
            )
            else -> LazyColumn(
                modifier = page,
                contentPadding = PaddingValues(MuseSpacing.lg),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.lg),
            ) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                        if (match.path.isNotBlank()) {
                            Text(
                                match.path,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text(
                            highlightKnowledgeTerms(match.title.ifBlank { stringResource(R.string.knowledge_title) }, match.terms),
                            modifier = Modifier.semantics { heading() },
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            query.trim(),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        MuseCapsuleButton(
                            text = stringResource(R.string.search_knowledge_open_document),
                            onClick = onOpenDocument,
                            variant = IosCapsuleButtonVariant.Secondary,
                            leadingIcon = MuseIcons.bookOpen,
                            fillWidth = false,
                            modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
                            labelMaxLines = 2,
                        )
                    }
                }
                item {
                    Text(
                        stringResource(R.string.ui106_study_matching_passages, match.passages.size),
                        modifier = Modifier.semantics { heading() },
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
                items(match.passages, key = { it.jumpKey ?: it.text }) { passage ->
                    Ui106StudyEvidence {
                        citationPositionLabel(passage.locator)?.let { position ->
                            Text(
                                position,
                                modifier = Modifier.padding(bottom = MuseSpacing.xs),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        SelectionContainer {
                            Text(
                                highlightKnowledgeTerms(passage.text, match.terms, passage.matchedRange),
                                style = MaterialTheme.typography.bodyLarge,
                            )
                        }
                        if (onOpenPassage != null && passage.jumpKey != null) {
                            MuseCapsuleButton(
                                text = stringResource(R.string.ui106_reader_view_passage),
                                onClick = { onOpenPassage(passage) },
                                variant = IosCapsuleButtonVariant.Text,
                                fillWidth = false,
                                modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
                                labelMaxLines = 2,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun highlightKnowledgeTerms(text: String, terms: List<String>, hit: IntRange? = null): AnnotatedString {
    val highlight = MuseInlineTextStyles.strong.copy(background = MaterialTheme.statusColors.highlight)
    return remember(text, terms, hit, highlight) {
        buildAnnotatedString {
            append(text)
            if (hit != null && hit.first >= 0 && hit.last < text.length) {
                addStyle(highlight, hit.first, hit.last + 1)
                return@buildAnnotatedString
            }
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
