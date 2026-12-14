package io.zer0.muse.ui.onboarding

import androidx.annotation.StringRes
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.lifecycle.ViewModel
import io.zer0.muse.R
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.accentColors

internal enum class Ui106OnboardPurpose(
    @StringRes val title: Int,
    @StringRes val prompt: Int,
    val icon: ImageVector,
) {
    LEARN(R.string.ui106_onboard_learn, R.string.ui106_onboard_prompt_learn, MuseIcons.bookOpen),
    WRITE(R.string.ui106_onboard_write, R.string.ui106_onboard_prompt_write, MuseIcons.edit),
    ASK(R.string.ui106_onboard_ask, R.string.ui106_onboard_prompt_ask, MuseIcons.chat),
}

internal class Ui106OnboardPurposeState : ViewModel() {
    var purpose by mutableStateOf<Ui106OnboardPurpose?>(null)
}

@Composable
internal fun Ui106OnboardPurposeOptions(
    purpose: Ui106OnboardPurpose?,
    enabled: Boolean,
    onSelect: (Ui106OnboardPurpose) -> Unit,
) {
    PaperSection(R.string.ui106_onboard_purpose)
    Column(
        modifier = Modifier.fillMaxWidth().selectableGroup(),
        verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
    ) {
        Ui106OnboardPurpose.entries.forEach { option ->
            val selected = purpose == option
            val colors = MaterialTheme.colorScheme
            val accent = MaterialTheme.accentColors.accent
            val interaction = remember { MutableInteractionSource() }
            val focused by interaction.collectIsFocusedAsState()
            val pressed by interaction.collectIsPressedAsState()
            val background = when {
                pressed -> colors.surfaceContainerHigh
                selected -> colors.surfaceContainer
                else -> colors.surface
            }
            val border = when {
                focused -> colors.onSurface
                selected -> accent
                else -> colors.outlineVariant
            }
            Row(
                modifier = Modifier.fillMaxWidth()
                    .clip(MuseShapes.medium)
                    .background(background)
                    .border(if (focused) MuseBorderWidth.medium else MuseBorderWidth.thin, border, MuseShapes.medium)
                    .selectable(
                        selected = selected,
                        interactionSource = interaction,
                        indication = LocalIndication.current,
                        enabled = enabled,
                        role = Role.RadioButton,
                        onClick = { onSelect(option) },
                    )
                    .heightIn(min = MuseIconSizes.touchTarget)
                    .padding(horizontal = MuseSpacing.lg, vertical = MuseSpacing.sm),
                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.md),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(option.icon, null, Modifier.size(MuseIconSizes.iconSmall))
                Text(
                    text = stringResource(option.title),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleSmall,
                    color = if (enabled) colors.onSurface else colors.onSurfaceVariant,
                )
                Box(Modifier.size(MuseIconSizes.iconSmall), contentAlignment = Alignment.Center) {
                    if (selected) {
                        Icon(
                            MuseIcons.check,
                            null,
                            Modifier.size(MuseIconSizes.iconSmallTiny),
                            tint = accent,
                        )
                    }
                }
            }
        }
    }
}
