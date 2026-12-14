package io.zer0.muse.ui.screen

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.core.os.ConfigurationCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.ui.theme.MuseDateFormats
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import java.util.Locale

@Composable
internal fun rememberSessionHistoryAssistantNames(repository: AssistantRepository): State<Map<String, String>> {
    val names = remember(repository) {
        repository.observeAll
            .map { assistants -> assistants.associate { it.id to it.name } }
            .catch { error ->
                Logger.w("SessionHistory", "Could not read conversation assistant names", error)
                emit(emptyMap())
            }
    }
    return names.collectAsStateWithLifecycle(initialValue = emptyMap())
}

@Composable
internal fun sessionHistoryAssistantLabel(name: String?): String {
    if (name == null) return stringResource(R.string.ux91_identity_assistant_unavailable)
    return stringResource(
        R.string.ux91_identity_assistant_name,
        name.ifBlank { stringResource(R.string.chat_delegate_unnamed_assistant) },
    )
}

@Composable
internal fun sessionHistoryTime(timestamp: Long): String {
    val locale = ConfigurationCompat.getLocales(LocalConfiguration.current)[0] ?: Locale.getDefault()
    return remember(timestamp, locale) {
        MuseDateFormats.format(MuseDateFormats.DATE_TIME_FULL_SEC, timestamp, locale)
    }
}
