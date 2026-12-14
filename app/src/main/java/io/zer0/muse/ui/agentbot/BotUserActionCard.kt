package io.zer0.muse.ui.agentbot

import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.BotActionAnswer
import io.zer0.muse.data.agentbot.BotActionField
import io.zer0.muse.data.agentbot.BotActionKind
import io.zer0.muse.data.agentbot.BotActionRequest
import io.zer0.muse.data.agentbot.BotActionSpec
import io.zer0.muse.data.agentbot.BotFieldError
import io.zer0.muse.data.agentbot.validateBotField
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.semiLarge
import kotlin.random.Random

@Composable
internal fun AgentBotPendingAction(viewModel: AgentBotViewModel, botId: String, sessionId: String) {
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> viewModel.setBotActionScreenActive(true)
                Lifecycle.Event.ON_PAUSE -> viewModel.setBotActionScreenActive(false)
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            viewModel.detachBotActionScreen()
        }
    }
    val gate = viewModel.botActionGate
    val pending by gate.pending.collectAsStateWithLifecycle()
    val request = pending?.takeIf { sessionId.isNotBlank() && it.botId == botId && it.sessionId == sessionId } ?: return
    val isCurrent = {
        gate.pending.value == request && viewModel.boundSessionId.value == request.sessionId &&
            viewModel.composer.value.botId.ifBlank { AgentBotViewModel.DEFAULT_BOT_ID } == request.botId
    }
    BotUserActionCard(
        request = request,
        onAnswer = { id, answer -> isCurrent() && viewModel.answerBotAction(id, answer) },
        beginVisit = viewModel::beginBotActionWebsiteVisit,
        abortVisit = viewModel::abortBotActionWebsiteVisit,
        launchContext = LocalActivityResultRegistryOwner.current as? android.app.Activity ?: LocalContext.current,
        modifier = Modifier.padding(horizontal = MusePaddings.screen, vertical = MuseSpacing.xs),
        isCurrent = isCurrent,
        compact = LocalAgentCompactConversation.current || LocalAgentNarrowLandscape.current,
    )
}

@Composable
internal fun BotUserActionCard(request: BotActionRequest, onAnswer: (String, BotActionAnswer) -> Boolean, modifier: Modifier = Modifier) =
    BotUserActionCard(request, onAnswer, modifier, isCurrent = { true })

@Composable
private fun BotUserActionCard(
    request: BotActionRequest,
    onAnswer: (String, BotActionAnswer) -> Boolean,
    modifier: Modifier,
    isCurrent: () -> Boolean,
    beginVisit: suspend (String) -> Boolean = { true },
    abortVisit: (String) -> Unit = {},
    launchContext: android.content.Context = LocalContext.current,
    compact: Boolean = false,
) {
    key(request.id, request.botId, request.sessionId, request.questionId) {
        var expanded by remember { mutableStateOf(false) }
        var folding by remember { mutableStateOf(false) }
        val draft = remember { mutableStateMapOf<BotActionField, String>() }
        val websiteVisit = if (request.kind == BotActionKind.WEBSITE) rememberBotActionWebsiteVisit() else null
        val (title, summary) = when (request.kind) {
            BotActionKind.FORM -> R.string.bot_action_form_title to R.string.bot_action_form_summary
            BotActionKind.WEBSITE -> R.string.bot_action_website_title to R.string.ux89_web_external_summary
            BotActionKind.DEMO -> R.string.bot_action_demo_title to R.string.bot_action_demo_summary
        }

        if (compact) {
            MuseTactileButton(
                icon = MuseIcons.key,
                contentDescription = stringResource(title),
                modifier = Modifier.testTag("bot_action_continue"),
                onClick = { if (isCurrent()) expanded = true },
            )
        } else {
            Surface(
                modifier = modifier.fillMaxWidth().testTag("bot_action_card"),
                color = MaterialTheme.colorScheme.surface,
                shape = MuseShapes.extraLarge,
                border = BorderStroke(MuseBorderWidth.hairline, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Column(
                    modifier = Modifier.padding(MusePaddings.cardInner),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(MuseIcons.key, null, Modifier.size(MuseIconSizes.iconSmall))
                        Text(
                            stringResource(R.string.bot_action_needed),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                    Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
                    if (request.kind == BotActionKind.WEBSITE) {
                        request.host?.let { host -> Text(host, style = MaterialTheme.typography.bodyMedium) }
                    }
                    BotActionSupportingText(stringResource(summary))
                    MuseCapsuleButton(
                        text = stringResource(R.string.bot_action_continue),
                        onClick = { if (isCurrent()) expanded = true },
                        modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget).testTag("bot_action_continue"),
                        labelMaxLines = 2,
                    )
                }
            }
        }

        if (expanded) {
            val answer: (BotActionAnswer) -> Boolean = { result ->
                val accepted = !folding && isCurrent() && onAnswer(request.id, result)
                if (accepted) {
                    draft.clear()
                    expanded = false
                }
                accepted
            }
            MuseBottomSheet(
                onDismissRequest = {
                    expanded = false
                    folding = false
                },
                dismissRequested = folding,
                returnToBottom = true,
                securePolicy = SecureFlagPolicy.SecureOn,
                headerContent = { BotActionSheetTitle(title, onClose = { folding = true }) },
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().testTag("bot_action_sheet"),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.md),
                ) {
                    when (request.kind) {
                        BotActionKind.FORM -> BotActionForm(request.fields, draft, demo = false) { answer(it) }
                        BotActionKind.DEMO -> BotActionForm(demoFields, draft, demo = true) { answer(it) }
                        BotActionKind.WEBSITE -> if (websiteVisit != null) {
                            BotActionWebsitePanel(
                                request,
                                websiteVisit,
                                { !folding && isCurrent() },
                                answer,
                                beginVisit,
                                abortVisit,
                                launchContext,
                            )
                        }
                    }
                    MuseCapsuleButton(
                        text = stringResource(R.string.bot_action_cancel),
                        onClick = { answer(BotActionAnswer(completed = false)) },
                        modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget).testTag("bot_action_cancel"),
                        variant = IosCapsuleButtonVariant.Text,
                        labelMaxLines = 2,
                    )
                }
            }
        }
    }
}

private val demoFields = listOf(
    BotActionSpec(BotActionField.NICKNAME, required = true),
    BotActionSpec(BotActionField.EMAIL, required = false),
)

@Composable
private fun BotActionSheetTitle(@StringRes title: Int, onClose: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        MuseTactileButton(
            icon = MuseIcons.x,
            onClick = onClose,
            contentDescription = stringResource(R.string.bot_action_collapse),
        )
        Text(
            stringResource(title),
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.weight(1f).padding(start = MuseSpacing.xs).semantics { heading() },
        )
    }
}

@Composable
private fun BotActionForm(
    fields: List<BotActionSpec>,
    draft: MutableMap<BotActionField, String>,
    demo: Boolean,
    onAnswer: (BotActionAnswer) -> Unit,
) {
    var attempts by remember { mutableStateOf(0) }
    var firstInvalid by remember { mutableStateOf<BotActionField?>(null) }
    BotActionSupportingText(stringResource(if (demo) R.string.bot_action_demo_notice else R.string.bot_action_form_notice))
    fields.forEach { spec ->
        key(spec.field) {
            val value = draft[spec.field].orEmpty()
            val error = if (attempts > 0) validateBotField(spec, value) else null
            val bringIntoView = remember { BringIntoViewRequester() }
            LaunchedEffect(attempts) {
                if (firstInvalid == spec.field) bringIntoView.bringIntoView()
            }
            BotActionInput(spec, value, error, { draft[spec.field] = it }, Modifier.bringIntoViewRequester(bringIntoView))
        }
    }
    if (demo) BotDemoPassword()

    MuseCapsuleButton(
        text = stringResource(if (demo) R.string.bot_action_demo_done else R.string.bot_action_send),
        onClick = {
            val invalid = fields.firstOrNull { validateBotField(it, draft[it.field].orEmpty()) != null }
            if (invalid != null) {
                firstInvalid = invalid.field
                attempts++
            } else {
                val values = if (demo) {
                    emptyMap()
                } else {
                    fields.mapNotNull { spec ->
                        draft[spec.field]?.trim()?.takeIf { it.isNotEmpty() }?.let { spec.field to it }
                    }.toMap()
                }
                onAnswer(BotActionAnswer(completed = true, values = values))
            }
        },
        modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget).testTag("bot_action_submit"),
        labelMaxLines = 2,
    )
}

@Composable
private fun BotActionInput(
    spec: BotActionSpec,
    value: String,
    error: BotFieldError?,
    onValueChange: (String) -> Unit,
    modifier: Modifier,
) {
    val label = stringResource(spec.field.labelRes())
    val displayLabel = when {
        spec.required -> stringResource(R.string.bot_action_required_label, label)
        else -> stringResource(R.string.bot_action_optional_label, label)
    }
    val requiredDescription = stringResource(R.string.bot_action_required)
    val hint = if (spec.field == BotActionField.DATE) stringResource(R.string.bot_action_date_hint) else null
    MuseTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.testTag("bot_action_field_${spec.field.name.lowercase()}")
            .semantics(mergeDescendants = true) { if (spec.required) stateDescription = requiredDescription },
        label = { Text(displayLabel) },
        placeholder = hint?.let { { Text(it) } },
        isError = error != null,
        supportingText = error?.let { { BotActionErrorText(stringResource(it.labelRes(spec.field))) } },
        keyboardOptions = KeyboardOptions(
            autoCorrectEnabled = false,
            keyboardType = when (spec.field) {
                BotActionField.EMAIL -> KeyboardType.Email
                BotActionField.QUANTITY -> KeyboardType.Number
                BotActionField.DATE -> KeyboardType.Ascii
                BotActionField.NICKNAME, BotActionField.CITY, BotActionField.NOTE -> KeyboardType.Text
            },
        ),
        singleLine = spec.field != BotActionField.NOTE,
        maxLines = if (spec.field == BotActionField.NOTE) 3 else 1,
    )
}

@Composable
private fun BotDemoPassword() {
    val sample = remember { "DEMO-${Random.nextInt(100_000, 1_000_000)}" }
    var revealed by remember { mutableStateOf(false) }
    val accessibleValue = if (revealed) sample else stringResource(R.string.bot_action_demo_hidden)
    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs)) {
        Text(
            stringResource(R.string.bot_action_demo_password),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Surface(shape = MuseShapes.semiLarge, color = MaterialTheme.colorScheme.surfaceContainer) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = MuseSpacing.md),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    if (revealed) sample else "•".repeat(sample.length),
                    modifier = Modifier.weight(1f).clearAndSetSemantics {
                        testTag = "bot_action_demo_password"
                        contentDescription = accessibleValue
                    },
                    maxLines = 2,
                    style = MaterialTheme.typography.bodyLarge,
                )
                MuseTactileButton(
                    icon = if (revealed) MuseIcons.eyeOff else MuseIcons.eye,
                    onClick = { revealed = !revealed },
                    modifier = Modifier.testTag("bot_action_reveal"),
                    contentDescription = stringResource(
                        if (revealed) R.string.bot_action_demo_hide else R.string.bot_action_demo_reveal,
                    ),
                )
            }
        }
    }
}

@Composable
internal fun BotActionSupportingText(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun BotActionErrorText(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
}

@StringRes
private fun BotActionField.labelRes(): Int = when (this) {
    BotActionField.NICKNAME -> R.string.bot_action_nickname
    BotActionField.EMAIL -> R.string.bot_action_email
    BotActionField.CITY -> R.string.bot_action_city
    BotActionField.DATE -> R.string.bot_action_date
    BotActionField.QUANTITY -> R.string.bot_action_quantity
    BotActionField.NOTE -> R.string.bot_action_note
}

@StringRes
private fun BotFieldError.labelRes(field: BotActionField): Int = when (this) {
    BotFieldError.REQUIRED -> R.string.bot_action_error_required
    BotFieldError.PRIVATE -> R.string.bot_action_error_private
    BotFieldError.INVALID -> when (field) {
        BotActionField.DATE -> R.string.bot_action_error_date
        BotActionField.EMAIL -> R.string.bot_action_error_email
        BotActionField.QUANTITY -> R.string.bot_action_error_quantity
        BotActionField.NICKNAME, BotActionField.CITY, BotActionField.NOTE -> R.string.bot_action_error_invalid
    }
}
