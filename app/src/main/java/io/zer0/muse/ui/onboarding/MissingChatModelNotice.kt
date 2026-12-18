package io.zer0.muse.ui.onboarding

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import io.zer0.ai.core.ProviderConfig
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.settings.PresetProviderPickerDialog
import io.zer0.muse.ui.settings.ProviderEditPage
import io.zer0.muse.ui.settings.ToolPkgProviderEditor
import io.zer0.muse.ui.settings.createCustomProviderDraft
import io.zer0.muse.ui.settings.instantiateProviderPreset
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing

@get:StringRes
internal val FirstChatModelStatus.firstChatSetupMessage: Int
    get() = when (this) {
        FirstChatModelStatus.READY -> R.string.ux89_first_model_ready
        FirstChatModelStatus.NO_PROVIDER -> R.string.ux89_first_no_provider
        FirstChatModelStatus.PROVIDER_NEEDS_SETUP -> R.string.ux89_first_provider_needs_setup
        FirstChatModelStatus.PROVIDER_DISABLED -> R.string.ux89_first_provider_disabled
        FirstChatModelStatus.NO_CHAT_MODELS -> R.string.ux89_first_no_chat_models
        FirstChatModelStatus.MODEL_NOT_SELECTED -> R.string.ux89_first_model_not_selected
        FirstChatModelStatus.MODEL_DISABLED -> R.string.ux89_first_model_disabled
        FirstChatModelStatus.MODEL_UNAVAILABLE -> R.string.ux89_first_model_unavailable
        FirstChatModelStatus.STORAGE_UNREADABLE -> R.string.provider_storage_unreadable
    }

@Composable
internal fun MissingChatModelNotice(
    setup: FirstChatModelSetup,
    onOpenProviders: () -> Unit,
    onAddProvider: () -> Unit,
    onEditProvider: (ProviderConfig) -> Unit,
    onPickModel: ((providerId: String) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val choiceProviderId = setup.providerWithChoices?.id
    val canPick = choiceProviderId != null && onPickModel != null
    val providerToEdit = setup.providerToEdit.takeIf { choiceProviderId == null }
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainer,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = MuseShapes.medium,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = MuseSpacing.md, vertical = MuseSpacing.sm),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = MuseIcons.alertCircle,
                    contentDescription = null,
                    modifier = Modifier.size(MuseIconSizes.iconSmall),
                )
                Text(
                    text = stringResource(setup.status.firstChatSetupMessage),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            MuseCapsuleButton(
                text = stringResource(
                    when {
                        canPick -> R.string.ux89_first_choose_model
                        providerToEdit != null -> R.string.ux89_first_open_provider
                        setup.status == FirstChatModelStatus.NO_PROVIDER -> R.string.settings_provider_add
                        else -> R.string.settings_paper_providers
                    },
                ),
                onClick = {
                    when {
                        choiceProviderId != null && onPickModel != null -> onPickModel(choiceProviderId)
                        providerToEdit != null -> onEditProvider(providerToEdit)
                        setup.status == FirstChatModelStatus.NO_PROVIDER -> onAddProvider()
                        else -> onOpenProviders()
                    }
                },
                variant = IosCapsuleButtonVariant.Text,
                fillWidth = false,
                labelMaxLines = 3,
                modifier = Modifier.align(Alignment.End),
            )
        }
    }
}

@Composable
internal fun FirstChatProviderPicker(onDismiss: () -> Unit, onAdd: (ProviderConfig) -> Unit) {
    PresetProviderPickerDialog(
        onDismiss = onDismiss,
        onPickPreset = { onAdd(instantiateProviderPreset(it)) },
        onPickCustom = { onAdd(createCustomProviderDraft()) },
    )
}

@Composable
internal fun FirstChatProviderEditor(
    config: ProviderConfig,
    settings: SettingsRepository,
    isNew: Boolean,
    chooseDefault: Boolean,
    onBack: () -> Unit,
) {
    if (config.toolPkg != null) {
        ToolPkgProviderEditor(config, isNew, chooseDefault, settings, onBack)
    } else {
        ProviderEditPage(
            config = config,
            isNew = isNew,
            isFromPreset = isNew && config.specId != null,
            settings = settings,
            beginDefaultSelection = chooseDefault,
            returnAfterDefaultChoice = true,
            onDismiss = onBack,
        )
    }
}
