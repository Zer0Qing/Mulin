package io.zer0.muse.ui.screen

import io.zer0.muse.ui.settings.SettingsSearchFocus
import io.zer0.muse.ui.settings.settingsSearchTarget
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import coil.imageLoader
import io.zer0.common.FileSizeFormatter
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.memory.ai.MemoryAutoSaveScheduler
import io.zer0.memory.compile.MemoryCompiler
import io.zer0.memory.compile.MemoryFileWriter
import io.zer0.memory.dream.MemoryMaintenanceLock
import io.zer0.memory.fact.FactDbProvider
import io.zer0.memory.fact.FactStore
import io.zer0.memory.pin.PinnedMemoryStore
import io.zer0.memory.reflection.MemoryContradictionStore
import io.zer0.memory.summary.MemoryDb
import io.zer0.memory.summary.SessionSummaryManager
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.AgentDreamArchiveStore
import io.zer0.muse.data.chat.ConversationTreeSnapshotStore
import io.zer0.muse.data.groupchat.GroupChatMemoryRepository
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.ui.chat.SessionArtifactCleanup
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseSettingsIcon
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.settings.ChevronRight
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.destructiveItem
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.settings.SettingsSubPageScaffold
import io.zer0.muse.ui.theme.MuseAlpha
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject

private val storageRevision = MutableStateFlow(0L)
private val storageBusy = MutableStateFlow(false)

private data class StorageUsageMeasurement(val revision: Long, val databaseBytes: Long?, val cacheBytes: Long?)

@Composable
fun DataManagementScreen(
    onBack: () -> Unit,
    sessionRepository: SessionRepository = koinInject(),
    factStore: FactStore = koinInject(),
    summaryManager: SessionSummaryManager = koinInject(),
    memoryCompiler: MemoryCompiler = koinInject(),
    // P0-10: 注入分库提供者与 daily 文件写入器,重置记忆需级联清理子助手分库与 daily/*.md
    factDbProvider: FactDbProvider = koinInject(),
    memoryFileWriter: MemoryFileWriter = koinInject(),
    // 重置记忆还要清掉不属于事实表的残留:置顶、Dream 状态/快照/归档、自动保存指纹。
    pinnedMemoryStore: PinnedMemoryStore = koinInject(),
    memoryDb: MemoryDb = koinInject(),
    autoSaveScheduler: MemoryAutoSaveScheduler = koinInject(),
    // 重置还要覆盖上下文检查点、群聊记忆与历史矛盾清单：它们都不在事实表里，
    // 不清的话重置后仍会接回“上次聊到哪”、群聊摘要卡片与旧的矛盾清单。
    groupChatMemoryRepository: GroupChatMemoryRepository = koinInject(),
    contradictionStore: MemoryContradictionStore = koinInject(),
    onOpenBackups: (() -> Unit)? = null,
    onOpenDataImport: (() -> Unit)? = null,
    focusCache: Boolean = false,
) {
    val context = LocalContext.current
    val app = context.applicationContext
    val revision = storageRevision.collectAsState().value
    val busy by storageBusy.collectAsState()
    val failed = stringResource(R.string.storage_cleanup_failed)
    val partial = stringResource(R.string.storage_cleanup_partial)
    val clearChatsDone = stringResource(R.string.data_management_clear_chats_done)
    val clearCacheDone = stringResource(R.string.data_management_clear_cache_done)
    val resetFailed = stringResource(R.string.memory_reset_incomplete)
    val resetMemoryDone = stringResource(R.string.data_management_reset_memory_done)
    val scope = rememberCoroutineScope()
    var measurement by remember { mutableStateOf<StorageUsageMeasurement?>(null) }
    val usage = measurement?.takeIf { it.revision == revision }
    val cacheBytes = usage?.cacheBytes
    val measuring = usage == null
    var cacheReceipt by remember { mutableStateOf<String?>(null) }
    var sessionCount by remember { mutableIntStateOf(-1) }
    var messageCount by remember { mutableIntStateOf(-1) }
    var memoryCount by remember { mutableIntStateOf(-1) }
    var resetting by remember { mutableStateOf(false) }

    suspend fun countFacts(): Int = factStore.size() +
        factDbProvider.listAssistantDbIds(strict = true).sumOf { factDbProvider.getFactStore(it).size() }

    var showClearChatsDialog by remember { mutableStateOf(false) }
    var showClearCacheDialog by remember { mutableStateOf(false) }
    var showResetMemoryDialog by remember { mutableStateOf(false) }

    LaunchedEffect(revision, busy) {
        if (busy) return@LaunchedEffect
        measurement = withContext(Dispatchers.IO) {
            suspend fun <T> measure(block: suspend () -> T): T? = resultOf { block() }
                .onError { _, cause -> Logger.w("DataManagementScreen", "Could not read storage usage", cause) }
                .getOrNull()
            sessionCount = measure { sessionRepository.getSessionCount() } ?: -1
            messageCount = measure { sessionRepository.getTotalMessageCount() } ?: -1
            memoryCount = measure {
                countFacts()
            } ?: -1
            val database = measure {
                StorageMaintenance.databaseBytes(checkNotNull(app.getDatabasePath("muse.db").parentFile))
            }
            val cache = measure {
                val disk = app.imageLoader.diskCache?.size ?: 0L
                val inspection = StorageMaintenance.inspect(app.cacheDir)
                check(inspection.failures == 0)
                inspection.bytes + disk
            }
            StorageUsageMeasurement(revision, database, cache)
        }
    }

    fun clean(done: String, action: suspend () -> Int) {
        if (!storageBusy.compareAndSet(false, true)) return
        scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            try {
                withContext(NonCancellable) {
                    val failures = resultOf { withContext(Dispatchers.IO) { action() } }
                        .onError { _, cause -> Logger.w("DataManagementScreen", "Cleanup failed", cause) }
                        .getOrNull()
                    MuseToast.show(
                        when (failures) {
                            null -> failed
                            0 -> done
                            else -> partial
                        },
                    )
                }
            } finally {
                storageRevision.value += 1
                storageBusy.value = false
            }
        }
    }

    val showLinks = onOpenBackups != null || onOpenDataImport != null
    SettingsSubPageScaffold(
        title = stringResource(R.string.settings_nav_storage),
        // The usage and counts cards are followed by optional backup links, then cache.
        initialItemIndex = if (!focusCache) 0 else if (showLinks) 3 else 2,
        onBack = onBack,
    ) {
        item(key = "storage_usage") {
            Ui106StorageUsage(usage?.databaseBytes, cacheBytes, measuring)
        }
        item(key = "storage_counts") {
            val unavailable = stringResource(R.string.ui106_safety_unavailable)
            CardGroup(title = { Text(stringResource(R.string.settings_nav_usage)) }) {
                content {
                    Column(
                        modifier = Modifier.padding(MusePaddings.cardInner),
                        verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
                    ) {
                        Ui106StorageStat(stringResource(R.string.storage_sessions), sessionCount.takeIf { it >= 0 }?.toString() ?: unavailable)
                        Ui106StorageStat(stringResource(R.string.storage_messages), messageCount.takeIf { it >= 0 }?.toString() ?: unavailable)
                        Ui106StorageStat(stringResource(R.string.storage_memories), memoryCount.takeIf { it >= 0 }?.toString() ?: unavailable)
                    }
                }
            }
        }
        if (showLinks) {
            item(key = "storage_backup_links") {
                CardGroup {
                    onOpenBackups?.let { open ->
                        navigationItem(title = stringResource(R.string.settings_nav_backup), icon = MuseIcons.archive, onClick = open)
                    }
                    onOpenDataImport?.let { open ->
                        navigationItem(title = stringResource(R.string.settings_nav_import), icon = MuseIcons.download, onClick = open)
                    }
                }
            }
        }
        item(key = "storage_maintenance") {
            ClearCacheCard(cacheBytes, measuring, canRun = !busy && !resetting) {
                showClearCacheDialog = true
            }
        }
        cacheReceipt?.let { receipt ->
            item(key = "storage_cache_receipt") {
                Text(receipt, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            }
        }
        if (busy || resetting) {
            item(key = "storage_cleanup_progress") {
                Text(
                    stringResource(R.string.ui106_safety_cleaning),
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        item(key = "clear_data") {
            CardGroup(title = { Text(stringResource(R.string.ui106_safety_delete_data)) }) {
                destructiveItem(
                    title = stringResource(R.string.data_management_clear_chats),
                    enabled = !busy && !resetting,
                    onClick = { showClearChatsDialog = true },
                )
                destructiveItem(
                    title = stringResource(R.string.data_management_reset_memory),
                    enabled = !busy && !resetting,
                    onClick = { showResetMemoryDialog = true },
                )
            }
        }
    }

    if (showClearChatsDialog) {
        MuseDialog(
            onDismissRequest = { showClearChatsDialog = false },
            title = stringResource(R.string.data_management_clear_chats),
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                    if (sessionCount >= 0 && messageCount >= 0) {
                        Text(stringResource(R.string.settings_backup_summary_sessions, sessionCount, messageCount))
                    }
                    Text(stringResource(R.string.storage_chats_confirm))
                }
            },
            confirmText = stringResource(R.string.data_management_clear_chats),
            onConfirm = {
                showClearChatsDialog = false
                clean(clearChatsDone) {
                    sessionRepository.clearConversations { deletedIds ->
                        val snapshots = org.koin.core.context.GlobalContext.get().getOrNull<ConversationTreeSnapshotStore>()
                        SessionArtifactCleanup.purge(
                            sessionIds = deletedIds,
                            snapshotStore = snapshots,
                            reason = "清除全部聊天",
                        )
                    }.failures
                }
            },
            destructive = true,
        )
    }
    if (showClearCacheDialog) {
        MuseDialog(
            onDismissRequest = { showClearCacheDialog = false },
            title = stringResource(R.string.data_management_clear_cache),
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                    cacheBytes?.let { Ui106StorageStat(stringResource(R.string.storage_cache_size), formatFileSize(it)) }
                    Text(stringResource(R.string.storage_cache_confirm))
                }
            },
            confirmText = stringResource(R.string.data_management_clear_cache),
            onConfirm = {
                showClearCacheDialog = false
                if (revision != storageRevision.value || resetting || (cacheBytes ?: 0L) <= 0L) return@MuseDialog
                cacheReceipt = null
                clean(clearCacheDone) {
                    val disk = app.imageLoader.diskCache
                    val now = System.currentTimeMillis()
                    val before = StorageMaintenance.inspect(app.cacheDir, now = now).bytes + (disk?.size ?: 0L)
                    disk?.clear()
                    val result = StorageMaintenance.inspect(app.cacheDir, clear = true, now = now)
                    val remainingDisk = disk?.size ?: 0L
                    val after = StorageMaintenance.inspect(app.cacheDir, now = now).bytes + remainingDisk
                    val failures = result.failures + if (remainingDisk > 0L) 1 else 0
                    val released = formatFileSize((before - after).coerceAtLeast(0L))
                    withContext(Dispatchers.Main) {
                        cacheReceipt = context.getString(
                            if (failures == 0) R.string.ui107_backup_cache_released else R.string.ui107_backup_cache_partial,
                            released,
                        )
                    }
                    failures
                }
            },
            destructive = true,
        )
    }
    if (showResetMemoryDialog) {
        MuseDialog(
            onDismissRequest = { showResetMemoryDialog = false },
            title = stringResource(R.string.data_management_reset_memory),
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                    if (memoryCount >= 0) Ui106StorageStat(stringResource(R.string.storage_memories), memoryCount.toString())
                    Text(stringResource(R.string.data_management_reset_memory_confirm))
                }
            },
            confirmText = stringResource(R.string.data_management_reset_memory),
            onConfirm = {
                showResetMemoryDialog = false
                resetting = true
                scope.launch {
                    try {
                        val result = withContext(Dispatchers.IO) {
                            MemoryMaintenanceLock.mutex.withLock {
                                val reset = MemoryResetResult()
                                if (!io.zer0.common.ProcessWriteGate.restoring) {
                                    reset.attempt { factStore.clearAllWithLinks() }
                                    reset.attempt {
                                        factDbProvider.listAssistantDbIds(strict = true).forEach { assistantId ->
                                            reset.attempt { factDbProvider.getFactStore(assistantId).clearAllWithLinks() }
                                        }
                                    }
                                    reset.attempt { memoryFileWriter.clearDailyFilesForReset() }
                                    reset.attempt { summaryManager.clearAll() }
                                    reset.attempt { memoryCompiler.clearAll() }
                                    reset.attempt { memoryDb.compiledSectionDao().clearAll(java.time.Instant.now().toString()) }
                                    reset.attempt { memoryDb.contextCheckpointDao().deleteAll() }
                                    reset.attempt { check(groupChatMemoryRepository.deleteAll().isSuccess) }
                                    reset.attempt { check(contradictionStore.clearAll()) }
                                    reset.attempt { pinnedMemoryStore.clearAll() }
                                    reset.attempt { memoryDb.memoryDreamDao().deleteAllStates() }
                                    reset.attempt { memoryDb.memoryDreamDao().deleteAllRevisions() }
                                    reset.attempt {
                                        AgentDreamArchiveStore(File(context.filesDir, AgentDreamArchiveStore.DIRECTORY))
                                            .clear(strict = true)
                                    }
                                    reset.attempt { autoSaveScheduler.invalidateFingerprintCacheForReset() }
                                } else {
                                    return@withLock false to memoryCount
                                }
                                val remaining = io.zer0.common.resultOf { countFacts() }.getOrNull()
                                (reset.complete && remaining == 0) to remaining
                            }
                        }
                        memoryCount = result.second ?: -1
                        MuseToast.show(if (result.first) resetMemoryDone else resetFailed)
                    } finally {
                        resetting = false
                    }
                }
            },
            destructive = true,
        )
    }
}

@Composable
internal fun ClearCacheCard(cacheBytes: Long?, measuring: Boolean, canRun: Boolean, onClick: () -> Unit) {
    val enabled = canRun && !measuring && cacheBytes != null && cacheBytes > 0L
    CardGroup {
        item(
            onClick = onClick.takeIf { enabled },
            modifier = Modifier.settingsSearchTarget(SettingsSearchFocus.Cache, ready = !measuring).then(
                if (enabled) Modifier else Modifier.alpha(MuseAlpha.disabled).semantics(mergeDescendants = true) { disabled() },
            ),
            leadingContent = { MuseSettingsIcon(MuseIcons.database) },
            headlineContent = { Text(stringResource(R.string.data_management_clear_cache)) },
            trailingContent = if (enabled) ({ ChevronRight() }) else null,
        )
    }
}

private fun formatFileSize(bytes: Long): String = FileSizeFormatter.format(bytes)

internal class MemoryResetResult {
    var complete = true
        private set

    suspend fun attempt(clear: suspend () -> Unit) {
        try {
            clear()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            complete = false
            Logger.w("DataManagementScreen", "Memory reset step failed", e)
        }
    }
}
