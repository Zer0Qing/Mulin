package io.zer0.muse.ui.screen

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.common.resultOf
import io.zer0.muse.data.HomeLaunchPreferences
import io.zer0.muse.data.HomeLayoutMode
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantOpeningOwner
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.assistant.AssistantRepository.Companion.BUILT_IN_ASSISTANT_ID
import io.zer0.muse.data.assistant.assistantListedOnHome
import io.zer0.muse.data.assistant.openingOwner
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.feature.FeatureFlags
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import org.koin.compose.koinInject

internal data class DrawerAssistants(
    val visible: List<AssistantEntity> = emptyList(),
    val primary: AssistantOpeningOwner? = null,
    val unread: Set<String> = emptySet(),
)

private fun <T> Flow<T>.drawerRead(): Flow<T?> {
    val nullable: Flow<T?> = this
    return nullable.catch { error ->
        Logger.w("DrawerHome", "Could not load assistant shortcuts (${error.javaClass.simpleName})")
        emit(null)
    }
}

private fun AssistantRepository.drawerRoster(
    active: AssistantOpeningOwner?,
    previous: AssistantOpeningOwner?,
    primaryId: String,
): Flow<List<AssistantEntity>?> = observeAll.onStart { emit(emptyList()) }.map { list ->
    list.ifEmpty {
        val main = primaryId.ifBlank { BUILT_IN_ASSISTANT_ID }
        val ids = listOfNotNull(active?.id, previous?.id, main).distinct()
        val known = ids.mapNotNull { getById(it) }
        if (known.any { it.enabled }) known else getAll()
    }.distinctBy { it.id }
}.drawerRead()

@Composable
internal fun rememberDrawerAssistants(
    repository: AssistantRepository,
    settings: SettingsRepository,
    preferences: HomeLaunchPreferences,
    active: AssistantOpeningOwner?,
    generation: Long,
    showing: Boolean,
): DrawerAssistants = key(repository, preferences.spaceId, generation) {
    if (ProcessWriteGate.restoring || generation != ProcessWriteGate.generation) {
        DrawerAssistants()
    } else {
        rememberDrawerAssistantsInSpace(repository, settings, preferences, active, showing)
    }
}

@Composable
private fun rememberDrawerAssistantsInSpace(
    repository: AssistantRepository,
    settings: SettingsRepository,
    preferences: HomeLaunchPreferences,
    active: AssistantOpeningOwner?,
    showing: Boolean,
): DrawerAssistants {
    val sessions: SessionRepository = koinInject()
    // Start unread tracking when home mounts, even before the first drawer gesture.
    val unread by remember(sessions) {
        if (FeatureFlags.AGENT_BOT) sessions.observeHomeAssistantUnread().drawerRead()
        else kotlinx.coroutines.flow.flowOf(emptySet<String>())
    }.collectAsStateWithLifecycle(initialValue = null)
    if (!showing) return DrawerAssistants()
    val space by remember(settings) { settings.currentSpaceIdFlow.drawerRead() }.collectAsStateWithLifecycle(initialValue = null)
    if (space != preferences.spaceId) return DrawerAssistants()
    val config by remember(settings) { settings.proactiveMessageConfigFlow.drawerRead() }
        .collectAsStateWithLifecycle(initialValue = null)
    val primaryId = config?.agentId ?: return DrawerAssistants()
    val previous = preferences.previousAssistant()
    // An ordinary chat can have no loaded assistant list. Resolve the preferred room
    // from storage while waiting for the full list, independently of home visibility.
    return key(active, previous, primaryId) {
        val roster by remember(repository) { repository.drawerRoster(active, previous, primaryId) }
            .collectAsStateWithLifecycle(initialValue = null)
        val assistants = roster.orEmpty()
        val current = assistants.firstOrNull { it.openingOwner == active }?.id
        val primary = drawerShortcut(assistants, current, previous, primaryId)?.openingOwner
        drawerAssistantPresentation(repository, assistants, primary, unread.orEmpty())
    }
}

@Composable
private fun drawerAssistantPresentation(
    repository: AssistantRepository,
    assistants: List<AssistantEntity>,
    primary: AssistantOpeningOwner?,
    unread: Set<String>,
): DrawerAssistants {
    if (assistants.isEmpty()) return DrawerAssistants()
    val owners = assistants.map { it.openingOwner }
    // A pending or failed visibility read never authorizes an avatar, name or unread marker.
    val approved = key(owners) {
        remember(repository) { repository.observeHomeVisibility(owners).drawerRead() }
            .collectAsStateWithLifecycle(initialValue = null).value
    } ?: return DrawerAssistants(primary = primary)
    val visible = assistants.filter { assistant ->
        assistantListedOnHome(HomeLayoutMode.DRAWER, assistant.enabled, approved[assistant.openingOwner])
    }
    return DrawerAssistants(visible, primary, unread.intersect(visible.filter { it.enabled }.map { it.id }.toSet()))
}

internal suspend fun AssistantRepository.canOpenDrawerAssistant(
    owner: AssistantOpeningOwner,
    settings: SettingsRepository,
    spaceId: String,
    generation: Long,
): Boolean = resultOf {
    if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) return@resultOf false
    val assistant = getById(owner.id)
    assistant?.enabled == true && assistant.openingOwner == owner && settings.currentSpaceIdFlow.first() == spaceId &&
        !ProcessWriteGate.restoring && ProcessWriteGate.generation == generation
}.onError { _, error ->
    Logger.w("DrawerHome", "Could not confirm the assistant (${error?.javaClass?.simpleName})")
}.getOrNull() == true
