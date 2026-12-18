package io.zer0.muse.ui.plugin

import android.app.Activity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.MainActivity
import io.zer0.muse.R
import io.zer0.muse.data.plugin.ToolPkgSettingsMethod
import io.zer0.muse.data.plugin.ToolPkgSettingsRejection
import io.zer0.muse.data.plugin.ToolPkgSettingsReview
import io.zer0.muse.data.plugin.requireSettings
import io.zer0.muse.ui.common.CurrentActivityTracker
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.MuseChoiceRow
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicBoolean

internal object ToolPkgSettingsApproval {
    internal class Request(
        val activity: Activity,
        val pkg: String,
        val packageId: String,
        val review: ToolPkgSettingsReview,
    ) {
        val decision = CompletableDeferred<Int?>()
    }

    private val request = MutableStateFlow<Request?>(null)
    private val mcpSettings = MutableSharedFlow<MainActivity>(extraBufferCapacity = 1)
    val mcpSettingsRequests = mcpSettings.asSharedFlow()

    suspend fun <T> withForeground(activity: MainActivity, block: suspend (() -> Boolean) -> T): T {
        val paused = AtomicBoolean(false)
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_DESTROY) paused.set(true)
        }
        return try {
            withContext(Dispatchers.Main.immediate) { activity.lifecycle.addObserver(observer) }
            block { !paused.get() && CurrentActivityTracker.current() === activity && !activity.isFinishing }
        } finally {
            withContext(NonCancellable + Dispatchers.Main.immediate) { activity.lifecycle.removeObserver(observer) }
        }
    }

    suspend fun confirm(activity: MainActivity, label: String, packageId: String, review: ToolPkgSettingsReview) =
        withContext(Dispatchers.Main.immediate) {
            requireSettings(
                CurrentActivityTracker.current() === activity && !activity.isFinishing,
            ) { "Open the app to review this request" }
            val candidate = Request(activity, label, packageId, review)
            requireSettings(request.compareAndSet(null, candidate)) { "Another settings request is awaiting approval" }
            try {
                val selected = withTimeout(35_000) { candidate.decision.await() }
                    ?: throw ToolPkgSettingsRejection("Settings request declined")
                selected.takeIf { it >= 0 }
            } finally {
                request.compareAndSet(candidate, null)
            }
        }

    @Composable
    fun Host(activity: MainActivity) {
        val active by request.collectAsStateWithLifecycle()
        val current = active?.takeIf { it.activity === activity } ?: return
        DisposableEffect(current) {
            onDispose { current.decision.complete(null) }
        }
        val review = current.review
        val choices = review.choices
        val noTarget = choices?.isEmpty() == true
        var selected by remember(current) { mutableStateOf<Int?>(null) }
        val action = when (review.method) {
            ToolPkgSettingsMethod.setSandboxPackageEnabled -> if (review.enableSubpackage) {
                R.string.toolpkg_settings_subpackage_enable
            } else {
                R.string.toolpkg_settings_subpackage_disable
            }
            ToolPkgSettingsMethod.restartMcpWithLogs -> if (noTarget) {
                R.string.toolpkg_settings_mcp_no_target
            } else {
                R.string.toolpkg_settings_mcp_reconnect
            }
            ToolPkgSettingsMethod.writeEnvironmentVariable -> R.string.toolpkg_settings_environment_update
            ToolPkgSettingsMethod.createCharacterCard -> R.string.toolpkg_settings_card_create
            ToolPkgSettingsMethod.updateCharacterCard -> R.string.toolpkg_settings_card_update
            ToolPkgSettingsMethod.deleteCharacterCard -> R.string.toolpkg_settings_card_delete
            ToolPkgSettingsMethod.setActiveCharacterCard -> R.string.toolpkg_settings_card_activate
            ToolPkgSettingsMethod.clearActiveCharacterCard -> R.string.toolpkg_settings_card_clear
            ToolPkgSettingsMethod.importCharacterCardFromTavernJson -> R.string.toolpkg_settings_card_import
            ToolPkgSettingsMethod.setSpeechServicesConfig -> R.string.toolpkg_settings_speech_update
            ToolPkgSettingsMethod.testTtsPlayback -> R.string.toolpkg_settings_speech_test
            ToolPkgSettingsMethod.createModelConfig -> R.string.toolpkg_settings_model_create
            ToolPkgSettingsMethod.updateModelConfig -> R.string.toolpkg_settings_model_update
            ToolPkgSettingsMethod.deleteModelConfig -> R.string.toolpkg_settings_model_delete
            ToolPkgSettingsMethod.setFunctionModelConfig -> R.string.toolpkg_settings_model_select
            ToolPkgSettingsMethod.testModelConfigConnection -> R.string.toolpkg_settings_model_test
            else -> throw ToolPkgSettingsRejection("Settings request has no confirmation")
        }
        MuseDialog(
            onDismissRequest = { current.decision.complete(null) },
            title = stringResource(action),
            confirmText = stringResource(
                when {
                    noTarget -> R.string.toolpkg_settings_mcp_open_settings
                    choices != null -> R.string.toolpkg_settings_mcp_connect_action
                    review.method == ToolPkgSettingsMethod.setSandboxPackageEnabled ->
                        if (review.enableSubpackage) {
                            R.string.toolpkg_settings_subpackage_enable_action
                        } else {
                            R.string.toolpkg_settings_subpackage_disable_action
                        }
                    else -> R.string.toolpkg_settings_approve_once
                },
            ),
            confirmEnabled = choices == null || noTarget || selected != null,
            onConfirm = {
                if (CurrentActivityTracker.current() !== activity || activity.isFinishing) {
                    current.decision.complete(null)
                } else if (noTarget) {
                    mcpSettings.tryEmit(activity)
                    current.decision.complete(-1)
                } else {
                    current.decision.complete(if (choices == null) -1 else selected)
                }
            },
            destructive = review.method in setOf(ToolPkgSettingsMethod.deleteCharacterCard, ToolPkgSettingsMethod.deleteModelConfig),
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                    Text(
                        stringResource(R.string.toolpkg_settings_requested_by, visible(current.pkg)),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(current.packageId, style = MaterialTheme.typography.bodySmall)
                    if (review.subject.isNotBlank()) Text(visible(review.subject), style = MaterialTheme.typography.titleSmall)
                    if (review.detail.isNotBlank()) Text(visible(review.detail), style = MaterialTheme.typography.bodyMedium)
                    choices?.forEachIndexed { index, label ->
                        MuseChoiceRow(title = visible(label), selected = selected == index) { selected = index }
                    }
                    when (review.method) {
                        ToolPkgSettingsMethod.restartMcpWithLogs -> Text(
                            stringResource(
                                if (noTarget) {
                                    R.string.toolpkg_settings_mcp_unavailable_hint
                                } else {
                                    R.string.toolpkg_settings_mcp_notice
                                },
                            ),
                        )
                        ToolPkgSettingsMethod.setSandboxPackageEnabled -> Text(
                            stringResource(
                                if (review.enableSubpackage) {
                                    R.string.toolpkg_settings_subpackage_enable_notice
                                } else {
                                    R.string.toolpkg_settings_subpackage_disable_notice
                                },
                            ),
                        )
                        ToolPkgSettingsMethod.testModelConfigConnection -> Text(stringResource(R.string.toolpkg_settings_model_test_cost))
                        ToolPkgSettingsMethod.testTtsPlayback -> Text(stringResource(R.string.toolpkg_settings_speech_test_notice))
                        ToolPkgSettingsMethod.setFunctionModelConfig -> Text(stringResource(R.string.toolpkg_settings_model_select_notice))
                        ToolPkgSettingsMethod.setActiveCharacterCard -> Text(stringResource(R.string.toolpkg_settings_card_activate_notice))
                        else -> Unit
                    }
                }
            },
        )
    }

    private fun visible(text: String) =
        text.filter { it == '\n' || !it.isISOControl() && Character.getType(it) != Character.FORMAT.toInt() }
}
