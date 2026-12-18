package io.zer0.muse.ui.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import io.zer0.muse.R
import io.zer0.muse.data.skill.SkillPackageImporter
import io.zer0.muse.data.skill.SkillRepository
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject

@Composable
internal fun SkillLinkReview(
    url: String,
    onClose: () -> Unit,
    repository: SkillRepository = koinInject(),
    readImmediately: Boolean = false,
) {
    val context = LocalContext.current
    val importer = remember(context, repository) { SkillPackageImporter(context, repository) }
    SkillLinkReviewDialog(url, onClose, readImmediately) { confirm ->
        importer.importReviewedUrl(url, confirm = confirm)
    }
}

@Composable
internal fun SkillLinkReviewDialog(
    url: String,
    onClose: () -> Unit,
    readImmediately: Boolean,
    readPackage: suspend (confirm: suspend (SkillPackageImporter.Preview) -> Boolean) -> SkillPackageImporter.Outcome?,
) {
    val context = LocalContext.current
    key(url) {
        var reading by remember { mutableStateOf(readImmediately) }
        var preview by remember { mutableStateOf<SkillPackageImporter.Preview?>(null) }
        var installing by remember { mutableStateOf(false) }
        var attempt by remember { mutableStateOf(0) }
        var failure by remember { mutableStateOf<String?>(null) }
        val decision = remember(attempt) { CompletableDeferred<Boolean>() }
        if (reading) {
            LaunchedEffect(attempt) {
                val outcome = readPackage { reviewed ->
                    withContext(Dispatchers.Main.immediate) { preview = reviewed }
                    decision.await()
                }
                when (outcome) {
                    is SkillPackageImporter.Outcome.Failed -> {
                        failure = if (installing) outcome.toSkillImportMessage(context) else outcome.reason
                        preview = null
                        installing = false
                        reading = false
                    }
                    is SkillPackageImporter.Outcome.Installed, is SkillPackageImporter.Outcome.InstalledGroup -> {
                        MuseToast.show(outcome.toSkillImportMessage(context))
                        onClose()
                    }
                    null -> onClose()
                }
            }
        }
        fun cancel() {
            if (installing) return
            decision.complete(false)
            onClose()
        }
        val ready = preview
        MuseDialog(
            title = stringResource(if (installing) R.string.skill_importing else R.string.skill_link_title),
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.md)) {
                    SelectionContainer {
                        Text(url, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    failure?.let {
                        Text(
                            text = it,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                    if (ready != null) {
                        Text(stringResource(R.string.ui106_extension_skill_import_enabled), style = MaterialTheme.typography.bodyMedium)
                        ready.names.forEach { name -> Text(name, style = MaterialTheme.typography.titleSmall) }
                    }
                    if (installing || (reading && ready == null)) {
                        MuseSpinner()
                        if (!installing) {
                            Text(
                                text = stringResource(R.string.ui106_extension_skill_reading),
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            )
                        }
                    }
                }
            },
            onDismissRequest = ::cancel,
            dismissText = if (installing) null else stringResource(R.string.common_cancel),
            confirmText = stringResource(
                when {
                    failure != null -> R.string.common_retry
                    ready != null -> R.string.plugin_import_skills_action
                    else -> R.string.skill_link_read
                },
            ),
            onConfirm = if (installing || (reading && ready == null)) {
                null
            } else {
                {
                    if (!reading) {
                        failure = null
                        attempt += 1
                        reading = true
                    } else if (ready != null && !installing) {
                        installing = true
                        decision.complete(true)
                    }
                }
            },
        )
    }
}
