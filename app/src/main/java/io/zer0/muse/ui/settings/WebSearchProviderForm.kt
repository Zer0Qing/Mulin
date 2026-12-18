package io.zer0.muse.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.settings.SettingsSegmentedRow
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.actionItem
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.web.WebSearchConfig
import io.zer0.muse.web.WebSearchProbeReason
import io.zer0.muse.web.WebSearchProviderCatalog
import io.zer0.muse.web.WebSearchProviderEntry
import io.zer0.muse.web.WebSearchRegion
import io.zer0.muse.web.WebSearchResult
import io.zer0.muse.web.probeSearchProvider
import io.zer0.muse.web.providerEntry
import io.zer0.muse.web.withProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient

/**
 * 联网搜索供应商的单家详情表单。
 *
 * 抽成独立文件是为了让 WebSearchSection 不再继续膨胀；这里只负责填写与落库，
 * 不改执行层：类型、默认端点、字段声明全部读 [WebSearchProviderCatalog]，
 * 生效语义仍是 providerName 单选 + providerOrder 排序 + fallbackEnabled 全链回退。
 */
@Composable
internal fun WebSearchProviderTypeSection(
    providerKey: String,
    config: WebSearchConfig,
    settings: SettingsRepository,
    scope: CoroutineScope,
    webSearchClient: OkHttpClient,
    onBack: () -> Unit,
    firstGroup: LazyListScope.() -> Unit = {},
) {
    val localizedResources = LocalResources.current
    val uriHandler = LocalUriHandler.current
    val savedText = stringResource(R.string.settings_saved)
    val saveFailed = stringResource(R.string.common_save_failed)
    val selectedType = providerKey
    val meta = WebSearchProviderCatalog.meta(selectedType)
    val existing = config.providerEntry(selectedType)
    val currentProviderKey = WebSearchProviderCatalog.canonicalKey(config.providerName)
    // 已保存池：新真源优先，旧 apiKeys 映射作兼容回退（迁移前的配置仍可能只有旧字段）。
    val savedPool = existing?.apiKeys.orEmpty().ifEmpty {
        listOfNotNull(
            config.apiKeys.entries.firstOrNull {
                WebSearchProviderCatalog.canonicalKey(it.key).equals(selectedType, ignoreCase = true) &&
                    it.value.isNotBlank()
            }?.value,
            config.apiKey.takeIf {
                it.isNotBlank() && currentProviderKey.equals(selectedType, ignoreCase = true)
            },
        ).distinct()
    }

    // 草稿与已保存值分开：默认显示掩码，留空不代表清空，避免「打开就按保存」把密钥删掉。
    var keyDraft by remember(selectedType) { mutableStateOf("") }
    var keyEdited by remember(selectedType) { mutableStateOf(false) }
    // 普通内置服务的地址由目录托管；旧配置里的 customUrl 只为兼容读取保留，不能继续显示成可用地址。
    val defaultUrl = if (meta.supportsCustomUrl) {
        existing?.customUrl?.takeIf { it.isNotBlank() }
            ?: config.endpoint.takeIf {
                it.isNotBlank() && currentProviderKey.equals(selectedType, ignoreCase = true)
            }
            ?: meta.defaultEndpoint.orEmpty()
    } else {
        meta.defaultEndpoint.orEmpty()
    }
    val storedCustomUrl = existing?.customUrl.orEmpty()
    var urlDraft by remember(selectedType) { mutableStateOf(defaultUrl) }
    var modelDraft by remember(selectedType) { mutableStateOf(existing?.model.orEmpty()) }
    val regionOptions = WebSearchRegion.options(selectedType)
    val savedRegion = WebSearchRegion.from(existing?.extras.orEmpty())
        .takeIf { it in regionOptions } ?: WebSearchRegion.DEFAULT
    var regionDraft by remember(selectedType, savedRegion) { mutableStateOf(savedRegion) }
    var query by remember(selectedType) { mutableStateOf("") }
    var hits by remember(selectedType) { mutableStateOf(emptyList<WebSearchResult>()) }
    var verifyText by remember(selectedType) { mutableStateOf<String?>(null) }
    var verifyFailed by remember(selectedType) { mutableStateOf(false) }
    var testing by remember(selectedType) { mutableStateOf(false) }

    var revision by remember(selectedType) { mutableStateOf(0) }
    var probeJob by remember(selectedType) { mutableStateOf<Job?>(null) }
    fun invalidateProbe() {
        revision++
        probeJob?.cancel()
        probeJob = null
        testing = false
        hits = emptyList()
        verifyFailed = false
        verifyText = null
    }

    LaunchedEffect(selectedType, existing, savedPool, defaultUrl, config.maxResults) { invalidateProbe() }

    var saving by remember { mutableStateOf(false) }
    val dirty = keyEdited ||
        urlDraft.trim() != defaultUrl ||
        modelDraft.trim() != existing?.model.orEmpty() || regionDraft != savedRegion

    fun save() {
        if (saving) return
        if (meta.needsInstanceUrl && urlDraft.isBlank()) {
            verifyFailed = true
            verifyText = localizedResources.getString(R.string.settings_web_search_instance_url_required)
            return
        }
        val keys = WebSearchKeyFieldState.poolToSave(savedPool, keyDraft, keyEdited)
        val entry = WebSearchProviderEntry(
            id = existing?.id ?: selectedType,
            type = selectedType,
            customUrl = if (meta.supportsCustomUrl) urlDraft.trim() else storedCustomUrl,
            apiKeys = keys,
            model = modelDraft.trim(),
            enabled = existing?.enabled ?: true,
        )
        val submittedDraft = keyDraft
        val replaceKeys = keyEdited
        val regionToSave = regionDraft.takeIf { it != savedRegion }
        invalidateProbe()
        saving = true
        scope.launch {
            try {
                settings.updateWebSearchConfig { current ->
                    val previous = current.providerEntry(selectedType)
                    current.withProvider(
                        entry.copy(
                            apiKeys = if (replaceKeys) keys else previous?.apiKeys ?: keys,
                            id = previous?.id ?: entry.id,
                            enabled = previous?.enabled ?: entry.enabled,
                            extras = previous?.extras.orEmpty().let { extras ->
                                if (regionToSave == null) extras else WebSearchRegion.update(extras, regionToSave)
                            },
                        ),
                    )
                }
                if (meta.supportsCustomUrl && urlDraft.trim() == entry.customUrl) {
                    urlDraft = entry.customUrl.ifBlank { meta.defaultEndpoint.orEmpty() }
                }
                if (keyDraft == submittedDraft) {
                    keyDraft = ""
                    keyEdited = false
                }
                invalidateProbe()
                MuseToast.show(savedText)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                io.zer0.common.Logger.w("WebSearchProviderForm", "Could not save provider settings")
                MuseToast.show(saveFailed)
            } finally {
                saving = false
            }
        }
    }

    fun runProbe(submittedQuery: String? = null) {
        if (testing || saving) return
        if (meta.needsInstanceUrl && urlDraft.isBlank()) {
            invalidateProbe()
            verifyFailed = true
            verifyText = localizedResources.getString(R.string.settings_web_search_instance_url_required)
            return
        }
        testing = true
        verifyFailed = false
        verifyText = null
        hits = emptyList()
        val draftKeys = WebSearchKeyFieldState.poolToSave(savedPool, keyDraft, keyEdited)
        val version = revision
        val candidate = config.withProvider(
            WebSearchProviderEntry(
                id = existing?.id ?: selectedType,
                type = selectedType,
                customUrl = if (meta.supportsCustomUrl) urlDraft.trim() else storedCustomUrl,
                apiKeys = draftKeys,
                model = modelDraft.trim(),
                extras = WebSearchRegion.update(existing?.extras.orEmpty(), regionDraft),
                enabled = existing?.enabled ?: true,
            ),
        )
        probeJob = scope.launch {
            val outcome = try {
                if (submittedQuery == null) {
                    probeSearchProvider(webSearchClient, candidate, selectedType, apiKeyDraft = "")
                } else {
                    probeSearchProvider(
                        client = webSearchClient,
                        cfg = candidate,
                        providerKey = selectedType,
                        apiKeyDraft = "",
                        query = submittedQuery,
                        maxResults = config.maxResults.coerceIn(1, 10),
                    )
                }
            } finally {
                if (revision == version) testing = false
            }
            if (revision != version) return@launch
            if (submittedQuery != null) hits = outcome.hits
            verifyFailed = !outcome.ok && (submittedQuery == null || outcome.reason != WebSearchProbeReason.EMPTY)
            verifyText = when {
                existing?.enabled == false ->
                    localizedResources.getString(R.string.ui107_searchmodel_search_disabled)
                submittedQuery != null && outcome.ok ->
                    localizedResources.getQuantityString(R.plurals.ui107_searchmodel_found, outcome.results, outcome.results)
                submittedQuery != null && outcome.reason == WebSearchProbeReason.EMPTY ->
                    localizedResources.getString(R.string.ui107_searchmodel_no_hits)
                outcome.ok -> localizedResources.getString(R.string.settings_web_search_key_verify_ok, outcome.results)
                outcome.reason == WebSearchProbeReason.NOT_USABLE ->
                    localizedResources.getString(
                        if (meta.needsInstanceUrl && urlDraft.isBlank()) {
                            R.string.settings_web_search_instance_url_required
                        } else {
                            R.string.settings_web_search_provider_status_needs_key
                        },
                    )
                outcome.reason == WebSearchProbeReason.EMPTY ->
                    localizedResources.getString(R.string.settings_web_search_key_verify_empty)
                else -> localizedResources.getString(R.string.settings_web_search_status_failed)
            }
        }
    }

    SettingsFormScaffold(
        title = selectedType,
        dirty = dirty,
        onSave = ::save,
        onDismiss = onBack,
        saving = saving,
    ) {
        item(key = "provider_form") {
            Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.cardGap)) {
                CardGroup(title = { Text(stringResource(R.string.ui106_searchmodel_connection)) }) {
                    if (meta.needsKey || meta.supportsCustomUrl || meta.needsModel) content(key = "web_search_fields") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(MusePaddings.cardInner),
                            verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                        ) {
                            if (meta.needsKey) {
                                Text(
                                    stringResource(R.string.settings_web_search_key_pool_hint),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                MuseTextField(
                                    label = { Text(stringResource(R.string.settings_web_search_key_pool_label)) },
                                    fieldContentDescription = stringResource(R.string.settings_web_search_key_pool_label),
                                    value = keyDraft,
                                    onValueChange = {
                                        keyDraft = it
                                        invalidateProbe()
                                        keyEdited = true
                                    },
                                    minLines = 2,
                                    maxLines = 6,
                                    modifier = Modifier.fillMaxWidth().padding(top = MusePaddings.tightGap),
                                )
                                // 输入框默认不回填已保存 Key（防一开屏就泄露），所以必须另给指示行，
                                // 否则用户看不出自己到底配没配过。只报个数，不回显任何 Key 字符。
                                val savedCount = WebSearchKeyFieldState.savedCount(savedPool)
                                if (savedCount > 0) {
                                    Text(
                                        stringResource(R.string.settings_provider_keys_count, savedCount),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(top = MusePaddings.tightGap),
                                    )
                                }
                                // 逐条展示已保存的 Key：掩码行 + 每行删除按钮。完整 Key 永不出现在语义树，
                                // 删除即时落库（走与保存按钮同一套 entries+compat 双写），不用先点保存才生效。
                                savedPool.forEach { key ->
                                    if (key.isBlank()) return@forEach
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(top = MusePaddings.tightGap),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = WebSearchKeyFieldState.masked(key),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                        MuseTactileButton(
                                            icon = MuseIcons.trash,
                                            onClick = {
                                                if (saving) return@MuseTactileButton
                                                saving = true
                                                scope.launch {
                                                    try {
                                                        settings.updateWebSearchConfig { current ->
                                                            val entry = current.providerEntry(selectedType)
                                                                ?: WebSearchProviderEntry(
                                                                    id = selectedType,
                                                                    type = selectedType,
                                                                    customUrl = if (current.providerName == selectedType) {
                                                                        current.endpoint
                                                                    } else {
                                                                        storedCustomUrl
                                                                    },
                                                                    apiKeys = savedPool,
                                                                )
                                                            val remaining = entry.apiKeys.filterNot { it == key }
                                                            current.withProvider(entry.copy(apiKeys = remaining))
                                                        }
                                                        if (keyEdited) {
                                                            val draft = WebSearchKeyFieldState.poolToSave(savedPool, keyDraft, true)
                                                            if (key in draft) {
                                                                keyDraft = draft.filterNot { it == key }.joinToString(", ")
                                                                keyEdited = keyDraft.isNotEmpty()
                                                            }
                                                        }
                                                        invalidateProbe()
                                                    } catch (cancelled: CancellationException) {
                                                        throw cancelled
                                                    } catch (_: Exception) {
                                                        MuseToast.show(saveFailed)
                                                    } finally {
                                                        saving = false
                                                    }
                                                }
                                            },
                                            contentDescription = stringResource(R.string.settings_provider_remove_key),
                                            size = MuseIconSizes.touchTarget,
                                            iconSize = MuseIconSizes.iconSmall,
                                            tint = MaterialTheme.colorScheme.error,
                                        )
                                    }
                                }
                            }
                            if (meta.supportsCustomUrl) {
                                Spacer(Modifier.height(MusePaddings.contentGap))
                                MuseTextField(
                                    label = { Text(stringResource(R.string.settings_web_search_custom_url_optional)) },
                                    value = urlDraft,
                                    onValueChange = {
                                        urlDraft = it
                                        invalidateProbe()
                                    },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth().padding(top = MusePaddings.tightGap),
                                )
                                Text(
                                    stringResource(R.string.settings_web_search_custom_url_hint),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (meta.needsInstanceUrl && urlDraft.isBlank()) {
                                    Text(
                                        stringResource(R.string.settings_web_search_instance_url_required),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                }
                            }
                            if (meta.needsModel) {
                                Spacer(Modifier.height(MusePaddings.contentGap))
                                MuseTextField(
                                    label = { Text(stringResource(R.string.settings_web_search_model_optional)) },
                                    value = modelDraft,
                                    onValueChange = {
                                        modelDraft = it
                                        invalidateProbe()
                                    },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth().padding(top = MusePaddings.tightGap),
                                )
                            }
                        }
                    }
                    if (regionOptions.isNotEmpty()) {
                        content(key = "web_search_region") {
                            SettingsSegmentedRow(
                                title = stringResource(R.string.ui107_searchmodel_region),
                                options = regionOptions.map { region ->
                                    stringResource(
                                        when (region) {
                                            WebSearchRegion.DEFAULT -> R.string.ui107_searchmodel_region_default
                                            WebSearchRegion.SIMPLIFIED_CHINESE -> R.string.ui107_searchmodel_region_chinese
                                            WebSearchRegion.ENGLISH -> R.string.ui107_searchmodel_region_english
                                            WebSearchRegion.UNRESTRICTED -> R.string.ui107_searchmodel_region_unrestricted
                                        },
                                    )
                                },
                                selectedIndex = regionOptions.indexOf(regionDraft),
                                onSelectedChange = { index ->
                                    regionDraft = regionOptions[index]
                                    invalidateProbe()
                                },
                            )
                        }
                    }
                    if (!meta.supportsCustomUrl && defaultUrl.isNotBlank()) {
                        content(key = "web_search_endpoint_details") {
                            Column(
                                modifier = Modifier.padding(MusePaddings.cardInner),
                                verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                            ) {
                                Text(stringResource(R.string.settings_web_search_endpoint_label), style = MaterialTheme.typography.labelLarge)
                                Text(defaultUrl, style = MaterialTheme.typography.bodyMedium)
                                Ui106SearchModelNote(stringResource(R.string.settings_web_search_endpoint_managed))
                            }
                        }
                    }
                }
                CardGroup(title = { Text(stringResource(R.string.ui106_searchmodel_search_test)) }) {
                    content(key = "web_search_test_query") {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(MusePaddings.cardInner),
                            verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                        ) {
                            MuseTextField(
                                value = query,
                                onValueChange = {
                                    query = it
                                    invalidateProbe()
                                },
                                label = { Text(stringResource(R.string.ui107_searchmodel_query)) },
                                fieldContentDescription = stringResource(R.string.ui107_searchmodel_query),
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true,
                            )
                            Ui106SearchModelNote(
                                stringResource(R.string.ui107_searchmodel_query_notice, ui106SearchProviderLabel(selectedType)),
                            )
                        }
                    }
                    val canRunQuery = query.isNotBlank() && !saving && !testing
                    actionItem(
                        key = "web_search_run_query",
                        title = stringResource(R.string.ui107_searchmodel_search),
                        enabled = canRunQuery,
                        modifier = if (canRunQuery) Modifier else Modifier.semantics(mergeDescendants = true) {
                            role = Role.Button
                            disabled()
                        },
                        onClick = { runProbe(query.trim()) },
                    )
                    actionItem(
                        key = "web_search_run_probe",
                        title = stringResource(R.string.settings_web_search_key_verify),
                        loading = testing,
                        enabled = !saving,
                        onClick = { runProbe() },
                    )
                    val status = when {
                        testing -> stringResource(R.string.settings_web_search_testing)
                        verifyText != null -> verifyText.orEmpty()
                        else -> stringResource(R.string.settings_web_search_status_untested)
                    }
                    content(key = "web_search_probe_status") {
                        Ui106SearchModelNote(
                            text = status,
                            modifier = Modifier.padding(MusePaddings.cardInner),
                            isError = verifyFailed && !testing,
                            announce = true,
                        )
                    }
                    hits.forEachIndexed { index, hit ->
                        val link = hit.url.toHttpUrlOrNull()
                        if (link != null) {
                            navigationItem(
                                key = "web_search_hit_$index",
                                title = hit.title.ifBlank { link.host },
                                subtitle = hit.snippet.ifBlank { link.host },
                                onClick = {
                                    try {
                                        uriHandler.openUri(link.toString())
                                    } catch (failure: IllegalArgumentException) {
                                        io.zer0.common.Logger.w("WebSearchProviderForm", "Could not open the search result")
                                        MuseToast.show(localizedResources.getString(R.string.ui107_searchmodel_open_failed))
                                    }
                                },
                            )
                        } else {
                            content(key = "web_search_hit_$index") {
                                Column(Modifier.padding(MusePaddings.cardInner)) {
                                    Text(hit.title, style = MaterialTheme.typography.titleSmall)
                                    Ui106SearchModelNote(hit.snippet)
                                }
                            }
                        }
                    }
                }
            }
        }
        firstGroup()
    }
}
