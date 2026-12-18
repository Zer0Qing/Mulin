package io.zer0.muse.ui.terminal

import android.widget.Toast
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.terminal.TerminalChatTarget
import io.zer0.muse.terminal.TerminalSendPreview
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseSelectionSheet
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.theme.MuseButtonSize
import io.zer0.muse.ui.theme.MuseButtonSizes
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMonoFontFamily
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.labelLargeStrong
import io.zer0.muse.ui.theme.semiLarge
import kotlinx.coroutines.CancellationException

@Composable
internal fun TerminalActions(
    showActions: Boolean,
    onDismissActions: () -> Unit,
    canPreview: Boolean,
    capturePreview: () -> TerminalSendPreview?,
    onSendToAi: (TerminalChatTarget, String) -> Boolean,
    onWorkspaceOutput: () -> Unit,
    onClear: () -> Unit,
    onRestart: (() -> Unit)?,
    onStopProcess: (() -> Unit)?,
) {
    val context = LocalContext.current
    var preview by remember { mutableStateOf<TerminalSendPreview?>(null) }
    var updated by remember { mutableStateOf(false) }

    fun reportUnavailable() {
        Toast.makeText(context, R.string.terminal_preview_unavailable, Toast.LENGTH_SHORT).show()
    }

    fun confirm(shown: TerminalSendPreview) {
        if (preview !== shown) return
        val current = capturePreview()
        when (shown.compareWith(current)) {
            TerminalSendPreview.Match.INVALID -> {
                preview = null
                reportUnavailable()
            }
            TerminalSendPreview.Match.UPDATED -> {
                preview = current
                updated = true
            }
            TerminalSendPreview.Match.SAME -> {
                preview = null
                val message = context.getString(R.string.runtime_terminal_receipt, shown.command, shown.output).trim()
                val accepted = try {
                    onSendToAi(shown.target, message)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    Logger.w("TerminalActions", "Could not submit the confirmed terminal receipt")
                    false
                }
                if (!accepted) {
                    Toast.makeText(context, R.string.terminal_preview_send_failed, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    if (showActions) {
        MuseSelectionSheet(
            title = stringResource(R.string.terminal_actions_title),
            subtitle = stringResource(R.string.terminal_reconnect_leave_hint),
            onDismissRequest = onDismissActions,
        ) {
            CardGroup {
                item(
                    onClick = {
                        onDismissActions()
                        onWorkspaceOutput()
                    },
                    leadingContent = { Icon(MuseIcons.terminal, contentDescription = null) },
                    headlineContent = { Text(stringResource(R.string.ui107_system_terminal_output)) },
                )
                if (canPreview) {
                    item(
                        onClick = {
                            onDismissActions()
                            updated = false
                            preview = capturePreview()
                            if (preview == null) reportUnavailable()
                        },
                        leadingContent = {
                            Icon(
                                imageVector = MuseIcons.share,
                                contentDescription = null,
                                modifier = Modifier.size(MuseIconSizes.iconMedium),
                            )
                        },
                        headlineContent = { Text(stringResource(R.string.terminal_preview_send)) },
                    )
                }
                item(
                    onClick = {
                        onDismissActions()
                        onClear()
                    },
                    leadingContent = {
                        Icon(
                            imageVector = MuseIcons.trash,
                            contentDescription = null,
                            modifier = Modifier.size(MuseIconSizes.iconMedium),
                        )
                    },
                    headlineContent = { Text(stringResource(R.string.terminal_clear_cd)) },
                )
                if (onStopProcess != null) {
                    item(
                        onClick = {
                            onDismissActions()
                            onStopProcess()
                        },
                        leadingContent = {
                            Icon(
                                imageVector = MuseIcons.stop,
                                contentDescription = null,
                                modifier = Modifier.size(MuseIconSizes.iconMedium),
                            )
                        },
                        supportingContent = { Text(stringResource(R.string.terminal_reconnect_stop_process_supporting)) },
                        headlineContent = { Text(stringResource(R.string.terminal_reconnect_stop_process)) },
                    )
                }
                item(
                    onClick = onRestart?.let { restart ->
                        {
                            onDismissActions()
                            restart()
                        }
                    },
                    leadingContent = {
                        Icon(
                            imageVector = MuseIcons.refresh,
                            contentDescription = null,
                            modifier = Modifier.size(MuseIconSizes.iconMedium),
                        )
                    },
                    headlineContent = { Text(stringResource(R.string.terminal_restart_cd)) },
                )
            }
        }
    }

    val shown = preview
    if (shown != null) {
        TerminalSendReviewSheet(
            preview = shown,
            updated = updated,
            onDismiss = { preview = null },
            onConfirm = { confirm(shown) },
        )
    }
}

@Composable
private fun TerminalSendReviewSheet(
    preview: TerminalSendPreview,
    updated: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val title = stringResource(R.string.terminal_preview_confirm)
    MuseBottomSheet(
        onDismissRequest = onDismiss,
        paneTitle = title,
        headerContent = {
            val titleFocus = remember { FocusRequester() }
            Text(
                text = title,
                modifier = Modifier.fillMaxWidth()
                    .semantics { heading() }
                    .focusRequester(titleFocus)
                    .focusable()
                    .padding(vertical = MusePaddings.tightGap),
                style = MaterialTheme.typography.titleLarge,
                textAlign = TextAlign.Center,
            )
            LaunchedEffect(titleFocus) { titleFocus.requestFocus() }
        },
        footerContent = {
            if (updated) {
                Text(
                    text = stringResource(R.string.terminal_preview_updated),
                    modifier = Modifier.padding(bottom = MusePaddings.tightGap)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            TerminalReviewButtons(title, onDismiss, onConfirm)
        },
    ) {
        TerminalReviewTarget(preview.target.title)
        Text(
            text = stringResource(R.string.terminal_preview_content),
            modifier = Modifier.padding(top = MusePaddings.contentGap, bottom = MusePaddings.tightGap)
                .semantics { heading() },
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = MuseShapes.semiLarge,
            color = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            SelectionContainer(Modifier.padding(MusePaddings.contentGap)) {
                Text(
                    text = if (preview.output.isEmpty()) preview.command else preview.command + "\n" + preview.output,
                    style = MaterialTheme.typography.bodyMedium.copy(fontFamily = MuseMonoFontFamily),
                )
            }
        }
    }
}

@Composable
private fun TerminalReviewTarget(title: String) {
    val label = stringResource(R.string.terminal_preview_target)
    val style = MaterialTheme.typography.bodyMedium
    val measure = rememberTextMeasurer()
    val density = LocalDensity.current
    val gap = MusePaddings.contentGap
    BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = MusePaddings.tightGap)) {
        val columnWidth = (constraints.maxWidth - with(density) { gap.roundToPx() }).coerceAtLeast(0) / 2
        val singleLine = listOf(label, title).none { text ->
            measure.measure(AnnotatedString(text), style, maxLines = 1, constraints = Constraints(maxWidth = columnWidth))
                .hasVisualOverflow
        }
        if (singleLine) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(gap),
            ) {
                Text(label, modifier = Modifier.weight(1f), style = style, maxLines = 1)
                Text(title, modifier = Modifier.weight(1f), style = style, textAlign = TextAlign.End, maxLines = 1)
            }
        } else {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
            ) {
                Text(label, style = style)
                Text(title, style = style)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TerminalReviewButtons(confirm: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    val cancel = stringResource(R.string.common_cancel)
    val style = MaterialTheme.typography.labelLargeStrong
    val measure = rememberTextMeasurer()
    val width = maxOf(
        measure.measure(AnnotatedString(cancel), style, maxLines = 1).size.width,
        measure.measure(AnnotatedString(confirm), style, maxLines = 1).size.width,
    )
    val buttonWidth = with(LocalDensity.current) { width.toDp() } + MuseButtonSizes.largePaddingH * 2
    val gap = MusePaddings.tightGap
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(gap),
            verticalArrangement = Arrangement.spacedBy(gap),
            maxItemsInEachRow = if (maxWidth >= buttonWidth * 2 + gap) 2 else 1,
        ) {
            MuseCapsuleButton(
                text = cancel,
                onClick = onDismiss,
                modifier = Modifier.weight(1f).heightIn(min = MusePaddings.touchTarget),
                variant = IosCapsuleButtonVariant.Secondary,
                size = MuseButtonSize.Large,
                labelMaxLines = Int.MAX_VALUE,
            )
            MuseCapsuleButton(
                text = confirm,
                onClick = onConfirm,
                modifier = Modifier.weight(1f).heightIn(min = MusePaddings.touchTarget),
                size = MuseButtonSize.Large,
                labelMaxLines = Int.MAX_VALUE,
            )
        }
    }
}
