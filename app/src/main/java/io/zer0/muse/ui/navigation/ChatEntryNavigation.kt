package io.zer0.muse.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import io.zer0.muse.R
import io.zer0.muse.ui.chat.ChatViewModel
import io.zer0.muse.ui.common.feedback.MuseToast
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@Composable
internal fun NavHostController.rememberOpenConversationSource(
    entry: NavBackStackEntry,
    viewModel: ChatViewModel,
): (String, String?) -> Unit {
    val scope = rememberCoroutineScope()
    var pending by remember(entry) { mutableStateOf<Job?>(null) }
    return { sessionId, messageId ->
        if (currentBackStackEntry == entry && pending?.isActive != true) {
            pending = scope.launch {
                val opened = viewModel.openSearchResult(sessionId, messageId)
                if (currentBackStackEntry == entry) {
                    if (opened) navigateSingleTop(ChatDetailRoute)
                    else MuseToast.show(context.getString(R.string.chat_open_session_failed))
                }
            }
        }
    }
}

@Composable
internal fun NavHostController.rememberSendQuickNote(
    entry: NavBackStackEntry,
    viewModel: ChatViewModel,
): (String) -> Unit {
    var pending by remember(entry) { mutableStateOf<Job?>(null) }
    var opened by remember(entry) { mutableStateOf(false) }
    DisposableEffect(entry) {
        onDispose { if (!opened) pending?.cancel() }
    }
    return { text ->
        if (currentBackStackEntry == entry && pending?.isActive != true) {
            opened = false
            pending = viewModel.sendToNewChat(text) {
                if (currentBackStackEntry == entry) {
                    opened = true
                    navigateSingleTop(ChatDetailRoute)
                }
            }
        }
    }
}

