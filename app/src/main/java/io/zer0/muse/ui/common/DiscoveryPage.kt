package io.zer0.muse.ui.common

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.data.BriefingConversations
import io.zer0.muse.data.DiscoveryPrefs
import io.zer0.muse.data.DiscoveryStory
import io.zer0.muse.data.Ui107DailyInterestScope
import io.zer0.muse.data.Ui107DailyInterests
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.schedule.DiscoveryResult
import io.zer0.muse.schedule.DiscoveryShelf
import io.zer0.muse.schedule.DiscoverySources
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseChoiceRow
import io.zer0.muse.ui.common.form.MuseSelectionGroup
import io.zer0.muse.ui.common.form.MuseSelectionSheet
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseSpinner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

@Composable
internal fun DiscoveryPage(
    space: String,
    assistants: Map<String, String>,
    preferences: Boolean,
    configure: () -> Unit,
    conversations: BriefingConversations,
    onOpenDiscussion: (suspend (String, String, suspend () -> Boolean) -> Boolean)?,
) {
    var selected by rememberSaveable(space) { mutableStateOf<String?>(null) }
    val assistant = selected?.takeIf { it in assistants } ?: assistants.keys.firstOrNull()
    if (assistant == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(stringResource(R.string.daily_briefing_no_assistants))
        }
        return
    }
    var switching by remember { mutableStateOf(false) }
    if (switching) MuseSelectionSheet(stringResource(R.string.discover_assistant), onDismissRequest = { switching = false }) {
        MuseSelectionGroup {
            assistants.forEach { (id, name) ->
                MuseChoiceRow(title = name, selected = id == assistant) {
                    selected = id
                    switching = false
                }
            }
        }
    }
    key(space, assistant) {
        DiscoveryContent(
            Ui107DailyInterestScope(space, assistant), assistants, preferences, configure,
            switch = if (assistants.size > 1) ({ switching = true }) else null,
            conversations = conversations, onOpenDiscussion = onOpenDiscussion,
        )
    }
}

@Composable
private fun DiscoveryContent(
    scope: Ui107DailyInterestScope,
    assistants: Map<String, String>,
    preferences: Boolean,
    configure: () -> Unit,
    switch: (() -> Unit)?,
    conversations: BriefingConversations,
    onOpenDiscussion: (suspend (String, String, suspend () -> Boolean) -> Boolean)?,
    settings: SettingsRepository = koinInject(),
    repository: AssistantRepository = koinInject(),
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val shelf = remember(context) { DiscoveryShelf.get(context) }
    val interests = remember(context) { Ui107DailyInterests.get(context) }
    val interestState by interests.state.collectAsStateWithLifecycle()
    val profile = interestState.profile(scope.spaceId, scope.assistantId)
    var failed by remember { mutableStateOf(false) }
    val flow = remember(shelf, scope) { shelf.observe(scope).catch { failed = true } }
    val snapshot by flow.collectAsStateWithLifecycle(initialValue = null)
    val prefs = snapshot
    if (prefs == null || !interestState.ready || interestState.failed) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            if (failed || interestState.failed) Text(stringResource(R.string.ui106_daily_load_failed)) else MuseSpinner()
        }
        return
    }
    val uri = LocalUriHandler.current
    val jobs = rememberCoroutineScope()
    var fetching by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<DiscoveryResult?>(null) }
    var options by remember { mutableStateOf<DiscoveryStory?>(null) }
    var showSaved by rememberSaveable { mutableStateOf(false) }
    var managing by rememberSaveable { mutableStateOf(false) }
    val editionList = rememberLazyListState()
    val savedList = rememberLazyListState()
    var browsingRevision by remember { mutableStateOf(0) }
    LaunchedEffect(editionList) {
        editionList.interactionSource.interactions.collect { if (it is DragInteraction.Start) browsingRevision++ }
    }
    val items = remember(prefs, profile, showSaved) {
        if (showSaved) prefs.saved else prefs.edition.filter { prefs.visible(it, profile) }
    }
    fun perform(action: suspend () -> Unit) {
        jobs.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Logger.w("Discovery", "Action failed (${error.javaClass.simpleName})")
                MuseToast.show(resources.getString(R.string.discover_failure))
            }
        }
    }
    fun change(transform: (DiscoveryPrefs) -> DiscoveryPrefs) = perform { shelf.change(scope, transform) }
    if (preferences) {
        DiscoverySettings(prefs, ::change) { managing = true }
        if (managing) Ui107DailyInterestManager(
            scope.spaceId, scope.assistantId, assistants, interests, interestState,
            busy = false, onDismiss = { managing = false }, runEdit = ::perform,
        )
        return
    }
    BackHandler(enabled = showSaved && options == null) { showSaved = false }
    DiscoveryEdition(
        assistant = assistants.getValue(scope.assistantId), switch = switch,
        items = items, prefs = prefs, saved = showSaved,
        state = if (showSaved) savedList else editionList,
        fetching = fetching, result = result, configure = configure,
        toggleSaved = {
            browsingRevision++
            showSaved = !showSaved
        },
        refresh = {
            if (!fetching) {
                fetching = true
                result = null
                val revision = browsingRevision
                val first = editionList.firstVisibleItemIndex
                val offset = editionList.firstVisibleItemScrollOffset
                perform {
                    try {
                        result = shelf.refresh(scope)
                        val stayed = browsingRevision == revision && !showSaved && !editionList.isScrollInProgress &&
                            first == editionList.firstVisibleItemIndex && offset == editionList.firstVisibleItemScrollOffset
                        if (stayed && result in listOf(DiscoveryResult.UPDATED, DiscoveryResult.PARTIAL, DiscoveryResult.NO_NOTE)) {
                            editionList.scrollToItem(0)
                        }
                    } finally {
                        fetching = false
                    }
                }
            }
        },
        like = { story -> change { it.like(story, System.currentTimeMillis()) } },
        bookmark = { story -> change { it.save(story) } },
        open = { story ->
            if (DiscoverySources.validArticle(story.url)) perform { uri.openUri(story.url) }
            else MuseToast.show(resources.getString(R.string.discover_unreadable))
        },
        menu = { options = it },
        updates = { Ui107WebUpdates(scope.spaceId, scope.assistantId) },
    )
    val story = options?.takeIf { it in items } ?: return
    val reduced = (prefs.reduced[story.topic] ?: 0L) > System.currentTimeMillis()
    MuseSelectionSheet(
        title = stringResource(R.string.ux91_daily_why),
        subtitle = stringResource(discoveryReason(story.reason)), // essential: 动态推荐原因
        onDismissRequest = { options = null },
    ) {
        if (onOpenDiscussion != null) BriefingAction(stringResource(R.string.discover_talk), trailing = MuseIcons.messages) {
            options = null
            perform {
                suspend fun valid(): Boolean = settings.currentSpaceIdFlow.first() == scope.spaceId &&
                    repository.getById(scope.assistantId)?.enabled == true && DiscoverySources.validArticle(story.url)
                check(valid())
                val session = checkNotNull(conversations.discussionSession(scope.spaceId, scope.assistantId, story.title))
                val draft = resources.getString(R.string.discover_draft, story.title, story.url)
                check(onOpenDiscussion(session, draft, ::valid))
            }
        }
        if (story.topic.isNotBlank()) {
            BriefingAction(stringResource(if (reduced) R.string.discover_unlike else R.string.discover_less), trailing = MuseIcons.circleMinus) {
                options = null
                perform {
                    shelf.change(scope) { it.reduce(story, System.currentTimeMillis()) }
                    if (!reduced) MuseToast.show(resources.getString(R.string.discover_fewer))
                }
            }
            if (story.topic !in prefs.blockedTopics) BriefingAction(stringResource(R.string.discover_ignore)) {
                options = null
                change { it.copy(blockedTopics = it.blockedTopics + story.topic) }
            }
        }
        if (story.source !in prefs.blockedSources) BriefingAction(stringResource(R.string.discover_hide)) {
            options = null
            change { it.copy(blockedSources = it.blockedSources + story.source) }
        }
    }
}

internal fun discoveryReason(reason: String): Int = when (reason) {
    "interest" -> R.string.discover_reason_interest
    "related" -> R.string.discover_reason_related
    "explore" -> R.string.discover_reason_explore
    else -> R.string.discover_reason_fresh
}
