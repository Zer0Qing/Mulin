package io.zer0.muse.ui.agentbot

import android.util.JsonReader
import android.util.JsonToken
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import io.zer0.muse.R
import io.zer0.muse.tools.ToolDataPrivacy
import io.zer0.muse.tools.WorkspaceTool
import java.io.StringReader

private val approvalTargetKeys = mapOf(
    "from" to R.string.bot_approval_source,
    "source" to R.string.bot_approval_source,
    "source_path" to R.string.bot_approval_source,
    "to" to R.string.bot_approval_destination,
    "destination" to R.string.bot_approval_destination,
    "destination_path" to R.string.bot_approval_destination,
    "recipient" to R.string.bot_approval_destination,
    "recipients" to R.string.bot_approval_destination,
    "email" to R.string.bot_approval_destination,
    "phone" to R.string.bot_approval_destination,
    "phone_number" to R.string.bot_approval_destination,
    "path" to R.string.bot_approval_target,
    "file" to R.string.bot_approval_target,
    "file_path" to R.string.bot_approval_target,
    "url" to R.string.bot_approval_target,
    "target" to R.string.bot_approval_target,
    "channel" to R.string.bot_approval_target,
    "stream" to R.string.bot_approval_target,
    "percent" to R.string.bot_approval_value,
    "level" to R.string.bot_approval_value,
    "value" to R.string.bot_approval_value,
)

private val urlCredentials = Regex("""(?i)(https?://)(?:[^/\s@?#]+@)?([^\s/?#]+)([^\s?#]*)(?:[?#][^\s]*)?""")

internal fun safeBotApprovalValue(value: String): String = ToolDataPrivacy.redactText(
    urlCredentials.replace(value) { match ->
        match.groupValues[1] + match.groupValues[2] + match.groupValues[3]
    },
).take(240)

private val deviceAdjustmentTools = setOf("set_brightness", "set_volume")

internal fun botApprovalTargets(toolName: String, preview: String): List<Pair<Int, String>> = buildList {
    // A legacy preview may end inside a long value. Completed fields still identify the operation.
    runCatching {
        JsonReader(StringReader(preview)).use { reader ->
            reader.beginObject()
            while (reader.hasNext()) {
                val label = approvalTargetKeys[reader.nextName()]
                val numericSetting = label == R.string.bot_approval_value
                if (label == null || (numericSetting && (toolName !in deviceAdjustmentTools || reader.peek() != JsonToken.NUMBER))) {
                    reader.skipValue()
                } else {
                    val value = when (reader.peek()) {
                        JsonToken.STRING, JsonToken.NUMBER -> reader.nextString()
                        JsonToken.BEGIN_ARRAY -> {
                            reader.beginArray()
                            val values = buildList {
                                while (reader.hasNext()) {
                                    if (reader.peek() == JsonToken.STRING) add(reader.nextString()) else reader.skipValue()
                                }
                            }
                            reader.endArray()
                            values.joinToString()
                        }
                        else -> {
                            reader.skipValue()
                            ""
                        }
                    }
                    if (value.isNotBlank()) add(label to safeBotApprovalValue(value))
                }
            }
        }
    }
}.distinct()

@Composable
internal fun BotApprovalMeta(
    assistantName: String = "",
    taskLabel: String = "",
    deviceLabel: String = "",
    scopeText: String = "",
    external: Boolean = false,
) {
    if (assistantName.isNotBlank()) {
        Text(
            text = stringResource(R.string.apcard_target_assistant, safeBotApprovalValue(assistantName)),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
    if (taskLabel.isNotBlank()) {
        Text(
            text = stringResource(R.string.apcard_task, safeBotApprovalValue(taskLabel)),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (deviceLabel.isNotBlank()) {
        Text(
            text = stringResource(R.string.apcard_device, safeBotApprovalValue(deviceLabel)),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    val resolvedScope = if (scopeText.isBlank()) stringResource(R.string.apcard_scope_once) else scopeText
    Text(
        text = stringResource(R.string.agent_screen_approval_scope, safeBotApprovalValue(resolvedScope)),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
internal fun BotApprovalContext(
    toolName: String,
    preview: String,
    resourceScope: String = "",
    external: Boolean = false,
    assistantName: String = "",
    taskLabel: String = "",
    deviceLabel: String = "",
    showMeta: Boolean = true,
) {
    if (showMeta) {
        BotApprovalMeta(
            assistantName = assistantName,
            taskLabel = taskLabel,
            deviceLabel = deviceLabel,
            scopeText = resourceScope,
            external = external,
        )
    }
    val targets = remember(toolName, preview) { botApprovalTargets(toolName, preview) }
    targets.forEach { (label, value) ->
        Text(
            text = stringResource(label, value),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
    val effect = when {
        external -> R.string.bot_approval_effect_external
        toolName == WorkspaceTool.NAME_DELETE -> R.string.bot_approval_effect_delete
        toolName in deviceAdjustmentTools -> R.string.bot_approval_effect_device
        else -> R.string.bot_approval_effect_continue
    }
    Text(
        text = stringResource(effect),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
