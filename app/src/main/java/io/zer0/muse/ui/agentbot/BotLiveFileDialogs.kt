package io.zer0.muse.ui.agentbot

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.BotLiveDeliveryEvidence
import io.zer0.muse.data.agentbot.BotLiveDeliveryFormat
import io.zer0.muse.data.agentbot.BotLiveDeliveryPreview
import io.zer0.muse.data.agentbot.BotLiveDeliveryReceipt
import io.zer0.muse.data.agentbot.BotLiveDeliverySales
import io.zer0.muse.data.agentbot.BotLiveDeliverySalesScope
import io.zer0.muse.data.agentbot.BotLiveDeliverySourceKind
import io.zer0.muse.data.agentbot.BotLiveFilesFinding
import io.zer0.muse.data.agentbot.BotLiveFilesPickedReport
import io.zer0.muse.data.agentbot.BotLiveFilesScope
import io.zer0.muse.data.agentbot.botLiveDeliveryRegion
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.MuseCheckbox
import io.zer0.muse.ui.common.form.MuseRadioIndicator
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseSpacing
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import io.zer0.muse.data.primaryLocale

@Composable
internal fun BotLiveFileImportDialog(
    input: BotLiveFilesPickedReport,
    expected: BotLiveFilesScope,
    onDismiss: () -> Unit,
    onConfirm: (BotLiveDeliveryFormat, BotLiveDeliverySalesScope) -> Unit,
) {
    var month by remember { mutableStateOf(expected.month?.toString().orEmpty()) }
    var region by remember { mutableStateOf(expected.region.orEmpty()) }
    var currency by remember { mutableStateOf("") }
    var format by remember { mutableStateOf(input.format ?: BotLiveDeliveryFormat.CSV) }
    val sales = BotLiveFilesScope.parseMonth(month.trim())?.let {
        BotLiveDeliverySalesScope(it, botLiveDeliveryRegion(region), currency.trim().uppercase(Locale.ROOT))
    }
    val valid = sales != null && expected.accepts(sales)
    MuseDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.bot_live_file_confirm_import),
        confirmText = stringResource(R.string.bot_live_file_import),
        onConfirm = { if (valid && sales != null) onConfirm(format, sales) },
        confirmEnabled = valid,
        content = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                input.name?.let { Text(it, style = MaterialTheme.typography.titleSmall) }
                Text(stringResource(R.string.bot_live_file_import_info), style = MaterialTheme.typography.bodyMedium)
                BotLiveFileInput(R.string.bot_live_file_month, month, { month = it.take(7) }, expected.month == null)
                BotLiveFileInput(R.string.bot_live_file_region, region, { region = it.take(120) })
                BotLiveFileInput(R.string.bot_live_file_currency, currency, { currency = it.take(3) })
                if (input.format == null) {
                    Column(Modifier.selectableGroup()) {
                        for (option in listOf(BotLiveDeliveryFormat.CSV, BotLiveDeliveryFormat.TSV)) {
                            val selected = format == option
                            Row(
                                Modifier.fillMaxWidth().heightIn(min = MuseIconSizes.touchTarget)
                                    .selectable(selected = selected, role = Role.RadioButton, onClick = { format = option }),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                            ) {
                                MuseRadioIndicator(selected)
                                Text(option.name, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
                if (sales != null && sales.valid() && !valid) {
                    Text(stringResource(R.string.bot_live_file_scope_mismatch), style = MaterialTheme.typography.bodySmall)
                }
            }
        },
    )
}

@Composable
internal fun BotLiveFileResults(
    records: List<BotLiveDeliveryReceipt>,
    canCompare: Boolean,
    onOpen: (String) -> Unit,
    onCompare: (List<String>) -> Unit,
) {
    var selected by remember { mutableStateOf(emptyList<String>()) }
    val candidates = records.filter { it.sales != null }.map { it.deliveryId }
    val comparisonAvailable = canCompare && candidates.size >= 2
    val checked = selected.filter { it in candidates }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
        for (record in records) {
            val id = record.deliveryId
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                BotLiveFileSource(
                    record.evidence,
                    findings = record.format == BotLiveDeliveryFormat.JSON &&
                        record.comparison == null,
                )
                record.sales?.let { BotLiveFileSalesLine(it) }
                val label = when {
                    record.comparison != null -> R.string.bot_live_file_open_comparison
                    record.sales != null -> R.string.bot_live_file_open_report
                    else -> R.string.bot_live_file_open_findings
                }
                BotLiveFileButton(label) { onOpen(id) }
                if (comparisonAvailable && id in candidates) {
                    BotLiveCheckRow(
                        stringResource(
                            if (id == checked.firstOrNull()) {
                                R.string.bot_live_file_source_a
                            } else if (id == checked.getOrNull(1)) {
                                R.string.bot_live_file_source_b
                            } else {
                                R.string.bot_live_file_include_comparison
                            },
                        ),
                        id in checked,
                        checked.size < 2 || id in checked,
                    ) { value -> selected = if (value) checked + id else checked - id }
                }
            }
        }
        if (comparisonAvailable) {
            BotLiveFileButton(R.string.bot_live_file_compare, enabled = checked.size == 2) { onCompare(checked) }
        }
    }
}

@Composable
internal fun BotLiveFileCompareSources(sources: List<BotLiveDeliveryReceipt>) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(MuseSpacing.md)) {
        for ((index, receipt) in sources.withIndex()) {
            Text(
                stringResource(if (index == 0) R.string.bot_live_file_source_a else R.string.bot_live_file_source_b),
                style = MaterialTheme.typography.titleSmall,
            )
            BotLiveFileSource(receipt.evidence)
            receipt.sales?.let { BotLiveFileSalesLine(it) }
        }
        Text(stringResource(R.string.bot_live_file_compare_rule), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
internal fun BotLiveFilePreviewDialog(
    shown: BotLiveDeliveryPreview,
    offset: Int,
    sourceIds: List<String>,
    onDismiss: () -> Unit,
    onPage: (Int) -> Unit,
    onOpenSource: (String, List<String>) -> Unit,
) {
    val receipt = shown.receipt
    val comparison = receipt.comparison
    val sources = if (comparison == null) sourceIds else listOf(comparison.left.deliveryId, comparison.right.deliveryId)
    val title = when {
        comparison != null -> R.string.bot_live_file_open_comparison
        receipt.sales != null -> R.string.bot_live_file_open_report
        else -> R.string.bot_live_file_open_findings
    }
    MuseDialog(
        title = stringResource(title),
        onDismissRequest = onDismiss,
        dismissText = stringResource(R.string.common_close),
        content = {
            val findings = remember(shown) {
                if (receipt.format == BotLiveDeliveryFormat.JSON && comparison == null && !shown.truncated) {
                    BotLiveFilesFinding.decode(shown.text)
                } else {
                    emptyList()
                }
            }
            var evidenceIndex by remember(shown) { mutableStateOf(0) }
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                BotLiveFileSource(
                    receipt.evidence,
                    findings = receipt.format == BotLiveDeliveryFormat.JSON &&
                        comparison == null,
                )
                receipt.sales?.let { BotLiveFileSalesLine(it) }
                if (comparison != null) {
                    BotLiveFileSalesLine(comparison.left.sales)
                    BotLiveFileSalesLine(comparison.right.sales)
                    Text(
                        stringResource(
                            R.string.bot_live_file_delta,
                            comparison.rightMinusLeftRows,
                            comparison.rightMinusLeftTotal,
                            comparison.right.sales.currency,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                if (sources.size == 2) {
                    if (sources[0] != receipt.deliveryId) {
                        BotLiveFileButton(R.string.bot_live_file_source_a) { onOpenSource(sources[0], sources) }
                    }
                    if (sources[1] != receipt.deliveryId) {
                        BotLiveFileButton(R.string.bot_live_file_source_b) { onOpenSource(sources[1], sources) }
                    }
                }
                val evidence = findings.getOrNull(evidenceIndex)
                if (evidence == null) {
                    val segment = shown.text.take(PREVIEW_PAGE_CHARACTERS)
                    val visible = if (segment.lastOrNull()?.isHighSurrogate() == true) segment.dropLast(1) else segment
                    Text(visible, style = MaterialTheme.typography.bodyMedium)
                    if (offset > 0) BotLiveFileButton(R.string.bot_live_file_first_page) { onPage(0) }
                    val next = if (shown.text.length > visible.length) offset + visible.length else shown.nextOffset
                    if (next != null) BotLiveFileButton(R.string.bot_live_file_next_page) { onPage(next) }
                } else {
                    Text(evidence.url, style = MaterialTheme.typography.labelMedium)
                    Text(evidence.observedAt, style = MaterialTheme.typography.bodySmall)
                    Text(evidence.text, style = MaterialTheme.typography.bodyMedium)
                    if (evidenceIndex > 0) BotLiveFileButton(R.string.bot_live_file_previous_page) { evidenceIndex-- }
                    if (evidenceIndex + 1 < findings.size) {
                        BotLiveFileButton(R.string.bot_live_file_next_page) { evidenceIndex++ }
                    }
                }
            }
        },
    )
}

@Composable
internal fun BotLiveFileFindingsDialog(
    findings: List<BotLiveFilesFinding>,
    onDismiss: () -> Unit,
    onConfirm: (String, Set<BotLiveFilesFinding>) -> Unit,
) {
    var keyword by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf(emptySet<BotLiveFilesFinding>()) }
    var index by remember { mutableStateOf(0) }
    val matches = remember(findings, keyword) { BotLiveFilesFinding.filter(findings, keyword) }
    val included = selected.intersect(matches.toSet())
    val result = matches.getOrNull(index)
    MuseDialog(
        title = stringResource(R.string.bot_live_file_filter),
        onDismissRequest = onDismiss,
        confirmText = stringResource(R.string.bot_live_file_keep_findings),
        confirmEnabled = included.isNotEmpty(),
        onConfirm = { onConfirm(keyword, included) },
        content = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                BotLiveFileInput(R.string.bot_live_file_keyword, keyword, {
                    keyword = it.take(BotLiveFilesFinding.MAX_KEYWORD)
                    selected = emptySet()
                    index = 0
                })
                if (result != null) {
                    Text(stringResource(R.string.bot_live_file_match_count, index + 1, matches.size))
                    Text(result.url, style = MaterialTheme.typography.bodySmall)
                    Text(result.text, style = MaterialTheme.typography.bodyMedium)
                    BotLiveCheckRow(stringResource(R.string.bot_live_file_include_finding), result in included, true) {
                        selected = if (it) included + result else included - result
                    }
                    if (index > 0) BotLiveFileButton(R.string.bot_live_file_previous_page) { index-- }
                    if (index + 1 < matches.size) BotLiveFileButton(R.string.bot_live_file_next_page) { index++ }
                } else if (keyword.isNotBlank()) {
                    Text(stringResource(R.string.bot_live_file_no_matches), style = MaterialTheme.typography.bodyMedium)
                }
            }
        },
    )
}

@Composable
private fun BotLiveFileInput(label: Int, value: String, onChange: (String) -> Unit, enabled: Boolean = true) {
    MuseTextField(
        value,
        onChange,
        Modifier.fillMaxWidth(),
        enabled = enabled,
        singleLine = true,
        label = { Text(stringResource(label)) },
    )
}

@Composable
private fun BotLiveCheckRow(label: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = MuseIconSizes.touchTarget)
            .toggleable(checked, enabled = enabled, role = Role.Checkbox, onValueChange = onChange),
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MuseCheckbox(checked, onCheckedChange = null, enabled = enabled)
        Text(label, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun BotLiveFileSource(evidence: BotLiveDeliveryEvidence, findings: Boolean = false) {
    val label = if (findings) {
        R.string.bot_live_file_public_pages
    } else {
        when (evidence.kind) {
            BotLiveDeliverySourceKind.PICKED_FILE -> R.string.bot_live_file_user_file
            BotLiveDeliverySourceKind.PAGE_EXPORT, BotLiveDeliverySourceKind.PUBLIC_HTTPS -> R.string.bot_live_file_website
            BotLiveDeliverySourceKind.COMPARISON -> R.string.bot_live_file_calculated
        }
    }
    Text(stringResource(label), style = MaterialTheme.typography.labelMedium)
    if (!findings) evidence.approvedOrigin?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    val locale = LocalConfiguration.current.primaryLocale()
    val verifiedAt = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, locale)
        .format(Date(evidence.verifiedAtMs))
    Text(stringResource(R.string.bot_live_file_verified_at, verifiedAt), style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun BotLiveFileSalesLine(value: BotLiveDeliverySales) {
    Text(
        stringResource(R.string.bot_live_file_sales, value.month, value.region, value.rows, value.total, value.currency),
        style = MaterialTheme.typography.bodyMedium,
    )
}

private const val PREVIEW_PAGE_CHARACTERS = 4096
