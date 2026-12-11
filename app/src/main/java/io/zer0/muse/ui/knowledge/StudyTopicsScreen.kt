package io.zer0.muse.ui.knowledge

import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.ai.ChatService
import io.zer0.ai.core.RagCitation
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.knowledge.StudySourceListRow
import io.zer0.muse.data.knowledge.KnowledgeStudyTopicEntity
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.knowledge.study.StudyGeneration
import io.zer0.muse.knowledge.study.StudyReviewCard
import io.zer0.muse.knowledge.study.StudySourceContext
import io.zer0.muse.knowledge.study.StudyTopicAvailability
import io.zer0.muse.knowledge.study.StudyTopicDetail
import io.zer0.muse.knowledge.study.StudyTopicStore
import io.zer0.muse.knowledge.study.generateStudyDraft
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseCheckbox
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.navigation.MuseTopBar
import io.zer0.muse.ui.common.state.MuseLoadingState
import io.zer0.muse.ui.common.state.MuseErrorStateBox
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.common.surface.MusePageScaffold
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import java.util.UUID

private sealed interface StudyLoad<out T> {
    data object Loading : StudyLoad<Nothing>
    data object Failed : StudyLoad<Nothing>
    data class Ready<T>(val value: T) : StudyLoad<T>
}

private data class StudyCatalog(val topics: List<KnowledgeStudyTopicEntity>, val sources: List<StudySourceListRow>)

private fun <T> Flow<T>.withStudyLoadState(): Flow<StudyLoad<T>> = map<T, StudyLoad<T>> { StudyLoad.Ready(it) }
    .onStart { emit(StudyLoad.Loading) }
    .catch { error ->
        Logger.w("StudyTopic", "Could not load study data (${error.javaClass.simpleName})")
        emit(StudyLoad.Failed)
    }

@Composable
internal fun StudyTopicsScreen(
    kbId: String,
    onBack: () -> Unit,
    onOpenDocument: (String) -> Unit,
    database: MuseDb = koinInject(),
    settings: SettingsRepository = koinInject(),
    chat: ChatService = koinInject(),
    requestDraft: suspend (StudyGeneration, String) -> String? = { generation, language ->
        settings.getSelectedModel()?.let { generateStudyDraft(chat, it, generation, language) }
    },
) {
    val store = remember(database) { StudyTopicStore(database) }
    val libraryName by remember(database, kbId) { database.knowledgeBaseDao().observeName(kbId) }.collectAsStateWithLifecycle(null)
    var retry by remember(kbId) { mutableLongStateOf(0) }
    val catalog by remember(store, kbId, retry) {
        combine(store.observeTopics(kbId), store.observeSources(kbId), ::StudyCatalog).withStudyLoadState()
    }.collectAsStateWithLifecycle(StudyLoad.Loading)
    val ready = (catalog as? StudyLoad.Ready)?.value
    val sourceState = when (val current = catalog) {
        StudyLoad.Loading -> StudyLoad.Loading
        StudyLoad.Failed -> StudyLoad.Failed
        is StudyLoad.Ready -> StudyLoad.Ready(current.value.sources)
    }
    var selected by rememberSaveable(kbId) { mutableStateOf<String?>(null) }
    var creating by rememberSaveable(kbId) { mutableStateOf(false) }
    if (creating) {
        val requestId = rememberSaveable(kbId) { UUID.randomUUID().toString() }
        StudyTopicEditor(
            initial = null,
            sourceState = sourceState,
            onRetrySources = { retry++ },
            onSave = { title, ids, _ ->
                selected = store.create(kbId, title, ids, requestId)
                true
            },
            onDismiss = { creating = false },
        )
        return
    }
    val topicId = selected
    if (topicId != null) {
        key(topicId) {
            StudyTopicPage(topicId, sourceState, { retry++ }, store, requestDraft, { selected = null }, onOpenDocument)
        }
    } else {
        MusePageScaffold(
            topBar = {
                val title = libraryName?.let { stringResource(R.string.study_topics_in_library, it) }
                    ?: stringResource(R.string.study_topics_title)
                MuseTopBar(title = title, onBack = onBack, actions = {
                    if (ready != null && ready.topics.isNotEmpty()) {
                        MuseTactileButton(
                            MuseIcons.plus,
                            onClick = { creating = true },
                            contentDescription = stringResource(R.string.study_topic_create),
                            enabled = ready.sources.isNotEmpty(),
                        )
                    }
                })
            },
        ) { padding ->
            LazyColumn(Modifier.fillMaxSize().padding(padding).padding(horizontal = MusePaddings.screen)) {
                when (val loaded = catalog) {
                    StudyLoad.Loading -> item { MuseLoadingState() }
                    StudyLoad.Failed -> item {
                        MuseErrorStateBox(stringResource(R.string.common_load_failed), onRetry = { retry++ })
                    }
                    is StudyLoad.Ready -> {
                        val (topics, sources) = loaded.value
                        if (topics.isEmpty()) item {
                            val canCreate = sources.isNotEmpty()
                            Column(Modifier.padding(vertical = MuseSpacing.lg), verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                                Text(stringResource(if (canCreate) R.string.study_topics_empty else R.string.study_topics_need_import))
                                MuseCapsuleButton(
                                    stringResource(if (canCreate) R.string.study_topic_create else R.string.study_topic_back_to_library),
                                    onClick = { if (canCreate) creating = true else onBack() },
                                )
                            }
                        }
                        items(topics, key = { it.id }) { topic ->
                            MuseListItem(onClick = { selected = topic.id }, headlineContent = { Text(topic.title) })
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StudyTopicPage(
    id: String,
    sourceState: StudyLoad<List<StudySourceListRow>>,
    onRetrySources: () -> Unit,
    store: StudyTopicStore,
    requestDraft: suspend (StudyGeneration, String) -> String?,
    onBack: () -> Unit,
    onOpenDocument: (String) -> Unit,
) {
    var retry by remember(id) { mutableLongStateOf(0) }
    val detail by remember(store, id, retry) {
        store.observeTopic(id).withStudyLoadState()
    }.collectAsStateWithLifecycle(StudyLoad.Loading)
    val scope = rememberCoroutineScope()
    val language = LocalConfiguration.current.locales[0].toLanguageTag()
    var editing by rememberSaveable(id) { mutableStateOf(false) }
    var deleteRevision by rememberSaveable(id) { mutableStateOf<Long?>(null) }
    var deleting by remember(id) { mutableStateOf(false) }
    var generation by remember(id) { mutableStateOf<Job?>(null) }
    var reviewing by remember(id) { mutableStateOf(false) }
    var committedReview by remember(id) { mutableStateOf<Long?>(null) }
    var committedGeneration by remember(id) { mutableStateOf<Long?>(null) }
    var error by remember(id) { mutableStateOf<Int?>(null) }
    var cancelled by remember(id) { mutableStateOf(false) }
    var citation by remember(id) { mutableStateOf<RagCitation?>(null) }
    var clock by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(id) {
        while (true) {
            clock = System.currentTimeMillis()
            delay(15_000)
        }
    }
    BackHandler(onBack = onBack)

    val page = (detail as? StudyLoad.Ready)?.value
    if (editing && page != null) {
        StudyTopicEditor(
            initial = page,
            sourceState = sourceState,
            onRetrySources = onRetrySources,
            onSave = { title, ids, expectedRevision -> store.edit(page.topic.copy(revision = expectedRevision), title, ids) },
            onDismiss = { editing = false },
        )
        return
    }
    val revision = page?.topic?.revision
    LaunchedEffect(revision) {
        if (committedReview != revision) committedReview = null
        if (committedGeneration != revision) committedGeneration = null
    }
    val pendingReview = reviewing || (committedReview != null && committedReview == page?.topic?.revision)
    val pendingGeneration = generation != null || (committedGeneration != null && committedGeneration == page?.topic?.revision)
    val busy = pendingReview || pendingGeneration || deleting
    MusePageScaffold(topBar = {
        MuseTopBar(title = page?.topic?.title ?: stringResource(R.string.study_topics_title), onBack = onBack, actions = {
            if (page != null) {
                MuseTactileButton(MuseIcons.edit, onClick = { editing = true }, contentDescription = stringResource(R.string.common_edit), enabled = !busy)
                MuseTactileButton(MuseIcons.trash, onClick = { deleteRevision = page.topic.revision }, contentDescription = stringResource(R.string.common_delete), enabled = !busy)
            }
        })
    }) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding).padding(horizontal = MusePaddings.screen),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.md),
        ) {
            error?.let { message -> item { Text(stringResource(message), color = MaterialTheme.colorScheme.error) } }
            if (page == null) {
                item {
                    when (detail) {
                        StudyLoad.Loading -> MuseLoadingState()
                        StudyLoad.Failed -> MuseErrorStateBox(stringResource(R.string.common_load_failed), onRetry = { retry++ })
                        is StudyLoad.Ready -> Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                            Text(stringResource(R.string.study_topic_unavailable))
                            MuseCapsuleButton(stringResource(R.string.study_topic_back_to_list), onClick = onBack)
                        }
                    }
                }
                return@LazyColumn
            }
            item {
                val status = when (page.availability) {
                    StudyTopicAvailability.NO_SOURCES, StudyTopicAvailability.SOURCE_MISSING -> R.string.study_topic_missing_sources
                    StudyTopicAvailability.SOURCE_NO_TEXT -> R.string.study_topic_no_text
                    StudyTopicAvailability.SOURCES_CHANGED -> R.string.study_topic_sources_changed
                    StudyTopicAvailability.NEEDS_GENERATION, StudyTopicAvailability.READY -> R.string.study_topic_generation_hint
                }
                Text(stringResource(status), style = MaterialTheme.typography.bodySmall)
                val canGenerate = page.availability in setOf(
                    StudyTopicAvailability.READY, StudyTopicAvailability.NEEDS_GENERATION, StudyTopicAvailability.SOURCES_CHANGED,
                )
                if (pendingGeneration) {
                    Text(stringResource(R.string.study_topic_generating))
                    if (generation?.isActive == true) {
                        MuseCapsuleButton(stringResource(R.string.common_cancel), onClick = { generation?.cancel() }, variant = IosCapsuleButtonVariant.Text)
                    }
                } else if (canGenerate) {
                    if (cancelled) Text(stringResource(R.string.study_topic_generation_cancelled), style = MaterialTheme.typography.bodySmall)
                    MuseCapsuleButton(
                        stringResource(if (page.material == null) R.string.study_topic_generate else R.string.study_topic_regenerate),
                        enabled = !busy,
                        onClick = {
                            if (generation != null || reviewing || deleting ||
                                committedReview == page.topic.revision || committedGeneration == page.topic.revision
                            ) return@MuseCapsuleButton
                            error = null
                            cancelled = false
                            generation = scope.launch(start = CoroutineStart.LAZY) {
                                try {
                                    resultOf {
                                        val prepared = store.prepare(id)
                                        if (prepared == null) {
                                            error = R.string.study_topic_sources_changed
                                        } else {
                                            val draft = requestDraft(prepared, language)
                                            currentCoroutineContext().ensureActive()
                                            when {
                                                draft == null -> error = R.string.study_topic_no_model
                                                store.publish(prepared, draft) -> committedGeneration = prepared.topic.revision
                                                else -> error = R.string.study_topic_sources_changed
                                            }
                                        }
                                    }.onError { _, failure ->
                                        Logger.w("StudyTopic", "Could not generate study material (${failure?.javaClass?.simpleName})")
                                        error = R.string.study_topic_generation_failed
                                    }
                                } catch (error: CancellationException) {
                                    cancelled = true
                                    throw error
                                } finally {
                                    generation = null
                                }
                            }
                            generation?.start()
                        },
                    )
                }
            }
            val material = page.material ?: return@LazyColumn
            item { Text(stringResource(R.string.study_topic_brief), style = MaterialTheme.typography.titleMedium) }
            items(material.brief) { point ->
                Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                    Text(point.text)
                    StudyCitations(point.citations) { citation = it }
                    MuseDivider()
                }
            }
            item(key = "study-review") {
                val due = material.cards.filter { it.dueAt <= clock }
                StudyReview(
                    due = due, nextReview = material.cards.minOf { it.dueAt }, clock = clock,
                    reviewing = busy, onCitation = { citation = it }, onGrade = { card, remembered ->
                        if (!reviewing && generation == null && !deleting &&
                            committedReview != page.topic.revision && committedGeneration != page.topic.revision
                        ) {
                            reviewing = true
                            error = null
                            scope.launch {
                                try {
                                    resultOf { store.review(page.topic, card.id, remembered) }
                                        .onSuccess { saved ->
                                            if (saved) committedReview = page.topic.revision else error = R.string.study_topic_sources_changed
                                        }
                                        .onError { _, failure ->
                                            Logger.w("StudyTopic", "Could not save review (${failure?.javaClass?.simpleName})")
                                            error = R.string.common_save_failed
                                        }
                                    clock = System.currentTimeMillis()
                                } finally {
                                    reviewing = false
                                }
                            }
                        }
                    },
                )
            }
        }
    }

    val expectedDeletion = deleteRevision
    if (expectedDeletion != null && page != null) {
        var deleteFailed by remember(expectedDeletion) { mutableStateOf(false) }
        val unchanged = expectedDeletion == page.topic.revision
        val dismiss = { if (!deleting) deleteRevision = null }
        MuseDialog(
            title = stringResource(R.string.study_topic_delete_title),
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                    Text(stringResource(if (unchanged) R.string.study_topic_delete_detail else R.string.study_topic_edit_conflict))
                    if (deleteFailed) Text(stringResource(R.string.study_topic_delete_failed), color = MaterialTheme.colorScheme.error)
                }
            },
            confirmText = stringResource(if (deleting) R.string.study_topic_deleting else R.string.common_delete),
            confirmEnabled = unchanged && !deleting,
            destructive = true,
            onConfirm = {
                if (unchanged && !deleting) {
                    deleting = true
                    deleteFailed = false
                    scope.launch {
                        try {
                            resultOf { store.delete(page.topic.copy(revision = expectedDeletion)) }.onSuccess { removed ->
                                if (removed) {
                                    deleteRevision = null
                                    onBack()
                                } else {
                                    deleteFailed = true
                                }
                            }.onError { _, failure ->
                                Logger.w("StudyTopic", "Could not delete topic (${failure?.javaClass?.simpleName})")
                                deleteFailed = true
                            }
                        } finally {
                            deleting = false
                        }
                    }
                }
            },
            dismissText = if (deleting) null else stringResource(R.string.common_cancel),
            onDismiss = dismiss,
            onDismissRequest = dismiss,
        )
    }
    citation?.let { source ->
        key(source) {
            StudyCitationDialog(id, source, store, onDismiss = { citation = null }, onOpenDocument = onOpenDocument)
        }
    }
}

@Composable
private fun StudyCitationDialog(
    topicId: String,
    source: RagCitation,
    store: StudyTopicStore,
    onDismiss: () -> Unit,
    onOpenDocument: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf<StudyLoad<StudySourceContext?>>(StudyLoad.Loading) }
    var opening by remember { mutableStateOf(false) }
    var retry by remember { mutableLongStateOf(0) }
    LaunchedEffect(topicId, source, retry) {
        state = StudyLoad.Loading
        resultOf { store.resolveCitation(topicId, source) }.onSuccess {
            state = StudyLoad.Ready(it)
        }.onError { _, cause ->
            Logger.w("StudyTopic", "Could not load the cited excerpt (${cause?.javaClass?.simpleName})")
            state = StudyLoad.Failed
        }
    }
    val context = (state as? StudyLoad.Ready)?.value
    val dismiss = { if (!opening) onDismiss() }
    MuseDialog(
        title = context?.citation?.docTitle ?: source.docTitle,
        content = {
            when (val loaded = state) {
                StudyLoad.Loading -> MuseLoadingState()
                StudyLoad.Failed -> Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                    MuseErrorStateBox(stringResource(R.string.common_load_failed), onRetry = { retry++ })
                    if (source.snippet.isNotBlank()) KnowledgeCitationExcerpt(source.snippet, "")
                }
                is StudyLoad.Ready -> {
                    val excerpt = loaded.value
                    if (excerpt == null) {
                        Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                            Text(stringResource(R.string.study_topic_source_unavailable))
                            if (source.snippet.isNotBlank()) KnowledgeCitationExcerpt(source.snippet, "")
                        }
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                            citationPositionLabel(excerpt.citation.locator)?.let {
                                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            KnowledgeCitationExcerpt(excerpt.excerpt, excerpt.citation.snippet)
                        }
                    }
                }
            }
        },
        confirmText = stringResource(if (context != null) R.string.knowledge_citation_open_full else R.string.common_close),
        confirmEnabled = !opening,
        onConfirm = {
            if (context == null) {
                dismiss()
            } else if (!opening) {
                opening = true
                scope.launch {
                    try {
                        resultOf { store.resolveCitation(topicId, source) }.onSuccess { current ->
                            if (current == null) {
                                state = StudyLoad.Ready(null)
                            } else {
                                onDismiss()
                                onOpenDocument(current.citation.docId)
                            }
                        }.onError { _, cause ->
                            Logger.w("StudyTopic", "Could not verify the cited excerpt (${cause?.javaClass?.simpleName})")
                            state = StudyLoad.Failed
                        }
                    } finally {
                        opening = false
                    }
                }
            }
        },
        dismissText = if (context != null && !opening) stringResource(R.string.common_cancel) else null,
        onDismiss = dismiss,
        onDismissRequest = dismiss,
    )
}

@Composable
private fun StudyCitations(citations: List<RagCitation>, onCitation: (RagCitation) -> Unit) {
    citations.forEach { citation ->
        MuseCapsuleButton(
            text = citation.docTitle, onClick = { onCitation(citation) },
            fillWidth = false, variant = IosCapsuleButtonVariant.Text,
        )
    }
}

@Composable
private fun StudyReview(
    due: List<StudyReviewCard>,
    nextReview: Long,
    clock: Long,
    reviewing: Boolean,
    onCitation: (RagCitation) -> Unit,
    onGrade: (StudyReviewCard, Boolean) -> Unit,
) {
    val card = due.minByOrNull { it.dueAt }
    var revealed by rememberSaveable(card?.id, card?.dueAt) { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
        Text(stringResource(R.string.study_topic_review), style = MaterialTheme.typography.titleMedium)
        if (card == null) {
            val relative = DateUtils.getRelativeTimeSpanString(nextReview, clock, DateUtils.MINUTE_IN_MILLIS).toString()
            Text(stringResource(R.string.study_topic_next_review, relative))
        } else {
            Text(stringResource(R.string.study_topic_due_count, due.size), style = MaterialTheme.typography.bodySmall)
            Text(card.question, style = MaterialTheme.typography.bodyLarge)
            if (revealed) {
                Text(card.answer)
                StudyCitations(card.citations, onCitation)
                MuseCapsuleButton(stringResource(R.string.study_topic_remembered), onClick = { onGrade(card, true) }, enabled = !reviewing)
                MuseCapsuleButton(stringResource(R.string.study_topic_again), onClick = { onGrade(card, false) }, enabled = !reviewing,
                    variant = IosCapsuleButtonVariant.Secondary)
            } else {
                MuseCapsuleButton(stringResource(R.string.study_topic_reveal), onClick = { revealed = true })
            }
        }
    }
}

@Composable
private fun StudyTopicEditor(
    initial: StudyTopicDetail?,
    sourceState: StudyLoad<List<StudySourceListRow>>,
    onRetrySources: () -> Unit,
    onSave: suspend (String, List<String>, Long) -> Boolean,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val keyboard = KeyboardOptions(imeAction = ImeAction.Done)
    val keyboardActions = KeyboardActions(onDone = { focus.clearFocus() })
    val initialTitle = rememberSaveable { initial?.topic?.title.orEmpty() }
    val initialIds = rememberSaveable { ArrayList(initial?.sourceIds.orEmpty()) }
    val expectedRevision = rememberSaveable { initial?.topic?.revision ?: 0L }
    var title by rememberSaveable { mutableStateOf(initialTitle) }
    var query by rememberSaveable { mutableStateOf("") }
    var picked by rememberSaveable { mutableStateOf(ArrayList(initialIds)) }
    var saving by remember { mutableStateOf(false) }
    var conflict by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val sources = (sourceState as? StudyLoad.Ready)?.value
    val sourceIds = remember(sources) { sources.orEmpty().mapTo(hashSetOf()) { it.id } }
    val valid = remember(picked, sourceIds) { picked.filter { it in sourceIds } }
    val validSet = remember(valid) { valid.toSet() }
    val matches = remember(sources, query, validSet) {
        sources.orEmpty().filter { it.id in validSet || it.title.contains(query.trim(), ignoreCase = true) }
            .sortedByDescending { it.id in validSet }
    }
    val canSave = title.isNotBlank() && valid.isNotEmpty() &&
        (title.trim() != initialTitle || valid != initialIds) && !saving && !conflict
    val dismiss = { if (!saving) onDismiss() }
    BackHandler(onBack = dismiss)
    MusePageScaffold(
        modifier = Modifier.imePadding().navigationBarsPadding(),
        topBar = {
            MuseTopBar(
                title = stringResource(if (initial == null) R.string.study_topic_create else R.string.study_topic_edit),
                onBack = dismiss,
                actions = {
                    MuseCapsuleButton(
                        text = stringResource(if (saving) R.string.knowledge_document_saving else R.string.common_save),
                        fillWidth = false,
                        variant = IosCapsuleButtonVariant.Text,
                        enabled = canSave,
                        onClick = {
                            if (canSave && !saving) {
                                focus.clearFocus()
                                saving = true
                                failed = false
                                scope.launch {
                                    try {
                                        resultOf { onSave(title, valid, expectedRevision) }.onSuccess { saved ->
                                            if (saved) onDismiss() else conflict = true
                                        }.onError { _, failure ->
                                            Logger.w("StudyTopic", "Could not save topic (${failure?.javaClass?.simpleName})")
                                            failed = true
                                        }
                                    } finally {
                                        saving = false
                                    }
                                }
                            }
                        },
                    )
                },
            )
        },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding).padding(horizontal = MusePaddings.screen),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        ) {
            item(key = "study-topic-fields") {
                Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                    MuseTextField(
                        title,
                        onValueChange = {
                            title = it.take(100)
                            failed = false
                        },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(stringResource(R.string.study_topic_name)) },
                        singleLine = true,
                        enabled = !saving,
                        keyboardOptions = keyboard,
                        keyboardActions = keyboardActions,
                    )
                    MuseTextField(
                        query,
                        onValueChange = { query = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(stringResource(R.string.study_topic_filter)) },
                        singleLine = true,
                        enabled = !saving,
                        keyboardOptions = keyboard,
                        keyboardActions = keyboardActions,
                    )
                    Text(stringResource(R.string.study_topic_source_count, valid.size, StudyTopicStore.MAX_SOURCES))
                    when (sourceState) {
                        StudyLoad.Loading -> MuseLoadingState()
                        StudyLoad.Failed -> MuseErrorStateBox(stringResource(R.string.common_load_failed), onRetry = onRetrySources)
                        is StudyLoad.Ready -> {
                            if (picked.size > valid.size) {
                                Text(stringResource(R.string.study_topic_missing_selection), color = MaterialTheme.colorScheme.error)
                            }
                            if (matches.isEmpty()) {
                                Text(stringResource(R.string.study_topic_no_matching_sources), style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                    if (conflict) Text(stringResource(R.string.study_topic_edit_conflict), color = MaterialTheme.colorScheme.error)
                    if (failed) Text(stringResource(R.string.study_topic_save_failed), color = MaterialTheme.colorScheme.error)
                }
            }
            items(matches, key = { "study-source:${it.id}" }) { row ->
                val selected = row.id in validSet
                val enabled = !saving && (selected || valid.size < StudyTopicStore.MAX_SOURCES)
                MuseListItem(
                    modifier = Modifier.toggleable(
                        value = selected,
                        enabled = enabled,
                        role = Role.Checkbox,
                        onValueChange = { checked ->
                            picked = if (checked) ArrayList(picked + row.id) else ArrayList(picked.filterNot { it == row.id })
                            failed = false
                        },
                    ),
                    headlineContent = { Text(row.title) },
                    trailingContent = { MuseCheckbox(checked = selected, onCheckedChange = null, enabled = enabled) },
                )
            }
        }
    }
}
