package io.zer0.muse.ui.agentbot

import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.automation.executors.MuseAccessibilityService
import io.zer0.muse.data.agentbot.TeachAppVersionReader
import io.zer0.muse.data.agentbot.TeachReplayPlan
import io.zer0.muse.data.agentbot.TeachSkillCompatibility
import io.zer0.muse.data.agentbot.TeachSkillCompiler
import io.zer0.muse.data.agentbot.TeachSkillTrial
import io.zer0.muse.data.skill.SkillEntity
import io.zer0.muse.tools.WorkflowJournal
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseCheckbox
import io.zer0.muse.ui.common.form.MuseTextAction
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.koin.core.context.GlobalContext

internal data class TeachRecordingTarget(
    val scope: ReplyPreferenceScope,
    val assistantName: String,
    val spaceName: String,
)

internal data class TeachSkillReview(
    val target: TeachRecordingTarget,
    val compiled: TeachSkillCompiler.CompiledSkill,
    val saving: Boolean = false,
    val error: Int? = null,
)

@Composable
internal fun TeachSkillReviewDialog(review: TeachSkillReview, onDismiss: () -> Unit, onSave: (String, Set<Int>) -> Unit) {
    val compiled = review.compiled
    val scopeChanged = review.error == R.string.agent_hub_teach_scope_changed
    val appLabels = rememberTeachReviewAppLabels(compiled.steps)
    var title by remember(compiled.skill.id) { mutableStateOf(compiled.title) }
    var steps by remember(compiled.skill.id) {
        mutableStateOf(compiled.steps.map { it.index }.toSet())
    }
    val context = LocalContext.current.applicationContext
    var confirmDiscard by remember(compiled.skill.id) { mutableStateOf(false) }
    var trialRequested by remember(compiled.skill.id, steps) { mutableStateOf(false) }
    var trial by remember(compiled.skill.id, steps) { mutableStateOf<Map<Int, TeachSkillTrial.Outcome>>(emptyMap()) }
    LaunchedEffect(compiled.skill.id, steps, trialRequested) {
        if (!trialRequested) return@LaunchedEffect
        val selectedSteps = TeachSkillTrial.fromCompiled(compiled.steps.filter { it.index in steps })
        trial = withContext(Dispatchers.IO) {
            TeachSkillTrial.run(selectedSteps, TeachAppVersionReader.installed(context))
        }
        trialRequested = false
    }
    MuseDialog(
        onDismissRequest = { if (!review.saving) confirmDiscard = true },
        dismissText = stringResource(R.string.settings_unsaved_discard).takeUnless { review.saving },
        title = stringResource(R.string.agent_hub_teach_review_title),
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                MuseTextField(
                    value = title,
                    onValueChange = { title = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.common_name)) },
                    enabled = !review.saving,
                    singleLine = true,
                )
                Text(
                    stringResource(
                        R.string.agent_hub_teach_review_scoped_destination,
                        review.target.assistantName,
                        review.target.spaceName,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                MuseTextAction(
                    text = stringResource(R.string.agent_hub_teach_trial_run),
                    enabled = steps.isNotEmpty() && !trialRequested && !review.saving,
                    onClick = {
                        trial = emptyMap()
                        trialRequested = true
                    },
                )
                Text(
                    stringResource(R.string.agent_hub_teach_trial_scope),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                compiled.steps.forEach { step ->
                    key(compiled.skill.id, step.index) {
                        TeachReviewStep(
                            step = step,
                            installedAppLabel = appLabels[step.targetPackage],
                            checked = step.index in steps,
                            enabled = !review.saving,
                            outcome = trial[step.index],
                            onCheckedChange = { include ->
                                steps = if (include) steps + step.index else steps - step.index
                            },
                        )
                    }
                }
                review.error?.let {
                    Text(stringResource(it), color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmText = stringResource(R.string.agent_hub_teach_review_save),
        confirmEnabled = !review.saving && !scopeChanged && title.isNotBlank() && steps.isNotEmpty(),
        onConfirm = { onSave(title, steps) },
    )
    if (confirmDiscard && !review.saving) {
        TeachDiscardConfirmation(
            onKeep = { confirmDiscard = false },
            onDiscard = onDismiss,
        )
    }
}

@Composable
private fun TeachReviewStep(
    step: TeachSkillCompiler.CompiledStep,
    installedAppLabel: String?,
    checked: Boolean,
    enabled: Boolean,
    outcome: TeachSkillTrial.Outcome?,
    onCheckedChange: (Boolean) -> Unit,
) {
    val recordedName = step.targetApp.takeIf { it.isNotBlank() && !step.targetPackage.startsWith(it) }
    val onlyTarget = step.targetPackage.takeIf { step.targetText.isBlank() && step.contentDesc.isBlank() }
    val targets = listOfNotNull(recordedName ?: installedAppLabel ?: onlyTarget, step.targetText, step.contentDesc)
        .filter { it.isNotBlank() && it != step.action }.distinct()
    Column {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = MuseIconSizes.touchTarget)
                .toggleable(checked, enabled = enabled, role = Role.Checkbox, onValueChange = onCheckedChange)
                .padding(vertical = MuseSpacing.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.width(MuseIconSizes.touchTarget), contentAlignment = Alignment.Center) {
                MuseCheckbox(checked, onCheckedChange = null, enabled = enabled)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                Text(
                    stringResource(R.string.agent_hub_teach_trial_step, step.index, step.action),
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (targets.isNotEmpty()) {
                    Text(targets.joinToString("\n"), style = MaterialTheme.typography.bodySmall)
                }
                outcome?.let {
                    Text(
                        stringResource(it.labelResource()),
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (step.requiresConfirmation) {
                    Text(
                        text = stringResource(R.string.agent_hub_teach_review_confirmation),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
        TeachReviewStepDetails(step)
    }
}

@Composable
private fun TeachReviewStepDetails(step: TeachSkillCompiler.CompiledStep) {
    val details = listOf(step.targetPackage, step.actionKind, step.resourceIdHint)
        .filter(String::isNotBlank).distinct()
    val version = step.appVersion
    if (details.isEmpty() && version == null) return

    var expanded by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.padding(start = MuseIconSizes.touchTarget)) {
        Ui106BotDeskRow(
            title = stringResource(R.string.agent_hub_teach_review_step_details),
            expanded = expanded,
            onClick = { expanded = !expanded },
        )
        if (expanded) {
            if (details.isNotEmpty()) {
                Text(details.joinToString("\n"), style = MaterialTheme.typography.bodySmall)
            }
            if (version != null) {
                Text(
                    stringResource(R.string.agent_hub_teach_trial_recorded_version, version.label),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Composable
private fun rememberTeachReviewAppLabels(steps: List<TeachSkillCompiler.CompiledStep>): Map<String, String> {
    val context = LocalContext.current
    val packages = remember(steps) { steps.map { it.targetPackage }.filter(String::isNotBlank).distinct() }
    val labels by produceState(emptyMap<String, String>(), context, packages) {
        value = withContext(Dispatchers.IO) {
            packages.mapNotNull { name -> teachReviewAppLabel(context, name)?.let { name to it } }.toMap()
        }
    }
    return labels
}

private fun teachReviewAppLabel(context: Context, packageName: String): String? = try {
    val manager = context.packageManager
    manager.getApplicationInfo(packageName, 0).loadLabel(manager).toString()
        .takeIf { it.isNotBlank() && it != packageName }
} catch (_: PackageManager.NameNotFoundException) {
    // The recorded package is still available in the step details if the app cannot be resolved.
    null
} catch (error: SecurityException) {
    Logger.w("TeachSkillReview", "Could not read the installed app label", error)
    null
}

@Composable
internal fun SavedTeachSkillTrialDialog(skill: SkillEntity, onDismiss: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val steps = remember(skill) { TeachSkillCompatibility.trialSteps(skill) }
    val journal = remember { GlobalContext.getOrNull()?.getOrNull<WorkflowJournal>() }
    val replay = remember(skill, journal) { journal?.let { TeachReplayPlan.saved(skill, it) } }
    val trial by produceState<Map<Int, TeachSkillTrial.Outcome>?>(null, skill) {
        value = null
        value = withContext(Dispatchers.IO) {
            TeachSkillTrial.run(steps, TeachAppVersionReader.installed(context))
        }
    }
    MuseDialog(
        title = skill.name,
        onDismissRequest = onDismiss,
        dismissText = if (replay != null) stringResource(R.string.common_close) else null,
        confirmText = stringResource(if (replay != null) R.string.teach_replay_start else R.string.common_close),
        onConfirm = {
            if (replay == null || journal == null) {
                onDismiss()
            } else {
                val service = io.zer0.muse.accessibility.MuseAccessibilityService.instance as? MuseAccessibilityService
                if (service?.showTeachReplay(replay, journal) == true) {
                    onDismiss()
                } else {
                    MuseToast.show(context.getString(R.string.teach_replay_access_required))
                }
            }
        },
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                Text(
                    stringResource(
                        if (steps.isEmpty()) {
                            R.string.agent_hub_teach_trial_no_recording
                        } else {
                            R.string.agent_hub_teach_trial_scope
                        },
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
                if (replay != null) {
                    Text(stringResource(R.string.teach_replay_start_hint), style = MaterialTheme.typography.bodySmall)
                } else if (steps.isNotEmpty() && skill.enabled) {
                    Text(stringResource(R.string.teach_replay_requires_recording), style = MaterialTheme.typography.bodySmall)
                }
                steps.forEach { step ->
                    Column {
                        Text(stringResource(R.string.agent_hub_teach_trial_step, step.index, step.action))
                        step.appVersion?.let {
                            Text(
                                stringResource(R.string.agent_hub_teach_trial_recorded_version, it.label),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        trial?.get(step.index)?.let { outcome ->
                            Text(stringResource(outcome.labelResource()), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        },
    )
}

private fun TeachSkillTrial.Outcome.labelResource(): Int = when (this) {
    TeachSkillTrial.Outcome.RECORDED_PAGE -> R.string.agent_hub_teach_trial_page
    TeachSkillTrial.Outcome.UNIQUE_CONTROL -> R.string.agent_hub_teach_trial_unique
    TeachSkillTrial.Outcome.MISSING_CONTROL -> R.string.agent_hub_teach_trial_missing
    TeachSkillTrial.Outcome.AMBIGUOUS_CONTROL -> R.string.agent_hub_teach_trial_ambiguous
    TeachSkillTrial.Outcome.CONTROL_UNVERIFIED -> R.string.agent_hub_teach_trial_control_unknown
    TeachSkillTrial.Outcome.PAGE_UNVERIFIED -> R.string.agent_hub_teach_trial_page_unknown
    TeachSkillTrial.Outcome.MANUAL_STEP -> R.string.agent_hub_teach_trial_manual
    TeachSkillTrial.Outcome.VERSION_CHANGED -> R.string.agent_hub_teach_trial_version_changed
    TeachSkillTrial.Outcome.VERSION_UNVERIFIED -> R.string.agent_hub_teach_trial_version_unknown
}
