package io.zer0.muse.ui.onboarding

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import io.zer0.ai.core.ProviderConfig
import io.zer0.muse.R
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.theme.MuseSpacing

@Composable
internal fun Ui106OnboardModelPage(
    setup: FirstChatModelSetup?,
    enabled: Boolean,
    error: Int?,
    onBack: () -> Unit,
    onAdvance: (useLocalDownloads: Boolean) -> Unit,
    onOpenProvider: (ProviderConfig, chooseDefault: Boolean) -> Unit,
    onAdd: () -> Unit,
) {
    val ready = setup?.status == FirstChatModelStatus.READY
    val candidate = setup?.providerWithChoices
    val editable = setup?.providerToEdit
    val unreadable = setup?.status == FirstChatModelStatus.STORAGE_UNREADABLE
    val nextSendDisclosure = setup?.let { resolveNextSendModelDisclosure(it) }
    OnboardingPaperPage(
        page = 3,
        enabled = enabled,
        error = error,
        onBack = onBack,
        primaryLabel = when {
            ready -> R.string.onboarding_first_run_continue
            candidate != null -> R.string.ux89_first_choose_model
            editable != null -> R.string.ux89_first_open_provider
            else -> R.string.settings_provider_add
        },
        onPrimary = {
            when {
                ready -> onAdvance(false)
                candidate != null -> onOpenProvider(candidate, true)
                editable != null -> onOpenProvider(editable, false)
                else -> onAdd()
            }
        },
        primaryEnabled = setup != null && !unreadable,
        primaryLoading = setup == null || !enabled,
        secondaryLabel = if (ready) R.string.settings_provider_add else R.string.onboarding_paper_defer,
        onSecondary = { if (ready) onAdd() else onAdvance(false) },
        secondaryHint = if (ready) null else R.string.ux89_first_resume_in_settings,
    ) {
        PaperTitle(R.string.ui106_onboard_model_title)
        PaperSection(R.string.settings_paper_providers)
        if (setup == null) {
            MuseSpinner(Modifier.padding(top = MuseSpacing.sm))
        } else {
            Box(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
                val model = setup.selectedModel
                if (ready && model != null) {
                    Ui106OnboardModelName(model.name.ifBlank { model.id })
                    val disclosure = nextSendDisclosure
                    if (disclosure?.modelName != null) {
                        val readyText = if (disclosure.providerName != null) {
                            stringResource(R.string.audit11_next_send_ready, disclosure.modelName, disclosure.providerName)
                        } else {
                            stringResource(R.string.audit11_next_send_ready_model, disclosure.modelName)
                        }
                        Text(
                            readyText,
                            modifier = Modifier.padding(top = MuseSpacing.sm),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else if (!ready) {
                    PaperDescription(setup.status.firstChatSetupMessage)
                }
            }
            if (!ready && !unreadable && (candidate != null || editable != null)) {
                MuseCapsuleButton(
                    text = stringResource(R.string.settings_provider_add),
                    onClick = onAdd,
                    enabled = enabled,
                    fillWidth = false,
                    variant = IosCapsuleButtonVariant.Text,
                    labelMaxLines = 3,
                    modifier = Modifier.padding(top = MuseSpacing.sm),
                )
            }
        }
        PaperSection(R.string.ui106_onboard_on_device)
        PaperRow(
            label = stringResource(R.string.ui106_onboard_local_models),
            icon = MuseIcons.deviceMobile,
            enabled = enabled,
            onClick = { onAdvance(true) },
        )
    }
}
