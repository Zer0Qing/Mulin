package io.zer0.muse.ui.assistant

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.data.assistant.UserPersonaSelection
import io.zer0.muse.data.assistant.UserPersonaStore
import io.zer0.muse.ui.common.form.MuseChoiceRow
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.navigation.MuseTopBar
import io.zer0.muse.ui.common.navigation.MuseTopBarIconButton
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.MuseDialogWindowEffect
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MusePageWidths
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import org.koin.compose.koinInject

@Composable
internal fun UserPersonaEditor(
    assistantId: String,
    assistantName: String,
    onDismiss: () -> Unit,
    store: UserPersonaStore = koinInject(),
) = key(store, assistantId) {
    val flow = remember { store.observeSelection(assistantId) }
    val selection by flow.collectAsStateWithLifecycle(initialValue = UserPersonaSelection())
    val scope = rememberCoroutineScope()
    val state = remember { UserPersonaPickerState(store, assistantId, scope) }
    UserPersonaPickerPage(assistantName, selection, state, onDismiss)
    UserPersonaPickerPanel(state)
}

@Composable
private fun UserPersonaPickerPage(
    assistantName: String,
    selection: UserPersonaSelection,
    state: UserPersonaPickerState,
    onDismiss: () -> Unit,
) {
    val title = stringResource(R.string.user_persona_section)
    val focus = remember { FocusRequester() }
    val returnTo = state.returnFocus
    val close = { if (!state.busy && state.panel == null) onDismiss() }
    Dialog(
        onDismissRequest = close,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        MuseDialogWindowEffect(forceFullScreen = true)
        Surface(
            modifier = Modifier.fillMaxSize().semantics { paneTitle = title },
            color = MaterialTheme.colorScheme.background,
        ) {
            Column(Modifier.fillMaxSize()) {
                MuseTopBar(
                    title = title,
                    titleModifier = Modifier.semantics { heading() },
                    onBack = close,
                    backEnabled = !state.busy,
                    actions = {
                        MuseTopBarIconButton(
                            icon = MuseIcons.plus,
                            contentDescription = stringResource(R.string.user_persona_new),
                            onClick = state::openCreate,
                            enabled = !state.busy,
                            modifier = Modifier.restorePersonaFocus(focus, returnTo == PersonaPickerFocus.Create)
                                .personaIconFocus(),
                        )
                    },
                )
                if (state.panel == null) {
                    state.error?.let { error ->
                        UserPersonaPickerErrorText(
                            error = error,
                            modifier = Modifier.align(Alignment.CenterHorizontally)
                                .widthIn(max = MusePageWidths.list)
                                .fillMaxWidth()
                                .padding(horizontal = MusePaddings.screen, vertical = MuseSpacing.sm),
                        )
                    }
                }
                Column(
                    modifier = Modifier.align(Alignment.CenterHorizontally)
                        .widthIn(max = MusePageWidths.list)
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = MusePaddings.screen, vertical = MuseSpacing.sm),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                ) {
                    PersonaPickerChoices(assistantName, selection, state, focus)
                    Text(
                        stringResource(R.string.ui106_graph_profile_model_use),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        LaunchedEffect(returnTo) {
            if (returnTo != null) {
                withFrameNanos { }
                focus.requestFocus()
                state.returnFocus = null
            }
        }
    }
}

@Composable
private fun PersonaPickerChoices(
    assistantName: String,
    selection: UserPersonaSelection,
    state: UserPersonaPickerState,
    focus: FocusRequester,
) {
    val returnTo = state.returnFocus
    val actionTarget = (returnTo as? PersonaPickerFocus.Actions)?.id
    val restoreToSelection = returnTo is PersonaPickerFocus.Selection ||
        (actionTarget != null && selection.personas.none { it.id == actionTarget })
    val removedId = (returnTo as? PersonaPickerFocus.Selection)?.removedId
    val selectedId = selection.selected?.id
    val focusSelectionId = if (restoreToSelection) selectedId?.takeUnless { it == removedId } else null
    CardGroup(
        modifier = Modifier.selectableGroup(),
        title = {
            Text(
                if (assistantName.isBlank()) {
                    stringResource(R.string.paper_home_current_assistant)
                } else {
                    stringResource(R.string.user_persona_picker_scope, assistantName)
                },
            )
        },
    ) {
        content {
            MuseChoiceRow(
                title = stringResource(R.string.user_persona_use_global),
                modifier = Modifier.fillMaxWidth()
                    .restorePersonaFocus(focus, restoreToSelection && focusSelectionId == null),
                selected = selectedId == null,
                enabled = !state.busy,
                onClick = { if (selectedId != null) state.select(null) },
            )
        }
        selection.personas.forEach { persona ->
            content(key = persona.id) {
                val selected = persona.id == selectedId
                Row(
                    modifier = Modifier.fillMaxWidth().clip(MuseShapes.medium).background(
                        if (selected) MaterialTheme.colorScheme.surfaceContainerHigh
                        else MaterialTheme.colorScheme.surface,
                    ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MuseChoiceRow(
                        title = persona.name,
                        modifier = Modifier.weight(1f).restorePersonaFocus(focus, persona.id == focusSelectionId),
                        selected = selected,
                        enabled = !state.busy,
                        onClick = { if (!selected) state.select(persona.id) },
                    )
                    MuseTopBarIconButton(
                        icon = MuseIcons.moreHorizontal,
                        contentDescription = stringResource(R.string.user_persona_picker_actions, persona.name),
                        modifier = Modifier.restorePersonaFocus(focus, persona.id == actionTarget).personaIconFocus(),
                        solid = false,
                        enabled = !state.busy,
                        onClick = { state.openActions(persona) },
                    )
                }
            }
        }
    }
}

private fun Modifier.restorePersonaFocus(focus: FocusRequester, restore: Boolean): Modifier =
    if (restore) focusRequester(focus) else this

@Composable
private fun Modifier.personaIconFocus(): Modifier {
    var focused by remember { mutableStateOf(false) }
    val outline = if (focused) {
        Modifier.border(MuseBorderWidth.thin, MaterialTheme.colorScheme.onSurface, CircleShape)
    } else {
        Modifier
    }
    return then(outline).onFocusChanged { focused = it.isFocused }
}
