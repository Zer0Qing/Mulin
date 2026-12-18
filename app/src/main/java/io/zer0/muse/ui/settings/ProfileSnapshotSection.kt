package io.zer0.muse.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.memory.fact.FactDbProvider
import io.zer0.memory.fact.ProfileSection
import io.zer0.memory.fact.ProfileSnapshotDao
import io.zer0.memory.fact.ProfileSnapshotEntity
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.switchItem
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

/**
 * 「系统提炼的画像」区 —— 展示自动画像快照、提供总开关与逐段人工覆盖。
 *
 * 手填字段永远优先；关掉开关后注入立即回到只用手填画像，快照数据保留不删。
 */
@Composable
internal fun ProfileSnapshotSection() {
    val settings: SettingsRepository = koinInject()
    val factDbProvider: FactDbProvider = koinInject()
    val scope = rememberCoroutineScope()

    val chatPrefs by settings.chatPreferencesFlow.collectAsStateWithLifecycle(initialValue = null)
    val enabled = chatPrefs?.profileSnapshotEnabled ?: true

    val spaces: io.zer0.memory.space.MemorySpaceRepository = koinInject()
    val spaceList by remember(spaces) { spaces.observeSpaces() }.collectAsStateWithLifecycle(initialValue = emptyList())
    val active by settings.currentSpaceIdFlow.collectAsStateWithLifecycle(initialValue = null)
    val spaceId = active?.ifBlank { "default" } ?: return
    val spaceName = spaceList.firstOrNull { it.id == spaceId }?.name
        ?: if (spaceId == "default") stringResource(R.string.memory_space_default_name) else stringResource(R.string.common_load_failed)
    val error = stringResource(R.string.memory_audit_save_failed)
    var snapshots by remember(spaceId) { mutableStateOf<List<ProfileSnapshotEntity>>(emptyList()) }
    var reload by remember { mutableIntStateOf(0) }
    var readFailed by remember(spaceId) { mutableStateOf(false) }
    LaunchedEffect(spaceId, reload) {
        val rows = resultOf {
            factDbProvider.getFactDb("default").profileSnapshotDao()
                .getByScopeAndSpace("main", spaceId)
        }.onError { msg, t -> Logger.w("ProfileSnapshotSection", "读画像快照失败: $msg", t) }
            .getOrNull()
        readFailed = rows == null
        if (rows != null) snapshots = rows.sortedBy { sectionOrderIndex(it.section) }
    }

    var overrideTarget by remember(spaceId) { mutableStateOf<ProfileSnapshotEntity?>(null) }

    CardGroup(title = { Text(stringResource(R.string.settings_user_profile_auto_section) + " · " + spaceName) }) {
        switchItem(
            key = "profile_snapshot_toggle",
            title = stringResource(R.string.settings_user_profile_auto_switch),
            checked = enabled,
            onCheckedChange = { on ->
                scope.launch { settings.updateChatPreferences { it.copy(profileSnapshotEnabled = on) } }
            },
        )
        if (readFailed) {
            item(
                key = "profile_snapshot_retry",
                headlineContent = { Text(stringResource(R.string.common_load_failed)) },
                trailingContent = { Text(stringResource(R.string.common_retry)) },
                onClick = { reload++ },
            )
        } else if (snapshots.isEmpty()) {
            item(
                key = "profile_snapshot_empty",
                headlineContent = {
                    Text(
                        text = stringResource(R.string.settings_user_profile_auto_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
            )
        }
        snapshots.forEach { row ->
            val body = row.manualContent?.takeIf { it.isNotBlank() } ?: row.autoContent
            if (body.isBlank() && row.manualContent.isNullOrBlank()) return@forEach
            item(
                key = "snapshot_${row.section}",
                headlineContent = {
                    ProfileSnapshotRow(
                        row = row,
                        body = body,
                        onOverride = { overrideTarget = row },
                        onRevert = {
                            scope.launch {
                                val reverted = resultOf {
                                    saveSnapshot(settings, factDbProvider.getFactDb("default").profileSnapshotDao(), row, null)
                                }.getOrNull() == true
                                if (reverted) reload++ else MuseToast.show(error)
                            }
                        },
                    )
                },
            )
        }
    }

    overrideTarget?.let { target ->
        ProfileSnapshotOverrideDialog(
            target = target,
            onSave = { value ->
                saveSnapshot(settings, factDbProvider.getFactDb("default").profileSnapshotDao(), target, value)
            },
            onDone = { overrideTarget = null },
            onSaved = { reload++ },
        )
    }
}

@Composable
private fun ProfileSnapshotRow(row: ProfileSnapshotEntity, body: String, onOverride: () -> Unit, onRevert: () -> Unit) {
    val overridden = !row.manualContent.isNullOrBlank()
    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
        Text(
            text = stringResource(profileSectionTitle(row.section)),
            style = MaterialTheme.typography.titleSmall,
        )
        Text(
            text = body,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = stringResource(
                if (overridden) {
                    R.string.settings_user_profile_auto_revert
                } else {
                    R.string.settings_user_profile_auto_override
                },
            ),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier
                .clickable { if (overridden) onRevert() else onOverride() }
                .padding(vertical = MuseSpacing.xs),
        )
    }
}

@Composable
internal fun ProfileSnapshotOverrideDialog(
    target: ProfileSnapshotEntity,
    onSave: suspend (String) -> Boolean,
    onDone: () -> Unit,
    onSaved: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var draft by androidx.compose.runtime.saveable.rememberSaveable(target.id, target.spaceId) { mutableStateOf(target.autoContent) }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    MuseDialog(
        onDismissRequest = { if (!saving) onDone() },
        title = stringResource(R.string.settings_user_profile_auto_override),
        content = {
            Column {
                MuseTextField(
                    enabled = !saving,
                    value = draft,
                    onValueChange = { draft = it },
                    label = { Text(stringResource(profileSectionTitle(target.section))) },
                    minLines = 3,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (failed) Text(stringResource(R.string.memory_audit_save_failed), color = MaterialTheme.colorScheme.error)
            }
        },
        confirmText = stringResource(R.string.common_save),
        confirmEnabled = !saving && draft.isNotBlank(),
        onConfirm = {
            val value = draft.trim()
            saving = true
            scope.launch {
                val saved = resultOf { onSave(value) }.getOrNull() == true
                saving = false
                failed = !saved
                if (saved) {
                    onSaved()
                    onDone()
                }
            }
        },
        dismissText = stringResource(R.string.common_cancel),
        onDismiss = { if (!saving) onDone() },
    )
}

private fun sectionOrderIndex(section: String): Int = ProfileSection.ORDER.indexOf(section).takeIf { it >= 0 } ?: Int.MAX_VALUE

@Composable
private fun profileSectionTitle(section: String): Int = when (section) {
    ProfileSection.IDENTITY_SETTINGS -> R.string.profile_section_identity
    ProfileSection.RELATIONSHIP_SETTINGS -> R.string.profile_section_relationship
    ProfileSection.STABLE_FACTS -> R.string.profile_section_stable
    ProfileSection.INTERACTION_PREFERENCES -> R.string.profile_section_interaction
    ProfileSection.RECENT_INTERACTIONS -> R.string.profile_section_recent
    ProfileSection.UNCERTAIN_NOTES -> R.string.profile_section_uncertain
    else -> R.string.profile_section_stable
}

internal suspend fun saveSnapshot(
    settings: SettingsRepository,
    dao: ProfileSnapshotDao,
    target: ProfileSnapshotEntity,
    content: String?,
): Boolean {
    val active = settings.currentSpaceIdFlow.first().ifBlank { "default" }
    if (target.scope != "main" || target.spaceId != active) return false
    return dao.setManualContent(target.scope, active, target.section, content) == 1
}
