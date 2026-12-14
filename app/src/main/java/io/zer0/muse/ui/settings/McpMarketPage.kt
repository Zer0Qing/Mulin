package io.zer0.muse.ui.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.mcp.McpMarketDirectory
import io.zer0.muse.mcp.McpMarketDirectory.Auth
import io.zer0.muse.mcp.McpMarketNpmPackage
import io.zer0.muse.mcp.McpMarketUrlTemplate
import io.zer0.muse.mcp.McpRegistry
import io.zer0.muse.mcp.McpTransportType
import io.zer0.muse.runtime.MuseRuntime
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.LocalMuseSheetDismiss
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseChoiceRow
import io.zer0.muse.ui.common.form.MuseDropdown
import io.zer0.muse.ui.common.form.MuseSearchField
import io.zer0.muse.ui.common.form.MuseSelectionSheet
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseIndeterminateProgressBar
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject

internal class McpMarketResults : ViewModel() {
    var entries by mutableStateOf<List<McpMarketDirectory.Entry>>(emptyList())
        private set
    var searched by mutableStateOf("")
        private set
    var cursor by mutableStateOf<String?>(null)
        private set
    var loading by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set
    var completed by mutableStateOf(false)
        private set
    private var request: Job? = null
    private val visitedCursors = mutableSetOf<String>()

    fun restore(query: String) {
        if (request == null) search(query)
    }

    fun search(text: String) {
        request?.cancel()
        searched = text
        entries = emptyList()
        cursor = null
        completed = false
        visitedCursors.clear()
        load(null)
    }

    fun more() {
        if (!loading) load(cursor)
    }

    private fun load(next: String?) {
        loading = true
        failed = false
        val query = searched
        request = viewModelScope.launch {
            try {
                val page = McpMarketDirectory.load(query, next)
                ensureActive()
                entries = (entries + page.entries).distinctBy(McpMarketDirectory.Entry::id)
                if (next != null) visitedCursors.add(next)
                cursor = page.nextCursor?.takeUnless(visitedCursors::contains)
                completed = true
                loading = false
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                ensureActive()
                Logger.w("McpMarket", "Could not load the MCP directory", failure)
                failed = true
                loading = false
            }
        }
    }
}

private data class MarketFilter(val label: Int, val options: List<Pair<String, Int>>)

private val marketFilters = listOf(
    MarketFilter(R.string.mcp_market_auth_filter, Auth.entries.map { it.name to it.label() }),
    MarketFilter(
        R.string.mcp_market_access_filter,
        listOf(
            McpMarketDirectory.Access.LOCAL_CODE.name to R.string.mcp_market_access_local,
            McpMarketDirectory.Access.REMOTE_CONNECTION.name to R.string.mcp_market_access_remote,
        ),
    ),
    MarketFilter(
        R.string.mcp_market_runtime_filter,
        listOf(
            "ready" to R.string.mcp_market_runtime_ready,
            "node" to R.string.mcp_market_runtime_node,
            "remote" to R.string.mcp_market_runtime_remote,
        ),
    ),
    MarketFilter(R.string.settings_mcp_transport_type, McpTransportType.entries.map { it.name to it.label() }),
)

internal fun resetMcpMarketFilters() = ArrayList(List(marketFilters.size) { "" })

internal enum class McpMarketNotice(val message: Int) {
    LOAD_FAILED(R.string.mcp_market_load_failed),
    FILTER_EMPTY(R.string.mcp_market_filter_empty),
    EMPTY(R.string.mcp_market_empty),
}

internal fun mcpMarketNotice(
    failed: Boolean,
    completed: Boolean,
    loading: Boolean,
    hasEntries: Boolean,
    hasFilters: Boolean,
): McpMarketNotice? {
    if (failed) return McpMarketNotice.LOAD_FAILED
    if (!completed || loading || hasEntries) return null
    return if (hasFilters) McpMarketNotice.FILTER_EMPTY else McpMarketNotice.EMPTY
}

@Composable
internal fun McpMarketNoticeRow(notice: McpMarketNotice, onRetry: () -> Unit, onResetFilters: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
        Text(
            text = stringResource(notice.message),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        when (notice) {
            McpMarketNotice.LOAD_FAILED -> MuseCapsuleButton(
                text = stringResource(R.string.common_retry),
                onClick = onRetry,
                fillWidth = false,
            )
            McpMarketNotice.FILTER_EMPTY -> MuseCapsuleButton(
                text = stringResource(R.string.mcp_market_reset_active_filters),
                onClick = onResetFilters,
                fillWidth = false,
                labelMaxLines = 2,
            )
            McpMarketNotice.EMPTY -> Unit
        }
    }
}

@Composable
internal fun rememberMarketFilterDraft(applied: List<String>) = rememberSaveable { mutableStateOf(ArrayList(applied)) }

@Composable
private fun MarketFiltersSheet(
    draft: ArrayList<String>,
    onDraftChange: (ArrayList<String>) -> Unit,
    onDismiss: () -> Unit,
    onApply: (ArrayList<String>) -> Unit,
) {
    var expanded by rememberSaveable { mutableStateOf<Int?>(null) }
    MuseSelectionSheet(
        title = stringResource(R.string.mcp_market_filter_title),
        onDismissRequest = onDismiss,
        returnToBottom = true,
        footerContent = {
            val dismiss = LocalMuseSheetDismiss.current ?: onDismiss
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                MuseCapsuleButton(
                    text = stringResource(R.string.mcp_market_filter_reset),
                    modifier = Modifier.weight(1f),
                    variant = IosCapsuleButtonVariant.Secondary,
                    onClick = { onDraftChange(resetMcpMarketFilters()) },
                )
                MuseCapsuleButton(
                    text = stringResource(R.string.mcp_market_filter_apply),
                    modifier = Modifier.weight(1f),
                    onClick = {
                        onApply(draft)
                        dismiss()
                    },
                )
            }
        },
    ) {
        marketFilters.forEachIndexed { index, filter ->
            val options = listOf("" to R.string.common_all) + filter.options
            val chosenLabel = options.firstOrNull { it.first == draft[index] }?.second ?: R.string.common_all
            MuseChoiceRow(
                title = stringResource(filter.label),
                supportingText = stringResource(chosenLabel),
                modifier = Modifier.fillMaxWidth(),
                trailingIcon = if (expanded == index) MuseIcons.chevronUp else MuseIcons.chevronDown,
            ) { expanded = if (expanded == index) null else index }
            val reduced = MuseMotion.isReducedMotion()
            AnimatedVisibility(
                visible = expanded == index,
                enter = if (reduced) EnterTransition.None else MuseMotion.expandFadeEnter(MuseAnimation.FAST_MS),
                exit = if (reduced) ExitTransition.None else MuseMotion.expandFadeExit(MuseAnimation.FAST_MS),
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().selectableGroup(),
                    verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
                ) {
                    options.forEach { (key, label) ->
                        MuseChoiceRow(
                            title = stringResource(label),
                            selected = draft[index] == key,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            onDraftChange(ArrayList(draft).apply { this[index] = key })
                            expanded = null
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun McpMarketPage(onBack: () -> Unit, onOpenServer: (String) -> Unit, onOpenRuntime: () -> Unit) {
    val registry: McpRegistry = koinInject()
    val installed by registry.servers.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val localizedResources = LocalResources.current
    val scope = rememberCoroutineScope()
    val results: McpMarketResults = viewModel()
    val focus = LocalFocusManager.current
    var query by rememberSaveable { mutableStateOf("") }
    var submitted by rememberSaveable { mutableStateOf("") }
    var filters by rememberSaveable { mutableStateOf(resetMcpMarketFilters()) }
    var showFilters by rememberSaveable { mutableStateOf(false) }
    val (authSelection, accessSelection, runtimeSelection, transportSelection) = filters
    val accessFilter = McpMarketDirectory.Access.entries.firstOrNull { it.name == accessSelection }
    var runtimeReady by remember { mutableStateOf(false) }
    val runtimeInstallState by io.zer0.muse.runtime.RuntimeInstallStatus.state.collectAsStateWithLifecycle()
    LaunchedEffect(runtimeInstallState) {
        runtimeReady = withContext(Dispatchers.IO) { io.zer0.muse.runtime.NodeLauncher.isAvailable(context) }
    }
    var selected by remember { mutableStateOf<McpMarketDirectory.Entry?>(null) }
    var saving by remember { mutableStateOf(false) }
    val auth = Auth.entries.firstOrNull { it.name == authSelection }
    val transport = McpTransportType.entries.firstOrNull { it.name == transportSelection }
    val term = submitted
    val featured = McpMarketDirectory.featured.filter { entry ->
        entry.matches(auth, transport, accessFilter) && when (runtimeSelection) {
            "ready" -> entry.npmPackage == null || runtimeReady
            "node" -> entry.npmPackage != null
            "remote" -> entry.npmPackage == null
            else -> true
        } && (
            entry.title.contains(term, ignoreCase = true) ||
                entry.summaryRes?.let { localizedResources.getString(it).contains(term, ignoreCase = true) } == true
            )
    }
    val catalogEntries = results.entries.filter { entry ->
        entry.matches(auth, transport, accessFilter) && when (runtimeSelection) {
            "ready" -> entry.npmPackage == null || runtimeReady
            "node" -> entry.npmPackage != null
            "remote" -> entry.npmPackage == null
            else -> true
        } && McpMarketDirectory.featured.none { it.id == entry.id }
    }

    val activeLabels = marketFilters.mapIndexedNotNull { index, filter ->
        filter.options.firstOrNull { it.first == filters[index] }?.let { stringResource(it.second) }
    }

    fun applyFilters(selection: ArrayList<String>) {
        filters = selection
    }

    fun search() {
        focus.clearFocus()
        submitted = query.trim()
        results.search(submitted)
    }

    LaunchedEffect(results) { results.restore(submitted) }
    SettingsSubPageScaffold(title = stringResource(R.string.mcp_market_title), onBack = onBack) {
        item(key = "search") {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                MuseSearchField(
                    query = query,
                    onQueryChange = {
                        query = it.take(120)
                        if (it.isEmpty() && submitted.isNotEmpty()) {
                            submitted = ""
                            results.search("")
                        }
                    },
                    placeholder = stringResource(R.string.mcp_market_search_label),
                    onSearch = ::search,
                    searchActionLabel = stringResource(R.string.mcp_market_search),
                    minHeight = MusePaddings.touchTarget,
                )
                MuseChoiceRow(
                    title = stringResource(R.string.mcp_market_filter, activeLabels.size),
                    trailingIcon = MuseIcons.chevronDown,
                    modifier = Modifier.heightIn(min = MusePaddings.touchTarget),
                ) {
                    focus.clearFocus()
                    showFilters = true
                }
                if (activeLabels.isNotEmpty()) {
                    Text(
                        activeLabels.joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        if (featured.isNotEmpty()) {
            item(key = "featured_title") {
                Text(
                    stringResource(R.string.mcp_market_featured),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.semantics { heading() },
                )
            }
        }
        items(featured + catalogEntries, key = { it.id }) { entry ->
            val server = installed.firstOrNull(entry::ownsConnection)
            val purpose = entry.summaryRes?.let { stringResource(it) }
                ?: entry.description.ifBlank { entry.serverName }
            val authLabel = stringResource(entry.auth.label())
            val status = if (server == null) authLabel else stringResource(R.string.mcp_market_added)
            val subtitle = "$status · $purpose"
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                if (entry.id == catalogEntries.firstOrNull()?.id) {
                    Text(stringResource(R.string.mcp_market_registry), style = MaterialTheme.typography.titleSmall)
                }
                CardGroup {
                    navigationItem(
                        key = entry.id,
                        title = entry.title,
                        subtitle = subtitle,
                        titleMaxLines = 3,
                        onClick = {
                            if (server != null && entry.addressTemplate == null) onOpenServer(server.id) else selected = entry
                        },
                    )
                }
            }
        }
        if (results.loading && results.cursor == null) {
            item(key = "loading") {
                Text(stringResource(R.string.mcp_market_loading), style = MaterialTheme.typography.bodyMedium)
                MuseIndeterminateProgressBar()
            }
        }
        val notice = mcpMarketNotice(
            failed = results.failed,
            completed = results.completed,
            loading = results.loading,
            hasEntries = featured.isNotEmpty() || catalogEntries.isNotEmpty(),
            hasFilters = activeLabels.isNotEmpty(),
        )
        if (notice != null) {
            item(key = "notice") {
                McpMarketNoticeRow(
                    notice,
                    onRetry = results::more,
                    onResetFilters = { applyFilters(resetMcpMarketFilters()) },
                )
            }
        }
        if (results.cursor != null && !results.failed) {
            item(key = "more") {
                MuseCapsuleButton(
                    text = stringResource(R.string.mcp_market_next),
                    loading = results.loading,
                    onClick = results::more,
                    variant = IosCapsuleButtonVariant.Text,
                    fillWidth = false,
                )
            }
        }
    }

    if (showFilters) {
        var filterDraft by rememberMarketFilterDraft(filters)
        MarketFiltersSheet(
            filterDraft,
            onDraftChange = { filterDraft = it },
            onDismiss = { showFilters = false },
            onApply = ::applyFilters,
        )
    }

    selected?.let { entry ->
        var token by remember(entry.id) { mutableStateOf("") }
        var headerValues by remember(entry.id) { mutableStateOf(entry.headers.associate { it.name to it.suggestedValue }) }
        val variables = entry.addressTemplate?.variables.orEmpty()
        val npm = entry.npmPackage
        var packageValues by remember(entry.id) { mutableStateOf(npm?.fields.orEmpty().associate { it.id to it.suggestedValue }) }
        val packageCommand = remember(npm, packageValues) { npm?.command(packageValues) }
        val packageValid = npm == null || packageCommand != null && npm.environment(packageValues) != null
        val nodeReady by produceState<Boolean?>(null, npm, context) {
            value = null
            value = if (npm == null) null else withContext(Dispatchers.IO) { MuseRuntime.isReady(context) }
        }
        var addressValues by remember(entry.id) { mutableStateOf(variables.associate { it.name to it.suggestedValue }) }
        val address = remember(entry, addressValues) { entry.resolvedUrl(addressValues) }
        val existing = address?.let { resolved -> installed.firstOrNull { it.url == resolved && entry.ownsConnection(it) } }
        val bearer = token.trim()
        val needsToken = entry.auth == Auth.TOKEN
        val tokenValid = !needsToken || (bearer.length in 1..4096 && bearer.all { it in '!'..'~' })
        val headersValid = entry.headers.all { it.accepts(headerValues[it.name].orEmpty()) }
        val addDisabled = npm != null || !entry.auth.connectOnAdd
        MuseDialog(
            onDismissRequest = { if (!saving) selected = null },
            title = entry.title,
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                    val description = entry.summaryRes?.let { stringResource(it) } ?: entry.description
                    if (description.isNotBlank()) {
                        Text(description, style = MaterialTheme.typography.bodyLarge)
                    }
                    Text(stringResource(entry.auth.label()), style = MaterialTheme.typography.labelMedium)
                    if (entry.summaryRes == null) {
                        entry.namespace.takeIf(String::isNotBlank)?.let {
                            Text(stringResource(R.string.mcp_market_publisher_namespace, it), style = MaterialTheme.typography.bodySmall)
                        }
                        Text(entry.serverName, style = MaterialTheme.typography.bodySmall)
                        entry.registryVersion.takeIf(String::isNotBlank)?.let {
                            Text(stringResource(R.string.mcp_market_registry_version, it), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    Text(stringResource(entry.transport.label()), style = MaterialTheme.typography.labelMedium)
                    if (npm != null) {
                        McpMarketNpmDetails(
                            npm,
                            packageCommand,
                            packageValid,
                            packageValues,
                            nodeReady,
                            saving,
                            onOpenRuntime,
                        ) { name, value ->
                            packageValues = packageValues + (name to value)
                        }
                    } else if (variables.isEmpty()) {
                        Text(entry.url)
                    } else {
                        McpMarketAddressFields(variables, addressValues, saving) { name, value ->
                            if (addressValues[name] != value) {
                                token = ""
                                headerValues = entry.headers.associate { it.name to it.suggestedValue }
                            }
                            addressValues = addressValues + (name to value)
                        }
                        Text(stringResource(R.string.mcp_address), style = MaterialTheme.typography.labelMedium)
                        Text(address ?: entry.url)
                        if (address == null && variables.all { it.accepts(addressValues[it.name].orEmpty()) }) {
                            Text(stringResource(R.string.mcp_market_address_invalid), color = MaterialTheme.colorScheme.error)
                        }
                    }
                    if (existing == null && npm == null) {
                        Text(stringResource(entry.auth.hint()), style = MaterialTheme.typography.bodyMedium)
                    }
                    if (needsToken && existing == null) {
                        MuseTextField(
                            value = token,
                            onValueChange = { token = it },
                            label = { Text(stringResource(R.string.mcp_market_token_label)) },
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !saving,
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                            visualTransformation = PasswordVisualTransformation(),
                        )
                    }
                    for (header in if (existing == null) entry.headers else emptyList()) {
                        val label = if (header.required) stringResource(R.string.mcp_market_required_field, header.name) else header.name
                        val value = headerValues[header.name].orEmpty()
                        if (header.choices.isNotEmpty()) {
                            val choices = header.choices.map { it to it }
                            MuseDropdown(
                                value = value,
                                onValueChange = { if (!saving) headerValues = headerValues + (header.name to it) },
                                label = label,
                                options = if (header.required) choices else listOf("" to stringResource(R.string.mcp_market_skip_field)) + choices,
                            )
                            if (header.description.isNotBlank()) Text(header.description, style = MaterialTheme.typography.bodySmall)
                        } else {
                            MuseTextField(
                                value = value,
                                onValueChange = { headerValues = headerValues + (header.name to it.take(4096)) },
                                label = { Text(label) },
                                supportingText = {
                                    when {
                                        value.isNotEmpty() && !header.accepts(value) ->
                                            Text(stringResource(R.string.mcp_market_header_invalid))
                                        header.description.isNotBlank() -> Text(header.description)
                                    }
                                },
                                enabled = !saving,
                                singleLine = true,
                                isError = value.isNotEmpty() && !header.accepts(value),
                                keyboardOptions = if (header.secret) {
                                    KeyboardOptions(keyboardType = KeyboardType.Password)
                                } else {
                                    KeyboardOptions.Default
                                },
                                visualTransformation = if (header.secret) PasswordVisualTransformation() else VisualTransformation.None,
                            )
                        }
                    }
                }
            },
            confirmText = stringResource(
                when {
                    existing != null -> R.string.mcp_market_open_connection
                    addDisabled -> R.string.mcp_market_add
                    else -> R.string.mcp_save_connect
                },
            ),
            confirmEnabled = !saving && address != null && (existing != null || tokenValid && headersValid && packageValid),
            onConfirm = {
                if (existing != null) {
                    selected = null
                    onOpenServer(existing.id)
                    return@MuseDialog
                }
                val submittedHeaders = headerValues
                val submittedAddressValues = addressValues
                val submittedPackageValues = packageValues
                saving = true
                scope.launch {
                    try {
                        val config = entry.toConfig(bearer, submittedHeaders, submittedAddressValues, submittedPackageValues)
                        if (registry.addServer(config)) {
                            selected = null
                            onOpenServer(config.id)
                        } else {
                            val error = if (registry.canSave(config)) R.string.mcp_market_add_failed else R.string.mcp_issue_invalid_address
                            MuseToast.show(localizedResources.getString(error))
                        }
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        Logger.w("McpMarket", "MCP 配置未能保存", error)
                        MuseToast.show(localizedResources.getString(R.string.mcp_market_add_failed))
                    } finally {
                        saving = false
                    }
                }
            },
        )
    }
}

@Composable
private fun McpMarketNpmDetails(
    npm: McpMarketNpmPackage,
    command: String?,
    packageValid: Boolean,
    values: Map<String, String>,
    nodeReady: Boolean?,
    saving: Boolean,
    onOpenRuntime: () -> Unit,
    onChange: (String, String) -> Unit,
) {
    Text(npm.spec, style = MaterialTheme.typography.titleSmall)
    Text(stringResource(R.string.mcp_market_npm_run_hint), style = MaterialTheme.typography.bodyMedium)
    if (nodeReady == false) {
        Text(stringResource(R.string.mcp_issue_runtime), style = MaterialTheme.typography.bodySmall)
        MuseCapsuleButton(text = stringResource(R.string.mcp_install_runtime), enabled = !saving, onClick = onOpenRuntime)
    }
    for (field in npm.fields) {
        val label = if (field.required) stringResource(R.string.mcp_market_required_field, field.label) else field.label
        val value = values[field.id].orEmpty()
        if (field.choices.isNotEmpty() && !field.repeated) {
            val options = field.choices.map { it to it }
            MuseDropdown(
                value = value,
                onValueChange = { if (!saving) onChange(field.id, it) },
                label = label,
                options = if (field.required) options else listOf("" to stringResource(R.string.mcp_market_skip_field)) + options,
            )
            if (field.description.isNotBlank()) Text(field.description, style = MaterialTheme.typography.bodySmall)
        } else {
            val invalid = value.isNotBlank() && field.values(value) == null
            MuseTextField(
                value = value,
                onValueChange = { if (it.length <= field.maxInputLength) onChange(field.id, it) },
                label = { Text(label) },
                supportingText = {
                    when {
                        invalid -> Text(stringResource(R.string.mcp_market_npm_input_invalid))
                        else -> Column {
                            if (field.description.isNotBlank()) Text(field.description)
                            if (field.repeated) Text(stringResource(R.string.mcp_market_npm_repeated))
                        }
                    }
                },
                enabled = !saving,
                singleLine = !field.repeated,
                isError = invalid,
                keyboardOptions = if (field.secret) KeyboardOptions(keyboardType = KeyboardType.Password) else KeyboardOptions.Default,
                visualTransformation = if (field.secret) PasswordVisualTransformation() else VisualTransformation.None,
            )
        }
    }
    if (command != null) {
        Text(stringResource(R.string.settings_mcp_stdio_command), style = MaterialTheme.typography.labelMedium)
        Text(command, style = MaterialTheme.typography.bodySmall)
    }
    if (!packageValid && npm.fields.all { it.values(values[it.id].orEmpty()) != null }) {
        Text(stringResource(R.string.mcp_market_npm_combination_invalid), color = MaterialTheme.colorScheme.error)
    }
}

@Composable
private fun McpMarketAddressFields(
    variables: List<McpMarketUrlTemplate.Variable>,
    values: Map<String, String>,
    saving: Boolean,
    onChange: (String, String) -> Unit,
) {
    for (variable in variables) {
        val label = if (variable.required) stringResource(R.string.mcp_market_required_field, variable.name) else variable.name
        val value = values[variable.name].orEmpty()
        if (variable.choices.isNotEmpty()) {
            val options = variable.choices.map { it to it }
            MuseDropdown(
                value = value,
                onValueChange = { if (!saving) onChange(variable.name, it) },
                label = label,
                options = if (variable.required) options else listOf("" to stringResource(R.string.mcp_market_skip_field)) + options,
            )
            if (variable.description.isNotBlank()) Text(variable.description, style = MaterialTheme.typography.bodySmall)
        } else {
            val invalid = value.isNotEmpty() && !variable.accepts(value)
            MuseTextField(
                value = value,
                onValueChange = { onChange(variable.name, it.take(McpMarketUrlTemplate.MAX_VALUE_LENGTH)) },
                label = { Text(label) },
                supportingText = {
                    when {
                        invalid && variable.hostLabel -> Text(stringResource(R.string.mcp_market_host_label_invalid))
                        invalid -> Text(stringResource(R.string.mcp_market_address_invalid))
                        variable.description.isNotBlank() -> Text(variable.description)
                    }
                },
                enabled = !saving,
                isError = invalid,
                singleLine = true,
            )
        }
    }
}

private fun Auth.label(): Int = when (this) {
    Auth.REGISTRY -> R.string.mcp_market_auth_unlisted
    Auth.NONE -> R.string.mcp_market_auth_none
    Auth.TOKEN -> R.string.mcp_market_auth_token
    Auth.OAUTH -> R.string.mcp_market_auth_oauth
    Auth.HEADERS -> R.string.mcp_market_auth_headers
    Auth.ENVIRONMENT -> R.string.mcp_market_auth_environment
}

private fun Auth.hint(): Int = when (this) {
    Auth.REGISTRY, Auth.HEADERS, Auth.ENVIRONMENT -> R.string.mcp_market_add_hint
    Auth.NONE -> R.string.mcp_market_connect_no_auth
    Auth.TOKEN -> R.string.mcp_market_connect_token
    Auth.OAUTH -> R.string.mcp_market_connect_oauth
}
