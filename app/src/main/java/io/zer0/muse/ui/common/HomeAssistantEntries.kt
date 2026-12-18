package io.zer0.muse.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.R
import io.zer0.muse.data.HomeLayoutMode
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.assistant.HomeVisibilitySnapshot
import io.zer0.muse.data.assistant.assistantListedOnHome
import io.zer0.muse.data.assistant.openingOwner
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.catch
import org.koin.compose.koinInject

data class HomeAssistantEntries(
    val assistants: List<AssistantEntity>,
    val unreadIds: Set<String>,
)

@Composable
internal fun rememberHomeAssistantEntries(assistants: List<AssistantEntity>, layout: HomeLayoutMode): HomeAssistantEntries {
    val repository: AssistantRepository = koinInject()
    val sessions: SessionRepository = koinInject()
    val owners = remember(assistants) { assistants.map { it.openingOwner }.toSet() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val restoreRevision by ProcessWriteGate.restoreChanges.collectAsStateWithLifecycle()
    val visibility by key(repository, restoreRevision) {
        produceState(HomeVisibilitySnapshot(), owners, lifecycle) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                if (ProcessWriteGate.restoring) return@repeatOnLifecycle
                repository.observeHomeVisibility(owners.toList())
                    .catch { error ->
                        if (error is CancellationException) throw error
                        io.zer0.common.Logger.w("HomeAssistantEntries", "无法读取助手首页设置", error)
                        value = value.withFailure(owners)
                    }
                    .collect { value = value.withRead(owners, it) }
            }
        }
    }
    val unread by remember(sessions) {
        val flow = if (io.zer0.muse.feature.FeatureFlags.AGENT_BOT) sessions.observeHomeAssistantUnread()
        else kotlinx.coroutines.flow.flowOf(emptySet())
        flow.catch { error ->
            if (error is CancellationException) throw error
            io.zer0.common.Logger.w("HomeAssistantEntries", "无法读取助手未读状态", error)
            emit(emptySet())
        }
    }.collectAsStateWithLifecycle(initialValue = emptySet())
    val visible = assistants.filter { assistant ->
        val owner = assistant.openingOwner
        visibility.isResolved(owner) && assistantListedOnHome(layout, assistant.enabled, visibility.overrideFor(owner))
    }
    return HomeAssistantEntries(visible, unread.intersect(visible.filter { it.enabled }.map { it.id }.toSet()))
}

@Composable
internal fun HomeUnreadDot(modifier: Modifier = Modifier) {
    Box(modifier.size(MuseSpacing.sm).background(MaterialTheme.colorScheme.primary, CircleShape))
}

@Composable
internal fun assistantHomeUnreadDescription(unread: Boolean): String? =
    if (unread) stringResource(R.string.agent_inbox_unread_state) else null
