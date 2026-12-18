package io.zer0.muse.ui.groupchat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import io.zer0.ai.core.ModelReference
import io.zer0.ai.core.ProviderConfig
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.groupchat.GroupChatModelRoute
import io.zer0.muse.data.groupchat.groupChatModels
import io.zer0.muse.data.groupchat.resolveGroupChatModel
import io.zer0.muse.ui.assistant.ModelSwitchSheet
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.MuseActionSheetRow
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes

@Composable
internal fun GroupMemberModelsDialog(
    chatId: String,
    members: List<AssistantEntity>,
    providers: List<ProviderConfig>,
    activeProviderId: String?,
    selectedModelId: String?,
    strictDefault: Boolean,
    onSave: suspend (String, ModelReference?) -> Boolean,
    onDismiss: () -> Unit,
) {
    var memberId by rememberSaveable(chatId) { mutableStateOf<String?>(null) }
    var browsingProviderId by rememberSaveable(chatId) { mutableStateOf<String?>(null) }
    var pendingProviderId by rememberSaveable(chatId) { mutableStateOf<String?>(null) }
    var pendingModelId by rememberSaveable(chatId) { mutableStateOf<String?>(null) }
    var confirming by rememberSaveable(chatId) { mutableStateOf(false) }
    val target = members.firstOrNull { it.id == memberId }
    val globalModel = resolveGroupChatModel(null, providers, activeProviderId, selectedModelId, strictDefault)

    fun confirm(route: ModelReference?) {
        pendingProviderId = route?.providerId
        pendingModelId = route?.modelId
        confirming = true
    }

    if (target == null) {
        MuseDialog(
            title = stringResource(R.string.groupchat_edit_provider_title),
            onDismissRequest = onDismiss,
            dismissText = stringResource(R.string.common_close),
            onDismiss = onDismiss,
            content = {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(MusePaddings.itemGap),
                ) {
                    if (memberId != null || members.isEmpty()) {
                        Text(
                            stringResource(
                                if (members.isEmpty()) R.string.groupchat_model_no_members else R.string.groupchat_model_member_changed,
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    if (members.isNotEmpty()) {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            shape = MuseShapes.medium,
                        ) {
                            Column {
                                members.forEachIndexed { index, member ->
                                    if (index > 0) HorizontalDivider(thickness = MuseBorderWidth.hairline)
                                    val model = resolveGroupChatModel(member, providers, activeProviderId, selectedModelId, strictDefault)
                                    MuseListItem(
                                        modifier = Modifier.testTag("ui106-group-model-member-${member.id}"),
                                        leadingContent = { GroupMentionAvatar(member) },
                                        headlineContent = { Text(member.name) },
                                        supportingContent = { Text(groupModelLabel(model, followsGlobal = member.followsGlobalModel())) },
                                        trailingContent = {
                                            Icon(
                                                imageVector = MuseIcons.chevronRight,
                                                contentDescription = null,
                                                modifier = Modifier.size(MuseIconSizes.iconSmall),
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        },
                                        onClick = {
                                            memberId = member.id
                                            browsingProviderId = model?.provider?.id ?: member.providerId
                                            confirming = false
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            },
        )
        return
    }

    if (confirming) {
        val providerId = pendingProviderId
        val modelId = pendingModelId
        val route = if (providerId != null && modelId != null) ModelReference(providerId, modelId) else null
        val provider = providers.firstOrNull { it.id == providerId }
        val model = provider?.models?.firstOrNull { it.id == modelId }
        val caption = if (route == null) {
            groupModelLabel(globalModel, followsGlobal = true)
        } else {
            stringResource(R.string.live_model_label, provider?.displayName ?: route.providerId, model?.name ?: route.modelId)
        }
        GroupChatManagementDialog(
            title = target.name,
            confirmText = stringResource(R.string.common_save),
            onDismiss = { confirming = false },
            onSubmit = {
                if (onSave(target.id, route)) {
                    onDismiss()
                    GroupChatFormResult.SAVED
                } else {
                    GroupChatFormResult.FAILED
                }
            },
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap)) {
                    Text(caption, style = MaterialTheme.typography.bodyLarge)
                    Text(stringResource(R.string.groupchat_model_assistant_scope), style = MaterialTheme.typography.bodyMedium)
                }
            },
        )
        return
    }

    val options = providers.filter { it.enabled }.map { it.copy(models = it.groupChatModels()) }
    val browsingProvider = options.firstOrNull { it.id == browsingProviderId } ?: options.firstOrNull()
    val current = resolveGroupChatModel(target, providers, activeProviderId, selectedModelId, strictDefault)
    ModelSwitchSheet(
        providers = options,
        activeProviderId = browsingProvider?.id,
        selectedModelId = current?.takeIf { !target.followsGlobalModel() && it.provider.id == browsingProvider?.id }?.model?.id,
        onPickProvider = { browsingProviderId = it },
        onPickModel = { modelId ->
            browsingProvider?.let { provider ->
                val selected = modelId ?: provider.models.firstOrNull()?.id
                if (selected != null) confirm(ModelReference(provider.id, selected))
            }
        },
        onRefreshModels = null,
        isFetchingModels = false,
        fetchModelsError = null,
        onDismiss = { if (!confirming) memberId = null },
        contentHeader = {
            Text(target.name, style = MaterialTheme.typography.titleSmall)
            Text(
                groupModelLabel(current, followsGlobal = target.followsGlobalModel()),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(bottom = MusePaddings.tightGap),
            )
            MuseActionSheetRow(text = stringResource(R.string.groupchat_model_use_global), icon = MuseIcons.memoryChip) {
                confirm(null)
            }
        },
        markDefaultWhenUnspecified = false,
    )
}

@Composable
private fun groupModelLabel(route: GroupChatModelRoute?, followsGlobal: Boolean): String = when {
    route == null && followsGlobal -> stringResource(R.string.groupchat_model_global_unavailable)
    route == null -> stringResource(R.string.groupchat_model_binding_unavailable)
    followsGlobal -> stringResource(R.string.groupchat_model_following_global, route.provider.displayName, route.model.name)
    else -> stringResource(R.string.live_model_label, route.provider.displayName, route.model.name)
}

private fun AssistantEntity.followsGlobalModel(): Boolean = providerId.isNullOrBlank() && modelId.isNullOrBlank()
