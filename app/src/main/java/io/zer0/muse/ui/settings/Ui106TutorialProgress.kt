package io.zer0.muse.ui.settings

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext

private const val PROGRESS_FILE = "settings_tutorial_progress"
private const val OPENED_TOPIC = "opened_topic"
private const val READ_TOPICS = "read_topics"

internal data class Ui106TutorialProgress(
    val lastOpened: TutorialTopic?,
    val read: Set<String>,
)

@Composable
internal fun rememberUi106TutorialStore(): SharedPreferences {
    val context = LocalContext.current.applicationContext
    return remember(context) { context.getSharedPreferences(PROGRESS_FILE, Context.MODE_PRIVATE) }
}

private fun SharedPreferences.ui106TutorialProgress() = Ui106TutorialProgress(
    lastOpened = getString(OPENED_TOPIC, null)?.let(TutorialTopic::fromRoute),
    read = getStringSet(READ_TOPICS, emptySet()).orEmpty().toSet(),
)

@Composable
internal fun rememberUi106TutorialProgress(store: SharedPreferences): Ui106TutorialProgress {
    var progress by remember(store) { mutableStateOf(store.ui106TutorialProgress()) }
    DisposableEffect(store) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            progress = store.ui106TutorialProgress()
        }
        store.registerOnSharedPreferenceChangeListener(listener)
        progress = store.ui106TutorialProgress()
        onDispose { store.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return progress
}

internal fun SharedPreferences.openUi106TutorialTopic(topic: TutorialTopic) {
    edit().putString(OPENED_TOPIC, topic.name).apply()
}

internal fun SharedPreferences.updateUi106TutorialRead(topic: TutorialTopic, read: Boolean) {
    val current = ui106TutorialProgress().read
    val next = if (read) current + topic.name else current - topic.name
    edit().putStringSet(READ_TOPICS, next).apply()
}
