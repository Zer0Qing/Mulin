package io.zer0.muse.ui.taskcard

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.zer0.muse.R
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.theme.MusePaddings

@Composable
internal fun DelegationGoalDialog(
    targetName: String,
    onSubmit: (String) -> Unit,
    onDismiss: () -> Unit,
    initialGoal: String = "",
    quotedText: String? = null,
    submitting: Boolean = false,
) {
    var goal by rememberSaveable { mutableStateOf(initialGoal) }
    MuseDialog(
        onDismissRequest = { if (!submitting) onDismiss() },
        title = targetName,
        onDismiss = { if (!submitting) onDismiss() },
        confirmText = stringResource(R.string.delegation_send_goal),
        confirmEnabled = !submitting && goal.isNotBlank(),
        onConfirm = { onSubmit(goal.trim()) },
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap)) {
                if (quotedText != null) {
                    Text(
                        text = quotedText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                MuseTextField(
                    value = goal,
                    enabled = !submitting,
                    onValueChange = { goal = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.delegation_goal)) },
                )
            }
        },
    )
}
