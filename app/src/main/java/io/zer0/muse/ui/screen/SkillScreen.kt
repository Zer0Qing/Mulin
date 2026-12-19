package io.zer0.muse.ui.screen

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.AppJson
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.usesAuditLocalization
import io.zer0.muse.data.skill.SkillEntity
import io.zer0.muse.data.skill.SkillPackageImporter
import io.zer0.muse.data.skill.SkillPackageResources
import io.zer0.muse.data.skill.SkillPackageStore
import io.zer0.muse.data.skill.SkillRepository
import io.zer0.muse.data.skill.SkillSourceUrl
import io.zer0.muse.data.skill.pluginOwned
import io.zer0.muse.data.skill.runHistoryOwner
import io.zer0.muse.data.skill.runHistoryVersion
import io.zer0.muse.extension.ExtensionRunHistory
import io.zer0.muse.tools.SkillExecutor
import io.zer0.muse.tools.SkillImporter
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseActionSheetRow
import io.zer0.muse.ui.common.form.MusePageTabs
import io.zer0.muse.ui.common.form.MuseSearchField
import io.zer0.muse.ui.common.form.MuseSwitch
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.navigation.MuseTopBar
import io.zer0.muse.ui.common.state.MuseEmptyState
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.common.surface.switchItem
import io.zer0.muse.ui.settings.ExtensionRunHistorySection
import io.zer0.muse.ui.theme.MuseMonoFontFamily
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.koin.compose.koinInject

internal fun SkillPackageImporter.Outcome.toSkillImportMessage(context: Context): String = when (this) {
    is SkillPackageImporter.Outcome.Installed -> context.getString(R.string.skill_imported, skill.name)
    is SkillPackageImporter.Outcome.InstalledGroup -> context.getString(R.string.skill_recipe_imported, skills.size)
    is SkillPackageImporter.Outcome.Failed -> context.getString(R.string.skill_import_error, reason)
}

/**
 * Phase 8.8: Skill(技能/工具)管理页。
 *
 * 列出全部 Skill,支持启用/禁用切换与查看详情(参数 Schema / id / 是否内置)。
 * 视觉沿用 muse warm-paper 风格(SettingsGroup + SectionLabel)。
 *
 * 内置 Skill 由 [MuseApp] 启动时 seed(见 [SkillExecutor.BUILT_IN_SKILLS]),
 * 此页只读展示其元信息,不可删除/编辑(自定义 Skill 后续可扩展)。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SkillScreen(onBack: () -> Unit, skillRepository: SkillRepository = koinInject()) {
    val skills by skillRepository.observeAll.collectAsStateWithLifecycle(initialValue = null)
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val localizedResources = LocalResources.current
    val unnamedText = stringResource(R.string.skill_unnamed)
    val nameCounts = remember(skills) { skills.orEmpty().groupingBy { it.name.trim().lowercase() }.eachCount() }
    fun displayTitle(skill: SkillEntity): String {
        val name = localizedResources.spanishSkillTitle(skill.id) ?: skill.name.ifBlank { unnamedText }
        val sameNameCount = nameCounts[skill.name.trim().lowercase()] ?: 0
        return if (skill.name.isBlank() || sameNameCount > 1) {
            localizedResources.getString(R.string.skill_list_name_with_id, name, skill.id)
        } else {
            name
        }
    }
    var detailTarget by remember { mutableStateOf<SkillEntity?>(null) }
    var deleteConfirmTarget by remember { mutableStateOf<SkillEntity?>(null) }
    var importMessage by remember { mutableStateOf<String?>(null) }
    var importing by remember { mutableStateOf(false) }
    var reviewUrl by remember { mutableStateOf<String?>(null) }
    var exportReview by remember { mutableStateOf<SkillExportReview?>(null) }
    var importDialogVisible by remember { mutableStateOf(false) }
    // P1-09：从 GitHub 仓库地址安装（能力在 SkillPackageImporter.importUrl，这里只做入口）
    var urlDialogVisible by remember { mutableStateOf(false) }
    var urlInput by remember { mutableStateOf("") }
    val packageImporter = remember { SkillPackageImporter(context, skillRepository) }
    val builtInIds = remember {
        SkillExecutor.BUILT_IN_SKILLS.map { it.id }.toSet()
    }

    // v0.23: .skill.json 文件导入 launcher
    val importLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        contract = androidx.activity.result.contract.ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            importing = true
            importDialogVisible = true
            try {
                // 14①: zip 能力包必须走 importUri（落缓存→解包→校验→落库），当文本读只会得到
                // 一句"解析失败"。json/recipe/SKILL.md 仍走下面的文本路径。
                val mime = context.contentResolver.getType(uri).orEmpty()
                val pickedName = uri.lastPathSegment.orEmpty()
                if (mime == "application/zip" || mime == "application/x-zip-compressed" ||
                    pickedName.endsWith(".zip", ignoreCase = true)
                ) {
                    importMessage = packageImporter.importUri(uri).toSkillImportMessage(context)
                    return@launch
                }
                val text = withContext(Dispatchers.IO) {
                    // v1.73: 用 use{} 确保 InputStream/BufferedReader 关闭,避免 FD 泄漏
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        // v1.114: 限制读取 10MB,防止超大文件 OOM
                        val maxReadBytes = 10L * 1024 * 1024
                        val sb = StringBuilder()
                        val buffer = CharArray(8192)
                        var total = 0L
                        input.bufferedReader().use { reader ->
                            while (true) {
                                val read = reader.read(buffer)
                                if (read <= 0) break
                                total += read
                                if (total > maxReadBytes) {
                                    error(
                                        localizedResources.getString(
                                            R.string.code_gap_skill_file_too_large,
                                            maxReadBytes / 1024 / 1024,
                                        ),
                                    )
                                }
                                sb.append(buffer, 0, read)
                            }
                        }
                        sb.toString()
                    } ?: ""
                }
                // SKILL.md 走能力包路径：文本以 YAML 头部开头就不是 .skill.json，
                // 让它落到下面的 recipe/json 分支只会得到一句"解析失败"，用户不知道为什么。
                if (text.trimStart().startsWith("---")) {
                    importMessage = packageImporter.importManifestText(text).toSkillImportMessage(context)
                    return@launch
                }
                when (val result = withContext(Dispatchers.Default) { SkillImporter.parseFile(text) }) {
                    is SkillImporter.RecipeParseResult.Err -> importMessage = result.reason
                    is SkillImporter.RecipeParseResult.Ok -> {
                        val conflict = skillRepository.importNew(result.skills)
                        importMessage = when {
                            conflict != null -> localizedResources.getString(R.string.skill_id_conflict, conflict)
                            result.skills.size == 1 -> localizedResources.getString(R.string.skill_imported, result.skills.single().name)
                            else -> localizedResources.getString(R.string.skill_recipe_imported, result.skills.size)
                        }
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                // H-SKUI1: 捕获导入流程异常,设置错误提示避免崩溃
                importMessage = localizedResources.getString(R.string.skill_import_error, e.message?.take(80))
            } finally {
                importing = false
                importDialogVisible = false
            }
        }
    }

    var search by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableIntStateOf(0) }
    var showManagement by rememberSaveable { mutableStateOf(false) }
    var bulkBusy by remember { mutableStateOf(false) }
    val pendingSkills = remember { mutableStateMapOf<String, Boolean>() }
    suspend fun persistEnabled(skill: SkillEntity, enabled: Boolean) {
        resultOf {
            check(skillRepository.setManagedEnabled(skill, enabled)) {
                localizedResources.getString(R.string.skill_changed)
            }
        }.onError { message, _ ->
            MuseToast.show(localizedResources.getString(R.string.skill_operation_failed, message))
        }
    }
    fun updateEnabled(skill: SkillEntity, enabled: Boolean) {
        if (bulkBusy || skill.id in pendingSkills) return
        pendingSkills[skill.id] = true
        scope.launch {
            try {
                persistEnabled(skill, enabled)
            } finally {
                pendingSkills.remove(skill.id)
            }
        }
    }

    io.zer0.muse.ui.common.surface.MusePageScaffold(
        topBar = {
            MuseTopBar(
                title = stringResource(R.string.skill_management),
                onBack = onBack,
                actions = {
                    MuseTactileButton(
                        icon = MuseIcons.moreVertical,
                        onClick = { showManagement = true },
                        contentDescription = stringResource(R.string.ui106_extension_skill_actions),
                        enabled = !importing,
                    )
                },
            )
        },
    ) { innerPadding ->
        val skillList = skills
        when {
            skillList == null -> {
                Box(Modifier.fillMaxSize().padding(innerPadding), contentAlignment = Alignment.Center) {
                    MuseSpinner()
                }
            }
            else -> {
                // v1.71: 委托属性无法 smart-cast,用局部变量捕获非空值,消除重复 !!
                // L-SK1: 用局部 val 捕获后编译器在 else 分支自动 smart-cast 为非空,无需 !!
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .imePadding()
                        .padding(horizontal = MusePaddings.pageMargin),
                    contentPadding = PaddingValues(top = MusePaddings.sectionGap, bottom = MusePaddings.contentGap),
                    verticalArrangement = Arrangement.spacedBy(MusePaddings.itemGap),
                ) {
                    item(key = "skill_search") {
                        Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                            MuseSearchField(
                                query = search,
                                onQueryChange = { search = it },
                                placeholder = stringResource(R.string.ui106_extension_skill_search),
                            )
                            MusePageTabs(
                                tabs = listOf(
                                    stringResource(R.string.common_all),
                                    stringResource(R.string.common_state_enabled),
                                    stringResource(R.string.common_state_disabled),
                                ),
                                selectedIndex = filter,
                                onSelect = { filter = it },
                            )
                        }
                    }
                    val query = search.trim()
                    val visible = skillList.filter { skill ->
                        val matchesState = filter == 0 || skill.enabled == (filter == 1)
                        matchesState && skill.matchesListQuery(query, localizedResources)
                    }.sortedBy { it.id in builtInIds }
                    items(visible, key = { it.id }) { skill ->
                        SkillRow(
                            skill = skill,
                            title = displayTitle(skill),
                            onToggleEnabled = if (bulkBusy || skill.id in pendingSkills) null else ({ updateEnabled(skill, it) }),
                            onShowDetail = { detailTarget = skill },
                        )
                    }
                    if (visible.isEmpty()) {
                        item(key = "skills_empty") {
                            MuseEmptyState(
                                icon = MuseIcons.puzzle,
                                title = stringResource(
                                    if (skillList.isEmpty()) R.string.skill_no_skill_title else R.string.ui106_extension_skill_no_matches,
                                ),
                                actionText = if (skillList.isEmpty()) null else stringResource(R.string.common_all),
                                onAction = if (skillList.isEmpty()) null else ({
                                    search = ""
                                    filter = 0
                                }),
                            )
                        }
                    }
                }
            }
        }
    }

    if (showManagement) {
        val targets = bulkToggleTargets(skills.orEmpty(), builtInIds)
        val allEnabled = targets.isNotEmpty() && targets.all { it.enabled }
        MuseDialog(
            title = stringResource(R.string.ui106_extension_skill_actions),
            onDismissRequest = { showManagement = false },
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                    MuseActionSheetRow(text = stringResource(R.string.skill_import_cd), enabled = !importing) {
                        showManagement = false
                        runCatching {
                            importLauncher.launch(
                                arrayOf("application/json", "text/plain", "application/zip", "application/x-zip-compressed"),
                            )
                        }
                            .onFailure { importMessage = localizedResources.getString(R.string.skill_open_picker_failed, it.message) }
                    }
                    MuseActionSheetRow(text = stringResource(R.string.skill_url_dialog_title), enabled = !importing) {
                        showManagement = false
                        urlDialogVisible = true
                    }
                    MuseActionSheetRow(text = stringResource(R.string.skill_recipe_export_cd), enabled = !importing) {
                        showManagement = false
                        scope.launch {
                            val list = (skills ?: emptyList()).filterNot { it.id in builtInIds }
                            if (list.isEmpty()) {
                                MuseToast.show(localizedResources.getString(R.string.skill_recipe_empty))
                                return@launch
                            }
                            val review = withContext(Dispatchers.Default) {
                                val skipped = list.mapNotNull { skill -> SkillImporter.exportIssue(skill)?.let { skill to it } }
                                val excluded = skipped.mapTo(mutableSetOf()) { it.first.id }
                                val supported = list.filterNot { it.id in excluded }
                                SkillExportReview(
                                    supported.takeIf { it.isNotEmpty() }?.let { SkillImporter.exportRecipe(it) },
                                    skipped,
                                )
                            }
                            if (review.skipped.isEmpty()) review.share(context) else exportReview = review
                        }
                    }
                    if (targets.isNotEmpty()) {
                        Text(
                            stringResource(R.string.skill_bulk_summary, targets.size, targets.count { it.enabled }),
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(horizontal = MuseSpacing.md),
                        )
                        MuseActionSheetRow(
                            text = stringResource(
                                if (allEnabled) R.string.skill_bulk_disable_all else R.string.skill_bulk_enable_all,
                            ),
                            enabled = !bulkBusy && pendingSkills.isEmpty(),
                        ) {
                            bulkBusy = true
                            scope.launch {
                                try {
                                    targets.forEach { skill -> persistEnabled(skill, !allEnabled) }
                                } finally {
                                    bulkBusy = false
                                }
                            }
                        }
                    }
                }
            },
        )
    }

    detailTarget?.let { target ->
        val skill = skills?.firstOrNull { it.id == target.id } ?: target
        SkillDetailDialog(
            onToggleEnabled = { updateEnabled(skill, it) },
            toggleEnabled = !bulkBusy && skill.id !in pendingSkills,
            skill = skill,
            title = displayTitle(skill),
            isBuiltIn = skill.id in builtInIds,
            onDismiss = { detailTarget = null },
            onDelete = if (skill.id in SkillImporter.RESERVED_IDS || skill.pluginOwned) {
                null
            } else {
                {
                    detailTarget = null
                    deleteConfirmTarget = skill
                }
            },
            // v1.0.92: 导出/分享 skill 为 .skill.json(可再次导入)
            onExport = export@{
                SkillImporter.exportIssue(skill)?.let {
                    MuseToast.show(localizedResources.getString(it.reason()))
                    return@export
                }
                val json = resultOf { SkillImporter.exportToJson(skill) }
                    .onError { msg, _ -> MuseToast.show(localizedResources.getString(R.string.skill_operation_failed, msg)) }
                    .getOrNull()
                if (json != null) {
                    io.zer0.muse.util.ShareIntentHelper.shareTextOrFileSafely(
                        context = context,
                        mime = "application/json",
                        content = json,
                        subject = skill.name,
                        filePrefix = "Mulin-skill",
                        fileExtension = "json",
                    )
                }
            },
            // v1.0.92: 恢复内置 skill 出厂定义(仅内置项提供入口;幂等重置并重新启用)
            onRestore = if (skill.id in builtInIds) {
                {
                    val template = SkillExecutor.BUILT_IN_SKILLS.firstOrNull { it.id == skill.id }
                    if (template != null) {
                        scope.launch {
                            resultOf { skillRepository.upsert(template) }
                                .onSuccess {
                                    MuseToast.show(
                                        localizedResources.getString(R.string.skill_restored, skill.name.ifBlank { skill.id }),
                                    )
                                }
                                .onError { msg, _ ->
                                    MuseToast.show(localizedResources.getString(R.string.skill_operation_failed, msg))
                                }
                        }
                    }
                }
            } else {
                null
            },
        )
    }

    deleteConfirmTarget?.let { skill ->
        MuseDialog(
            onDismissRequest = { deleteConfirmTarget = null },
            title = stringResource(R.string.skill_delete_confirm_title),
            content = {
                Text(
                    text = stringResource(R.string.skill_delete_confirm_message, skill.name.ifBlank { skill.id }),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            confirmText = stringResource(R.string.common_delete),
            onConfirm = {
                deleteConfirmTarget = null
                scope.launch {
                    resultOf { packageImporter.uninstall(skill) }
                        .onError { msg, _ -> MuseToast.show(localizedResources.getString(R.string.skill_delete_failed_ui, msg)) }
                }
            },
            dismissText = stringResource(R.string.common_close),
            onDismiss = { deleteConfirmTarget = null },
            destructive = true,
        )
    }

    // v1.0.92: 导入结果改用一次性 Toast — 旧实现用 AlertDialog 需手动点"知道了",
    // 与导入进度弹窗叠加时用户容易懵(审计 A-4);Toast 自动消失,成功/失败都直达。
    LaunchedEffect(importMessage) {
        importMessage?.let { msg ->
            MuseToast.show(msg)
            importMessage = null
        }
    }

    exportReview?.let { review ->
        MuseDialog(
            title = stringResource(R.string.skill_export_skipped),
            content = {
                Text(
                    review.skipped.joinToString("\n") { (skill, issue) ->
                        skill.name + " · " + localizedResources.getString(issue.reason())
                    },
                )
            },
            onDismissRequest = { exportReview = null },
            confirmText = stringResource(R.string.skill_export_remaining),
            onConfirm = if (review.json == null) {
                null
            } else {
                {
                    exportReview = null
                    review.share(context)
                }
            },
            dismissText = stringResource(if (review.json == null) R.string.common_close else R.string.common_cancel),
        )
    }
    reviewUrl?.let { url ->
        SkillLinkReview(url, { reviewUrl = null }, skillRepository, readImmediately = true)
    }
    if (urlDialogVisible) {
        SkillGitHubImportDialog(
            url = urlInput,
            onUrlChange = { urlInput = it },
            allowRead = !importing,
            onDismiss = { urlDialogVisible = false },
            onRead = { url ->
                urlDialogVisible = false
                reviewUrl = url
                urlInput = ""
            },
        )
    }

    if (importDialogVisible) {
        MuseDialog(
            // 返回只关闭进度展示，导入任务继续运行并在完成后更新结果。
            onDismissRequest = { importDialogVisible = false },
            title = stringResource(R.string.skill_importing),
            content = {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    MuseSpinner(
                        size = 28.dp,
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(stringResource(R.string.skill_importing_detail), style = MaterialTheme.typography.bodySmall)
                }
            },
            dismissText = stringResource(R.string.skill_import_background),
            onDismiss = { importDialogVisible = false },
        )
    }
}

@Composable
internal fun SkillGitHubImportDialog(
    url: String,
    onUrlChange: (String) -> Unit,
    allowRead: Boolean,
    onDismiss: () -> Unit,
    onRead: (String) -> Unit,
) {
    var showInvalidAddress by rememberSaveable(url) { mutableStateOf(false) }
    val addressLabel = stringResource(R.string.skill_github_repository_address)
    MuseDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.skill_url_dialog_title),
        content = {
            MuseTextField(
                value = url,
                onValueChange = onUrlChange,
                label = { Text(addressLabel) },
                fieldContentDescription = addressLabel,
                placeholder = { Text(stringResource(R.string.skill_url_hint)) },
                supportingText = {
                    if (showInvalidAddress) {
                        Text(
                            text = stringResource(R.string.skill_github_repository_invalid),
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    } else {
                        Text(stringResource(R.string.skill_url_help))
                    }
                },
                isError = showInvalidAddress,
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmText = stringResource(R.string.skill_link_read),
        confirmEnabled = url.isNotBlank() && allowRead,
        onConfirm = {
            when (SkillSourceUrl.parse(url)) {
                is SkillSourceUrl.Parsed.GitHub -> onRead(url.trim())
                is SkillSourceUrl.Parsed.Invalid -> showInvalidAddress = true
            }
        },
        onDismiss = onDismiss,
    )
}

@Composable
private fun SkillRow(skill: SkillEntity, title: String, onToggleEnabled: ((Boolean) -> Unit)?, onShowDetail: () -> Unit) {
    val stateLabel = stringResource(if (skill.enabled) R.string.common_state_enabled else R.string.common_state_disabled)
    val managedLabel = stringResource(R.string.skill_list_plugin_managed)
    val switchState = if (skill.pluginOwned) {
        stringResource(R.string.skill_list_managed_switch_state, stateLabel, managedLabel)
    } else {
        stateLabel
    }
    val detailLabel = stringResource(R.string.skill_detail_cd)
    val summary = rememberSkillListPurpose(skill)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MuseShapes.small)
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = MuseSpacing.md, vertical = MuseSpacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
    ) {
        Column(
            modifier = Modifier.weight(1f)
                .heightIn(min = MusePaddings.touchTarget)
                .clickable(role = Role.Button, onClickLabel = detailLabel, onClick = onShowDetail)
                .padding(vertical = MuseSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs, Alignment.CenterVertically),
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (skill.pluginOwned) {
                Text(
                    managedLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (summary.isNotBlank()) {
                Text(
                    summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        MuseSwitch(
            contentDescription = title,
            checked = skill.enabled,
            onCheckedChange = if (skill.pluginOwned) null else onToggleEnabled,
            modifier = Modifier.semantics { stateDescription = switchState },
        )
    }
}

@Composable
private fun SkillDetailDialog(
    skill: SkillEntity,
    title: String,
    isBuiltIn: Boolean,
    onToggleEnabled: (Boolean) -> Unit,
    toggleEnabled: Boolean,
    onDismiss: () -> Unit,
    onDelete: (() -> Unit)?,
    /** v1.0.92: 导出/分享回调(.skill.json 文本,可再次导入)。 */
    onExport: (() -> Unit)? = null,
    /** v1.0.92: 恢复默认回调(仅内置 skill 提供;null 时不显示入口)。 */
    onRestore: (() -> Unit)? = null,
) {
    val sourceLabel = stringResource(
        when {
            skill.pluginOwned -> R.string.skill_detail_plugin_source
            isBuiltIn -> R.string.skill_built_in
            else -> R.string.skill_custom
        },
    )
    var showTechnical by rememberSaveable(skill.id) { mutableStateOf(false) }
    val context = LocalContext.current
    val runHistory = remember(context) { ExtensionRunHistory.get(context, ExtensionRunHistory.Domain.SKILL) }
    val packageStore = remember(context) { SkillPackageStore(context) }
    val packagePath = SkillImporter.promptFilePath(skill.implementationKotlin)
    var resources by remember(skill.id, skill.updatedAt) { mutableStateOf(emptyList<String>()) }
    LaunchedEffect(skill.id, skill.updatedAt, packagePath, packageStore) {
        if (packagePath == packageStore.relativeManifestPath(skill.id)) {
            resources = withContext(Dispatchers.IO) { SkillPackageResources(packageStore.root).list(skill.id) }
        }
    }
    MuseDialog(
        onDismissRequest = onDismiss,
        title = title,
        content = {
            // v1.0.7 修复崩溃:MuseDialog 的 content 区已自带 verticalScroll,嵌套会崩溃
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                DetailLine(label = stringResource(R.string.skill_label_source), value = sourceLabel)
                val description = if (isBuiltIn && LocalResources.current.usesAuditLocalization()) {
                    builtInSkillPurposeStrings[skill.id]?.let { stringResource(it) } ?: skill.description
                } else skill.description
                if (description.isNotEmpty()) {
                    Text(
                        text = description,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                CardGroup {
                    if (skill.pluginOwned) {
                        content(key = "managed") {
                            Text(
                                stringResource(R.string.skill_plugin_managed),
                                modifier = Modifier.padding(MusePaddings.cardInner),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    } else {
                        switchItem(
                            key = "skill_enabled",
                            title = stringResource(R.string.ui106_extension_skill_enable),
                            checked = skill.enabled,
                            enabled = toggleEnabled,
                            onCheckedChange = onToggleEnabled,
                        )
                    }
                }
                // v0.29 P1-5: 能力使用场景示例(帮助用户理解何时触发)
                rememberSkillUseCases()[skill.id]?.let { useCase ->
                    MuseDivider(startIndent = 0.dp)
                    Text(
                        text = stringResource(R.string.skill_use_cases),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text = useCase,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (resources.isNotEmpty()) {
                    Text(stringResource(R.string.ui107_mcp_skill_resources), style = MaterialTheme.typography.titleSmall)
                    resources.forEach { resource ->
                        Text(resource, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                ExtensionRunHistorySection(runHistory, skill.runHistoryOwner(), skill.runHistoryVersion())
                val toggleTechnical = { showTechnical = !showTechnical }
                MuseActionSheetRow(
                    text = stringResource(R.string.ui106_extension_skill_technical),
                    modifier = Modifier.catalogDisclosure(showTechnical, toggleTechnical),
                    icon = if (showTechnical) MuseIcons.chevronUp else MuseIcons.chevronDown,
                    onClick = toggleTechnical,
                )
                ResourceDetails(showTechnical) {
                    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                        Text(
                            text = stringResource(R.string.skill_parameters_schema),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        ParameterSchemaView(
                            parametersJson = skill.parametersJson,
                            requiredSet = skill.requiredJson
                                .takeIf { it.isNotBlank() }
                                ?.let { json ->
                                    resultOf {
                                        AppJson.decodeFromString(kotlinx.serialization.json.JsonArray.serializer(), json)
                                            .mapNotNull { it.jsonPrimitive.contentOrNull }
                                            .toSet()
                                    }.getOrNull()
                                } ?: emptySet(),
                        )
                        MuseDivider()
                        DetailLine(label = "ID", value = skill.id)
                        DetailLine(label = stringResource(R.string.skill_label_category), value = skill.category)
                        DetailLine(label = stringResource(R.string.skill_label_implementation), value = skill.implementationKotlin)
                    }
                }
                if (onExport != null) {
                    MuseActionSheetRow(text = stringResource(R.string.common_share), icon = MuseIcons.share, onClick = onExport)
                }
                if (onRestore != null) {
                    MuseActionSheetRow(text = stringResource(R.string.skill_restore_default), icon = MuseIcons.refresh, onClick = onRestore)
                }
            }
        },
        confirmText = stringResource(R.string.common_close),
        onConfirm = onDismiss,
        dismissText = if (onDelete != null) stringResource(R.string.common_delete) else null,
        onDismiss = onDelete,
    )
}

/**
 * 把 parametersJson(JSON Schema) 渲染成可读的参数列表。
 * 每个参数显示:名称、type、是否必填、description。
 */
@Composable
private fun ParameterSchemaView(parametersJson: String, requiredSet: Set<String>) {
    val params: List<Pair<String, JsonObject?>> = remember(parametersJson) {
        val schemaObj = resultOf<JsonObject> {
            AppJson.decodeFromString(JsonObject.serializer(), parametersJson)
        }.getOrNull() ?: return@remember emptyList()
        val properties = schemaObj["properties"]?.jsonObject ?: return@remember emptyList()
        properties.entries.map { (name, def) ->
            name to (def as? JsonObject)
        }
    }

    if (params.isEmpty()) {
        Text(
            text = parametersJson.ifBlank { "{}" },
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = MuseMonoFontFamily),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        params.forEach { (name, def) ->
            val type = def?.get("type")?.jsonPrimitive?.contentOrNull ?: "string"
            val description = def?.get("description")?.jsonPrimitive?.contentOrNull ?: ""
            val isRequired = name in requiredSet
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = name,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.size(6.dp))
                    Text(
                        text = type,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    if (isRequired) {
                        Spacer(Modifier.size(6.dp))
                        Text(
                            text = stringResource(R.string.tools_param_required),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
                if (description.isNotBlank()) {
                    Text(
                        text = description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/** v0.29 P1-5: 内置 Skill 使用场景说明(帮助用户理解何时触发)。 */
@Composable
private fun rememberSkillUseCases(): Map<String, String> = mapOf(
    "read_file" to stringResource(R.string.skill_use_case_read_file),
    "write_file" to stringResource(R.string.skill_use_case_write_file),
    "http_get" to stringResource(R.string.skill_use_case_http_get),
    "http_post" to stringResource(R.string.skill_use_case_http_post),
    "web_search" to stringResource(R.string.skill_use_case_web_search),
    "web_fetch" to stringResource(R.string.skill_use_case_web_fetch),
    "knowledge_search" to stringResource(R.string.skill_use_case_knowledge_search),
    "arxiv_search" to stringResource(R.string.skill_use_case_arxiv_search),
    "install_skill" to stringResource(R.string.skill_use_case_install_skill),
)

@Composable
private fun DetailLine(label: String, value: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        // LAYOUT-01: 行首固定标签前缀只限行、不取宽（剩余宽度留给右侧取值）
        Text(
            text = "$label: ",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
        // LAYOUT-01: 取值是主文本，取剩余宽度；内容可能较长（如实现说明），保留多行换行能力
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
    }
}

/**
 * 「一键启停」的作用集合。
 *
 * 排除两类：
 *  - 内置技能（`SkillExecutor.BUILT_IN_SKILLS`）：它们是这个应用的手脚，
 *    全关掉等于把模型的所有工具收走，不是用户点「全部停用」时想表达的意思；
 *  - 插件技能（`plugin:` 路由）：它们的启停跟着插件走，单独改会与插件状态打架。
 *
 * 抽成纯函数是因为这段判据决定「一键」到底影响什么，值得单独测。
 */
internal fun bulkToggleTargets(skills: List<SkillEntity>, builtInIds: Set<String>): List<SkillEntity> = skills.filterNot { skill ->
    skill.id in builtInIds || skill.pluginOwned
}

private data class SkillExportReview(
    val json: String?,
    val skipped: List<Pair<SkillEntity, SkillImporter.ExportIssue>>,
) {
    fun share(context: Context) {
        val content = json ?: return
        if (content.length > 10 * 1024 * 1024) {
            MuseToast.show(context.getString(R.string.skill_export_oversize))
            return
        }
        io.zer0.muse.util.ShareIntentHelper.shareTextOrFileSafely(
            context = context,
            mime = "application/json",
            content = content,
            subject = "Mulin Skills",
            filePrefix = "Mulin-skills",
            fileExtension = "json",
        )
    }
}

private fun SkillImporter.ExportIssue.reason(): Int = when (this) {
    SkillImporter.ExportIssue.BUILT_IN -> R.string.skill_export_builtin
    SkillImporter.ExportIssue.PLUGIN -> R.string.skill_export_plugin
    SkillImporter.ExportIssue.PACKAGE -> R.string.skill_export_package
    SkillImporter.ExportIssue.INVALID -> R.string.skill_export_invalid
}
