package io.zer0.muse.ui.knowledge

import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.ai.ChatService
import io.zer0.ai.core.RagCitation
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.knowledge.KnowledgeStudyTopicEntity
import io.zer0.muse.data.knowledge.StudySourceListRow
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
import io.zer0.muse.ui.common.form.MuseRadioIndicator
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.navigation.MuseTopBar
import io.zer0.muse.ui.common.state.MuseErrorStateBox
import io.zer0.muse.ui.common.state.MuseLoadingState
import io.zer0.muse.ui.common.state.MuseProgressBar
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.common.surface.MusePageScaffold
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import java.util.UUID
import io.zer0.muse.data.primaryLocale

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
    onOpenCitation: ((String, RagCitation) -> Unit)? = null,
    requestDraft: suspend (StudyGeneration, String) -> String? = { generation, language ->
        settings.getSelectedModel()?.let { model ->
            val sourceStore = StudyTopicStore(database)
            generateStudyDraft(chat, model, generation, language) {
                check(sourceStore.prepare(generation.topic.id) == generation) { "Study sources changed before dispatch" }
            }
        }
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
    val catalogScroll = rememberLazyListState()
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
            StudyTopicPage(
                id = topicId,
                libraryName = libraryName,
                sourceState = sourceState,
                onRetrySources = { retry++ },
                store = store,
                requestDraft = requestDraft,
                onBack = { selected = null },
                onOpenSource = onOpenDocument,
                onOpenDocument = { source ->
                    if (onOpenCitation == null) onOpenDocument(source.docId) else onOpenCitation(topicId, source)
                },
            )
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
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding).padding(horizontal = MusePaddings.screen),
                state = catalogScroll,
                contentPadding = PaddingValues(vertical = MuseSpacing.md),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
            ) {
                when (val loaded = catalog) {
                    StudyLoad.Loading -> item { MuseLoadingState() }
                    StudyLoad.Failed -> item {
                        MuseErrorStateBox(stringResource(R.string.common_load_failed), onRetry = { retry++ })
                    }
                    is StudyLoad.Ready -> {
                        val (topics, sources) = loaded.value
                        if (topics.isEmpty()) {
                            item {
                                val canCreate = sources.isNotEmpty()
                                Column(
                                    Modifier.padding(vertical = MuseSpacing.lg),
                                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                                ) {
                                    Text(stringResource(if (canCreate) R.string.study_topics_empty else R.string.study_topics_need_import))
                                    MuseCapsuleButton(
                                        stringResource(
                                            if (canCreate) R.string.study_topic_create else R.string.study_topic_back_to_library,
                                        ),
                                        onClick = { if (canCreate) creating = true else onBack() },
                                        fillWidth = false,
                                        modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
                                        labelMaxLines = 2,
                                    )
                                }
                            }
                        }
                        itemsIndexed(topics, key = { _, topic -> topic.id }) { index, topic ->
                            MuseListItem(
                                onClick = { selected = topic.id },
                                headlineContent = {
                                    Text(topic.title, style = MaterialTheme.typography.bodyLarge, maxLines = 3, overflow = TextOverflow.Ellipsis)
                                },
                                supportingContent = {
                                    Text(
                                        DateUtils.getRelativeTimeSpanString(topic.updatedAt).toString(),
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                },
                                leadingContent = { Icon(MuseIcons.bookOpen, null, Modifier.size(MuseIconSizes.iconMedium)) },
                                trailingContent = {
                                    Icon(MuseIcons.chevronRight, null, Modifier.size(MuseIconSizes.iconMedium))
                                },
                                contentHorizontalPadding = MuseSpacing.xs,
                            )
                            if (index < topics.lastIndex) MuseDivider()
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
    libraryName: String?,
    sourceState: StudyLoad<List<StudySourceListRow>>,
    onRetrySources: () -> Unit,
    store: StudyTopicStore,
    requestDraft: suspend (StudyGeneration, String) -> String?,
    onBack: () -> Unit,
    onOpenSource: (String) -> Unit,
    onOpenDocument: (RagCitation) -> Unit,
) {
    var retry by remember(id) { mutableLongStateOf(0) }
    val detail by remember(store, id, retry) {
        store.observeTopic(id).withStudyLoadState()
    }.collectAsStateWithLifecycle(StudyLoad.Loading)
    val scope = rememberCoroutineScope()
    val language = LocalConfiguration.current.primaryLocale().toLanguageTag()
    var editing by rememberSaveable(id) { mutableStateOf(false) }
    val topicScroll = rememberLazyListState()
    val reviewScroll = rememberLazyListState()
    var reviewOpen by rememberSaveable(id) { mutableStateOf(false) }
    var reviewDeck by rememberSaveable(id) { mutableStateOf(arrayListOf<String>()) }
    var reviewTotal by rememberSaveable(id) { mutableIntStateOf(0) }
    var generationRevision by rememberSaveable(id) { mutableStateOf<Long?>(null) }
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
    val closeReview = { reviewOpen = false }
    BackHandler(onBack = if (reviewOpen) closeReview else onBack)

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
    val dueReviewCards = page?.material?.cards.orEmpty().filter { it.id in reviewDeck && it.dueAt <= clock }
    val activeCard = dueReviewCards.minByOrNull { it.dueAt }
    LaunchedEffect(reviewOpen, activeCard?.id) {
        if (reviewOpen) reviewScroll.scrollToItem(0)
    }
    val pendingRevision = generationRevision
    if (pendingRevision != null && page != null) {
        val unchanged = pendingRevision == page.topic.revision
        MuseDialog(
            title = stringResource(R.string.ui107_study_generation_title),
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                    Text(stringResource(
                        if (unchanged) R.string.ui107_study_generation_share else R.string.study_topic_edit_conflict,
                    ))
                    if (unchanged && page.material != null) {
                        Text(stringResource(R.string.ui107_study_generation_replace))
                    }
                }
            },
            confirmText = stringResource(R.string.study_topic_generate),
            confirmEnabled = unchanged && !busy,
            onConfirm = confirm@{
                if (!unchanged || busy || generation != null) return@confirm
                generationRevision = null
                error = null
                cancelled = false
                generation = scope.launch(start = CoroutineStart.LAZY) {
                    try {
                        resultOf {
                            val prepared = store.prepare(id)
                            if (prepared == null || prepared.topic.revision != pendingRevision) {
                                error = R.string.study_topic_sources_changed
                            } else {
                                val draft = requestDraft(prepared, language)
                                currentCoroutineContext().ensureActive()
                                when {
                                    draft == null -> error = R.string.study_topic_no_model
                                    store.publish(prepared, draft) -> {
                                        committedGeneration = prepared.topic.revision
                                        clock = System.currentTimeMillis()
                                    }
                                    else -> error = R.string.study_topic_sources_changed
                                }
                            }
                        }.onError { _, failure ->
                            Logger.w("StudyTopic", "Could not generate study material (${failure?.javaClass?.simpleName})")
                            error = R.string.study_topic_generation_failed
                        }
                    } catch (cancelledRequest: CancellationException) {
                        cancelled = true
                        throw cancelledRequest
                    } finally {
                        generation = null
                    }
                }
                generation?.start()
            },
            dismissText = stringResource(R.string.common_cancel),
            onDismiss = { generationRevision = null },
            onDismissRequest = { generationRevision = null },
        )
    }
    MusePageScaffold(topBar = {
        MuseTopBar(
            title = stringResource(if (reviewOpen) R.string.ui107_study_review_title else R.string.study_topics_title),
            onBack = if (reviewOpen) closeReview else onBack,
            actions = {
                if (page != null && !reviewOpen) {
                    MuseTactileButton(
                        MuseIcons.edit,
                        onClick = { editing = true },
                        contentDescription = stringResource(R.string.common_edit),
                        enabled = !busy,
                    )
                    MuseTactileButton(MuseIcons.trash, onClick = {
                        deleteRevision = page.topic.revision
                    }, contentDescription = stringResource(R.string.common_delete), enabled = !busy)
                }
            },
        )
    }) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding).padding(horizontal = MusePaddings.screen),
            state = if (reviewOpen) reviewScroll else topicScroll,
            contentPadding = PaddingValues(vertical = MuseSpacing.md),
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
                            MuseCapsuleButton(
                                stringResource(R.string.study_topic_back_to_list),
                                onClick = onBack,
                                fillWidth = false,
                                modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
                                labelMaxLines = 2,
                            )
                        }
                    }
                }
                return@LazyColumn
            }
            if (reviewOpen) {
                val material = page.material
                val card = activeCard
                item(key = card?.id ?: "review-summary") {
                    if (material == null) {
                        MuseErrorStateBox(stringResource(R.string.study_topic_sources_changed))
                    } else if (card == null) {
                        Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                            Text(stringResource(R.string.ui107_study_review_complete), style = MaterialTheme.typography.titleLarge)
                            MuseCapsuleButton(
                                stringResource(R.string.ui107_study_back_to_topic),
                                onClick = closeReview,
                                fillWidth = false,
                                modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
                                labelMaxLines = 2,
                            )
                        }
                    } else {
                        StudyReview(
                            card = card,
                            number = reviewTotal - dueReviewCards.size + 1,
                            total = reviewTotal.coerceAtLeast(1),
                            reviewing = busy,
                            last = dueReviewCards.size == 1,
                            onCitation = { citation = it },
                            onGrade = { remembered ->
                                if (!reviewing && generation == null && committedReview != page.topic.revision) {
                                    reviewing = true
                                    error = null
                                    scope.launch {
                                        try {
                                            resultOf { store.review(page.topic, card.id, remembered) }
                                                .onSuccess { saved ->
                                                    if (saved) {
                                                        committedReview = page.topic.revision
                                                        reviewDeck = ArrayList(reviewDeck - card.id)
                                                    } else {
                                                        error = R.string.study_topic_sources_changed
                                                    }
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
                return@LazyColumn
            }
            item(key = "topic-overview") {
                Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                    libraryName?.takeIf(String::isNotBlank)?.let {
                        Text(it, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(
                        page.topic.title,
                        modifier = Modifier.semantics { heading() },
                        style = MaterialTheme.typography.headlineSmall,
                    )
                }
            }
            item(key = "topic-sources") {
                Text(
                    stringResource(R.string.ui106_study_topic_sources),
                    modifier = Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleMedium,
                )
                when (sourceState) {
                    StudyLoad.Loading -> MuseLoadingState()
                    StudyLoad.Failed -> MuseErrorStateBox(
                        stringResource(R.string.common_load_failed),
                        onRetry = onRetrySources,
                    )
                    is StudyLoad.Ready -> {
                        val sources = sourceState.value.associateBy { it.id }
                        val citations = page.material?.brief.orEmpty().flatMap { it.citations }.groupBy { it.docId }
                        page.sourceIds.mapNotNull(sources::get).forEach { doc ->
                            MuseListItem(
                                headlineContent = { Text(doc.title) },
                                leadingContent = {
                                    Icon(MuseIcons.fileText, null, Modifier.size(MuseIconSizes.iconMedium))
                                },
                                trailingContent = {
                                    Icon(MuseIcons.chevronRight, null, Modifier.size(MuseIconSizes.iconMedium))
                                },
                                onClick = {
                                    val evidence = citations[doc.id]?.firstOrNull()
                                    if (evidence == null) onOpenSource(doc.id) else citation = evidence
                                },
                                contentHorizontalPadding = MuseSpacing.xs,
                            )
                            MuseDivider()
                        }
                    }
                }
            }
            item {
                val status = when (page.availability) {
                    StudyTopicAvailability.NO_SOURCES, StudyTopicAvailability.SOURCE_MISSING -> R.string.study_topic_missing_sources
                    StudyTopicAvailability.SOURCE_NO_TEXT -> R.string.study_topic_no_text
                    StudyTopicAvailability.SOURCES_CHANGED -> R.string.study_topic_sources_changed
                    StudyTopicAvailability.NEEDS_GENERATION -> R.string.study_topic_generation_hint
                    StudyTopicAvailability.READY -> null
                }
                status?.let { Text(stringResource(it), style = MaterialTheme.typography.bodySmall) }
                val canGenerate = page.availability in setOf(
                    StudyTopicAvailability.READY, StudyTopicAvailability.NEEDS_GENERATION, StudyTopicAvailability.SOURCES_CHANGED,
                )
                if (pendingGeneration) {
                    Text(stringResource(R.string.study_topic_generating))
                    if (generation?.isActive == true) {
                        MuseCapsuleButton(
                            stringResource(R.string.common_cancel),
                            onClick = { generation?.cancel() },
                            variant = IosCapsuleButtonVariant.Text,
                            fillWidth = false,
                        )
                    }
                } else if (canGenerate) {
                    if (cancelled) {
                        Text(
                            stringResource(R.string.study_topic_generation_cancelled),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    MuseCapsuleButton(
                        stringResource(if (page.material == null) R.string.study_topic_generate else R.string.study_topic_regenerate),
                        enabled = !busy,
                        fillWidth = false,
                        modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
                        labelMaxLines = 2,
                        variant = if (page.material == null) IosCapsuleButtonVariant.Primary else IosCapsuleButtonVariant.Text,
                        onClick = { generationRevision = page.topic.revision },
                    )
                }
            }
            val material = page.material ?: return@LazyColumn
            item(key = "study-review") {
                val due = material.cards.filter { it.dueAt <= clock }
                val reviewed = material.cards.count { it.hasBeenReviewed }
                Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                    Text(
                        stringResource(R.string.ui107_study_progress_title),
                        modifier = Modifier.semantics { heading() },
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        stringResource(R.string.ui107_study_progress_count, reviewed, material.cards.size),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    MuseProgressBar(progress = reviewed.toFloat() / material.cards.size)
                    if (due.isNotEmpty()) {
                        Text(stringResource(R.string.ui107_study_due_count, due.size), style = MaterialTheme.typography.bodySmall)
                        MuseCapsuleButton(
                            stringResource(R.string.ui107_study_start_review),
                            onClick = {
                                reviewDeck = ArrayList(due.map { it.id })
                                reviewTotal = reviewDeck.size
                                reviewOpen = true
                            },
                            enabled = !busy,
                            fillWidth = false,
                            modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
                            labelMaxLines = 2,
                        )
                    } else {
                        val next = material.cards.minOf { it.dueAt }
                        val relative = DateUtils.getRelativeTimeSpanString(next, clock, DateUtils.MINUTE_IN_MILLIS)
                        Text(stringResource(R.string.study_topic_next_review, relative.toString()))
                    }
                }
            }
            item {
                Text(
                    stringResource(R.string.study_topic_brief),
                    modifier = Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleMedium,
                )
            }
            items(material.brief) { point ->
                Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                    Text(point.text, style = MaterialTheme.typography.bodyLarge)
                    StudyCitations(point.citations) { citation = it }
                    MuseDivider()
                }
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
    val currentMaterial = page?.material
    val currentCitation = citation?.takeIf { source ->
        currentMaterial?.brief?.any { source in it.citations } == true ||
            currentMaterial?.cards?.any { source in it.citations } == true
    }
    LaunchedEffect(currentMaterial, citation) {
        if (citation != null && currentCitation == null) citation = null
    }
    currentCitation?.let { source ->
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
    onOpenDocument: (RagCitation) -> Unit,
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
                }
                is StudyLoad.Ready -> {
                    val excerpt = loaded.value
                    if (excerpt == null) {
                        Text(stringResource(R.string.study_topic_source_unavailable))
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                            citationPositionLabel(excerpt.citation.locator)?.let {
                                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Ui106StudyEvidence { KnowledgeCitationExcerpt(excerpt.excerpt, excerpt.citation.snippet) }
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
                                onOpenDocument(source)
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StudyCitations(citations: List<RagCitation>, onCitation: (RagCitation) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
        citations.forEach { citation ->
            MuseCapsuleButton(
                text = stringResource(R.string.ui106_study_citation_label, citation.index, citation.docTitle),
                onClick = { onCitation(citation) },
                fillWidth = false,
                modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
                labelMaxLines = 2,
                leadingIcon = MuseIcons.bookOpen,
                variant = IosCapsuleButtonVariant.Text,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StudyReview(
    card: StudyReviewCard,
    number: Int,
    total: Int,
    reviewing: Boolean,
    last: Boolean,
    onCitation: (RagCitation) -> Unit,
    onGrade: (Boolean) -> Unit,
) {
    var answer by rememberSaveable(card.id, card.dueAt) { mutableStateOf<Int?>(null) }
    var revealed by rememberSaveable(card.id, card.dueAt) { mutableStateOf(false) }
    val correct = card.correctIndex?.takeIf { it in card.options.indices }
    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
        Text(stringResource(R.string.ui107_study_review_position, number, total), style = MaterialTheme.typography.labelLarge)
        MuseProgressBar(progress = (number - 1).toFloat() / total)
        Text(card.question, modifier = Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
        if (correct != null) {
            Column(Modifier.selectableGroup()) {
                card.options.forEachIndexed { index, option ->
                    MuseListItem(
                        modifier = Modifier.selectable(
                            selected = answer == index,
                            enabled = !revealed && !reviewing,
                            role = Role.RadioButton,
                            onClick = { answer = index },
                        ),
                        headlineContent = { Text(option, style = MaterialTheme.typography.bodyLarge) },
                        trailingContent = { MuseRadioIndicator(selected = answer == index) },
                    )
                    MuseDivider()
                }
            }
        }
        if (revealed) {
            if (correct != null) {
                Text(
                    if (answer == correct) stringResource(R.string.ui107_study_correct)
                    else stringResource(R.string.ui107_study_correct_option, card.options[correct]),
                    style = MaterialTheme.typography.titleMedium,
                )
            }
            Ui106StudyEvidence { Text(card.answer, style = MaterialTheme.typography.bodyLarge) }
            StudyCitations(card.citations, onCitation)
            if (correct != null) {
                MuseCapsuleButton(
                    stringResource(if (last) R.string.ui107_study_finish_review else R.string.ui107_study_next_question),
                    onClick = { onGrade(answer == correct) },
                    enabled = !reviewing,
                    fillWidth = false,
                    modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
                    labelMaxLines = 2,
                )
            } else {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                    MuseCapsuleButton(
                        stringResource(R.string.study_topic_remembered),
                        onClick = { onGrade(true) },
                        enabled = !reviewing,
                        fillWidth = false,
                        modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
                        labelMaxLines = 2,
                    )
                    MuseCapsuleButton(
                        stringResource(R.string.study_topic_again),
                        onClick = { onGrade(false) },
                        enabled = !reviewing,
                        fillWidth = false,
                        modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
                        labelMaxLines = 2,
                        variant = IosCapsuleButtonVariant.Secondary,
                    )
                }
            }
        } else {
            MuseCapsuleButton(
                stringResource(if (correct == null) R.string.study_topic_reveal else R.string.ui107_study_check_answer),
                onClick = { revealed = true },
                enabled = !reviewing && (correct == null || answer != null),
                fillWidth = false,
                modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
                labelMaxLines = 2,
            )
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
