package io.zer0.muse.ui.assistant

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.data.assistant.UserPersonaSelection
import io.zer0.muse.data.assistant.UserPersonaStore
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.settings.ChevronRight
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import org.koin.compose.koinInject

@Composable
internal fun UserPersonaCard(assistantId: String, assistantName: String, modifier: Modifier = Modifier) {
    val store: UserPersonaStore = koinInject()
    var sheetOpen by rememberSaveable(assistantId) { mutableStateOf(false) }
    val selection by key(assistantId) {
        val flow = remember(store, assistantId) { store.observeSelection(assistantId) }
        flow.collectAsStateWithLifecycle(initialValue = UserPersonaSelection())
    }
    val selectedName = selection.selected?.name ?: stringResource(R.string.user_persona_none)

    CardGroup(modifier = modifier) {
        item(
            onClick = { sheetOpen = true },
            leadingContent = { Icon(MuseIcons.user, null, Modifier.size(MuseIconSizes.iconMedium)) },
            headlineContent = { Text(stringResource(R.string.user_persona_section)) },
            supportingContent = {
                if (MuseMotion.isReducedMotion()) {
                    Text(selectedName)
                } else {
                    AnimatedContent(targetState = selectedName, label = "selected user profile") { name -> Text(name) }
                }
            },
            trailingContent = { ChevronRight() },
        )
    }

    if (sheetOpen) {
        UserPersonaEditor(assistantId, assistantName, onDismiss = { sheetOpen = false }, store = store)
    }
}
