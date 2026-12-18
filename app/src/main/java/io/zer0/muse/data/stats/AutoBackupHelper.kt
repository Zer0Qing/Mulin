package io.zer0.muse.data.stats

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import io.zer0.common.AppDispatchers
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.memory.fact.FactDb
import io.zer0.memory.summary.MemoryDb
import io.zer0.muse.backup.AutoBackupDatabaseRecovery
import io.zer0.muse.backup.autoBackupOperationMutex
import io.zer0.muse.backup.inspectAutoBackup
import io.zer0.muse.data.AtomicFileStore
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.session.MessageDao
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.ui.theme.MuseDateFormats
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * v1.107 自动备份助手。
 *
 * F-26(功能完善度审查): 将三个核心数据库打包为 ZIP 备份到内部存储 `backups/` 子目录,
 * 覆盖会话/消息(muse.db)、记忆摘要/编译产物(memory.db)、元事实(facts.db),
 * 并记录每次备份结果到 [auto_backup_log][AutoBackupLogEntity] 表,用于备份历史查看与恢复。
 *
 * 备份策略(由 WorkManager 周期任务驱动):
 *  - 频率: 每日 1 次(只在实际有新消息时才真正复制);
 *  - 保留: 最近 [DEFAULT_KEEP_COUNT] 份,超出自动清理最旧的;
 *  - 路径: `getDatabasePath("muse.db").parentFile/backups/`,包名 `muse_backup_yyyyMMdd_HHmmss.zip`。
 *
 * @param autoBackupLogDao 备份日志 DAO
 * @param context 用于获取数据库路径
 * @param messageDao 用于备份时记录消息总数
 * @param settings 用于导出/恢复设置快照(设置项随自动备份一起走)
 */
class AutoBackupHelper(
    private val autoBackupLogDao: AutoBackupLogDao,
    private val context: Context,
    private val messageDao: MessageDao,
    private val settings: SettingsRepository,
    private val museDb: MuseDb,
    private val memoryDb: MemoryDb,
    private val factDb: FactDb,
) {

    companion object {
        private const val TAG = "AutoBackupHelper"

        /** 备份文件前缀。 */
        private const val BACKUP_FILE_PREFIX = "muse_backup_"

        /** 备份文件后缀。 */
        private const val BACKUP_FILE_SUFFIX = ".zip"

        /** 备份子目录名。 */
        private const val BACKUP_DIR_NAME = "backups"

        /** 备份包内各数据库条目名。 */
        const val ENTITY_MUSE_DB = "muse.db"
        const val ENTITY_MEMORY_DB = "memory.db"
        const val ENTITY_FACTS_DB = "facts.db"

        /**
         * v2.6.x: 设置快照条目名。
         *
         * 手动导出与云备份一直包含设置快照,而每日自动备份此前只打包三个数据库,
         * 用户从「最近备份记录」一键恢复后设置会丢。这里把设置也并入自动备份包,
         * 口径与手动导出保持一致:只含非敏感白名单键(不含供应商密钥等凭据)。
         * 旧备份包没有这个条目时,恢复侧按“无设置快照”兼容处理。
         */
        const val ENTITY_SETTINGS = "settings.json"
        const val ENTITY_FORMAT = "snapshot-format"
        const val FORMAT_COMPLETE = "1"

        /** 默认保留的备份数。 */
        private const val DEFAULT_KEEP_COUNT = 7

        /** 快照写入空间预检的固定余量（字节）。 */
        internal const val SNAPSHOT_SPACE_RESERVE_BYTES = 64L * 1024 * 1024

        /**
         * 估算一次自动快照所需的可用空间。
         *
         * 三个库连同 WAL 会先落到 staging，再压缩为 backups/ 下的临时包，
         * 因此按「库体积 + WAL」的两倍再加固定余量预检，避免写满后留下半成品。
         */
        internal fun snapshotSpaceRequirement(dbAndWalBytes: Long): Long {
            val doubled = if (dbAndWalBytes > (Long.MAX_VALUE - SNAPSHOT_SPACE_RESERVE_BYTES) / 2) {
                Long.MAX_VALUE
            } else {
                dbAndWalBytes.coerceAtLeast(0L) * 2
            }
            return if (doubled > Long.MAX_VALUE - SNAPSHOT_SPACE_RESERVE_BYTES) {
                Long.MAX_VALUE
            } else {
                doubled + SNAPSHOT_SPACE_RESERVE_BYTES
            }
        }

        /** backups/ 与 staging 所在目录都满足空间需求时才允许写入。 */
        internal fun hasSnapshotSpace(requiredBytes: Long, backupFreeBytes: Long, stagingFreeBytes: Long): Boolean =
            backupFreeBytes >= requiredBytes && stagingFreeBytes >= requiredBytes

        /** 去重与失败退避状态文件（与快照同目录，不以快照前缀命名，不会被保留策略删除）。 */
        internal const val AUTO_BACKUP_STATE_FILE = ".auto_backup_state.json"

        /** 失败退避起点：首次失败后 1 小时内不再自动重试。 */
        internal const val FAILURE_BACKOFF_BASE_MS = 60L * 60L * 1000L

        /** 失败退避上限：连续失败最多间隔 24 小时。 */
        internal const val FAILURE_BACKOFF_MAX_MS = 24L * 60L * 60L * 1000L

        /** 连续失败次数对应的退避时长：1h、2h、4h…封顶 24h。 */
        internal fun failureBackoffMillis(consecutiveFailures: Int): Long {
            if (consecutiveFailures <= 0) return 0L
            var backoff = FAILURE_BACKOFF_BASE_MS
            var step = 1
            while (step < consecutiveFailures && backoff < FAILURE_BACKOFF_MAX_MS) {
                backoff *= 2
                step += 1
            }
            return backoff.coerceAtMost(FAILURE_BACKOFF_MAX_MS)
        }

        /**
         * 数据库内容指纹：对每个库及其 `-wal` 的内容做 SHA-256。
         * 文件缺失或不可读时返回 null，调用方按“有效性不明”处理并继续备份，而不是跳过。
         */
        internal fun databaseFingerprint(databaseFiles: List<File>): String? {
            if (databaseFiles.isEmpty()) return null
            val digest = MessageDigest.getInstance("SHA-256")
            for (file in databaseFiles) {
                if (!file.isFile) return null
                if (!updateDigest(digest, file)) return null
                val wal = File("${file.path}-wal")
                if (wal.exists()) {
                    if (!wal.isFile || !updateDigest(digest, wal)) return null
                } else {
                    digest.update("wal:absent".toByteArray(Charsets.UTF_8))
                }
            }
            return digest.digest().toHex()
        }

        internal fun archiveDigest(file: File): String? {
            val digest = MessageDigest.getInstance("SHA-256")
            return if (updateDigest(digest, file)) digest.digest().toHex() else null
        }

        private fun updateDigest(digest: MessageDigest, file: File): Boolean = try {
            digest.update("file:${file.name}:${file.length()}\n".toByteArray(Charsets.UTF_8))
            file.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    digest.update(buffer, 0, read)
                }
            }
            true
        } catch (error: Exception) {
            Logger.w(TAG, "fingerprint: 无法读取 ${file.name}: ${error.message}")
            false
        }

        /** 数据库内容指纹与设置快照共同组成去重指纹；任一部分未知都返回 null。 */
        internal fun combinedFingerprint(databaseDigest: String?, settingsSnapshotJson: String?): String? {
            if (databaseDigest.isNullOrBlank() || settingsSnapshotJson == null) return null
            val digest = MessageDigest.getInstance("SHA-256")
            digest.update(databaseDigest.toByteArray(Charsets.UTF_8))
            digest.update(0.toByte())
            digest.update(settingsSnapshotJson.toByteArray(Charsets.UTF_8))
            return digest.digest().toHex()
        }

        /** 仅在当前指纹与上次成功指纹都明确且一致时才允许跳过备份。 */
        internal fun shouldSkipUnchanged(currentFingerprint: String?, lastSuccessFingerprint: String?): Boolean =
            !currentFingerprint.isNullOrBlank() && !lastSuccessFingerprint.isNullOrBlank() &&
                currentFingerprint == lastSuccessFingerprint

        /** 失败退避窗口内不重复尝试；状态未知（无失败记录或时间非法）时不退避。 */
        internal fun shouldDeferForBackoff(now: Long, state: AutoBackupState): Boolean =
            state.consecutiveFailures > 0 && state.nextAttemptAt > now

        internal fun encodeAutoBackupState(state: AutoBackupState): String =
            AppJson.encodeToString(AutoBackupState.serializer(), state)

        internal fun decodeAutoBackupState(text: String): AutoBackupState? =
            runCatching { AppJson.decodeFromString(AutoBackupState.serializer(), text) }.getOrNull()

        private fun ByteArray.toHex(): String = joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
    }

    /**
     * 执行一次备份。
     *
     * 步骤:
     *  1. 对三个数据库(muse.db/memory.db/facts.db)分别执行 `VACUUM INTO`
     *     生成一致性快照(含 WAL 中未 checkpoint 部分);
     *  2. 将快照打包为 `muse_backup_yyyyMMdd_HHmmss.zip` 存入 backups/;
     *  3. 记录备份结果(路径、大小、消息总数)到 auto_backup_log。
     *
     * 在 [AppDispatchers.io] 上执行。任一步骤异常时记录失败日志并返回 false,不向上抛出。
     *
     * @return true 表示备份成功
     */
    suspend fun backupNow(): Boolean = autoBackupOperationMutex.withLock { writeSnapshot(automatic = false) }

    suspend fun backupIfDue(): Boolean = autoBackupOperationMutex.withLock { writeSnapshot() }

    private suspend fun writeSnapshot(): Boolean = writeSnapshot(automatic = true)

    private suspend fun writeSnapshot(automatic: Boolean): Boolean = withContext(AppDispatchers.io) {
        // B-7: 备份恢复(文件级替换 DB)窗口内不再触发自动备份,避免对正在替换的库做 VACUUM。
        if (io.zer0.common.ProcessWriteGate.restoring) {
            Logger.w(TAG, "backupNow: 备份恢复进行中,跳过本次自动备份")
            return@withContext false
        }
        Logger.i(TAG, "backupNow: 开始备份")
        val now = System.currentTimeMillis()

        val backupDir = ensureBackupDir()
        val dbNames = listOf(ENTITY_MUSE_DB, ENTITY_MEMORY_DB, ENTITY_FACTS_DB)
        if (backupDir == null) {
            val reason = "backup dir missing"
            Logger.w(TAG, "backupNow: $reason")
            logResult(success = false, path = "", size = 0L, now = now, error = reason)
            return@withContext false
        }

        // 内容指纹去重：仅当上次成功快照仍可读且指纹一致时跳过；状态、指纹或快照任一无法确认都照常备份。
        val dbFiles = dbNames.mapNotNull { context.getDatabasePath(it) }.takeIf { it.size == dbNames.size }
        val settingsJson = exportSettingsSnapshotJson()
        val fingerprint = combinedFingerprint(dbFiles?.let { databaseFingerprint(it) }, settingsJson)
        val previousState = readState(backupDir)
        if (automatic && previousState != null &&
            shouldSkipUnchanged(fingerprint, previousState.lastSuccessFingerprint) &&
            lastSnapshotUsable(backupDir, previousState)
        ) {
            Logger.i(TAG, "backupNow: 数据库与设置均未变化且最近快照可用,跳过本次备份")
            return@withContext true
        }
        if (automatic && previousState != null && shouldDeferForBackoff(now, previousState)) {
            Logger.i(TAG, "backupNow: 上次备份失败退避中,跳过本次自动备份")
            return@withContext false
        }
        // 本地库来自更高版本应用时不做快照，避免降级环境继续触碰高版本库。
        val newerDatabase = dbFiles?.firstOrNull { file ->
            runCatching { AutoBackupDatabaseRecovery.ensureLocalDatabaseSupported(file) }.isFailure
        }
        if (newerDatabase != null) {
            val reason = "local database newer than app: ${newerDatabase.name}"
            Logger.w(TAG, "backupNow: $reason")
            logResult(success = false, path = "", size = 0L, now = now, error = reason)
            recordFailure(backupDir, now)
            return@withContext false
        }

        // 写入前预查空间：不足时直接失败并保留原有快照，不产生新的临时文件。
        val dbAndWalBytes = dbNames.sumOf { name ->
            context.getDatabasePath(name)?.let { dbFile ->
                dbFile.length().coerceAtLeast(0L) + File(dbFile.path + "-wal").length().coerceAtLeast(0L)
            } ?: 0L
        }
        val requiredBytes = snapshotSpaceRequirement(dbAndWalBytes)
        val backupFreeBytes = backupDir.usableSpace
        val stagingFreeBytes = context.cacheDir?.usableSpace ?: 0L
        if (!hasSnapshotSpace(requiredBytes, backupFreeBytes, stagingFreeBytes)) {
            val reason = "insufficient storage space"
            Logger.w(TAG, "backupNow: $reason (need=$requiredBytes backupFree=$backupFreeBytes stagingFree=$stagingFreeBytes)")
            logResult(success = false, path = "", size = 0L, now = now, error = reason)
            recordFailure(backupDir, now)
            return@withContext false
        }

        // 1. 各库生成一致性快照到临时目录
        val staging = File(context.cacheDir, "auto_backup_staging_${UUID.randomUUID()}")
        val timestamp = MuseDateFormats.format(MuseDateFormats.FILE_TIMESTAMP_UNDERSCORE, now, Locale.US)
        val standardTarget = File(backupDir, "$BACKUP_FILE_PREFIX$timestamp$BACKUP_FILE_SUFFIX")
        val target = if (!standardTarget.exists()) standardTarget else
            File(backupDir, "$BACKUP_FILE_PREFIX${timestamp}_${UUID.randomUUID()}$BACKUP_FILE_SUFFIX")
        val pending = File(backupDir, ".snapshot-${UUID.randomUUID()}.tmp")
        val zipped = try {
            check(staging.mkdirs()) { "snapshot staging unavailable" }
            museDb.openHelper.writableDatabase
            memoryDb.openHelper.writableDatabase
            factDb.openHelper.writableDatabase
            val snapshots = dbNames.map { name ->
                check(!backupBlocksRestore("数据库快照")) { "restore in progress" }
                val source = context.getDatabasePath(name)
                val snapshot = File(staging, name)
                check(source.isFile && vacuumInto(source, snapshot)) { "$name snapshot failed" }
                name to snapshot
            }
            val settingsFile = checkNotNull(writeSettingsSnapshot(staging)) { "settings snapshot failed" }
            val formatFile = File(staging, ENTITY_FORMAT).apply { writeText(FORMAT_COMPLETE) }
            check(!backupBlocksRestore("备份压缩包")) { "restore in progress" }
            check(zipSnapshots(snapshots + listOf(ENTITY_SETTINGS to settingsFile, ENTITY_FORMAT to formatFile), pending))
            check(!backupBlocksRestore("备份发布")) { "restore in progress" }
            // 目标名已避开同名旧快照，原子替换失败时原有快照保持不动。
            java.nio.file.Files.move(
                pending.toPath(),
                target.toPath(),
                java.nio.file.StandardCopyOption.ATOMIC_MOVE,
            )
            true
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Logger.w(TAG, "自动备份未生成完整快照", error)
            false
        } finally {
            pending.delete()
            staging.deleteRecursively()
        }

        if (zipped) {
            if (io.zer0.common.ProcessWriteGate.restoring ||
                backupBlocksRestore("备份结果")
            ) {
                return@withContext false
            }
            val messageCount = try {
                messageDao.countMessages().toLong()
            } catch (e: Exception) {
                Logger.w(TAG, "backupNow: 读取消息总数失败: ${e.message}", e)
                0L
            }
            logResult(
                success = true,
                path = target.absolutePath,
                size = target.length(),
                now = now,
                error = "",
                messageCount = messageCount,
            )
            recordSuccess(backupDir, target, fingerprint)
            Logger.i(TAG, "backupNow: 完整快照已生成 (${target.length()} bytes)")
        } else {
            logResult(
                success = false,
                path = target.absolutePath,
                size = 0L,
                now = now,
                error = "",
            )
            if (!io.zer0.common.ProcessWriteGate.restoring) recordFailure(backupDir, now)
        }
        zipped
    }

    /**
     * 把当前设置快照写为备份包内的 JSON 条目。
     *
     * 只含 [SettingsRepository.exportSettingsSnapshot] 的非敏感白名单键（不含供应商密钥、
     * 云备份凭据等——这些依赖设备级 SecureKeyStore，跨设备无法解密）。
     * 导出失败时返回 null，由调用方拒绝发布不完整的快照。
     */
    private suspend fun writeSettingsSnapshot(staging: File): File? {
        if (io.zer0.common.ProcessWriteGate.restoring) return null
        return runCatching {
            val snapshot = settings.exportSettingsSnapshot(includeSecrets = false)
            val target = File(staging, ENTITY_SETTINGS)
            target.writeText(
                AppJson.encodeToString(
                    MapSerializer(String.serializer(), String.serializer()),
                    snapshot,
                ),
            )
            target
        }.getOrElse {
            Logger.w(TAG, "backupNow: 设置快照导出失败,跳过: ${it.message}")
            null
        }
    }

    private suspend fun exportSettingsSnapshotJson(): String? = if (io.zer0.common.ProcessWriteGate.restoring) {
        null
    } else {
        runCatching {
            AppJson.encodeToString(
                MapSerializer(String.serializer(), String.serializer()),
                settings.exportSettingsSnapshot(includeSecrets = false),
            )
        }.getOrElse {
            Logger.w(TAG, "backupNow: 设置快照导出失败,按未知指纹处理: ${it.message}")
            null
        }
    }

    private fun readState(backupDir: File): AutoBackupState? {
        val file = File(backupDir, AUTO_BACKUP_STATE_FILE)
        if (!file.isFile) return null
        val state = runCatching { decodeAutoBackupState(file.readText()) }.getOrNull()
        if (state == null) Logger.w(TAG, "backupNow: 自动备份状态无法解析,按未知状态处理")
        return state
    }

    private fun writeState(backupDir: File, state: AutoBackupState) {
        runCatching {
            AtomicFileStore.writeText(File(backupDir, AUTO_BACKUP_STATE_FILE), encodeAutoBackupState(state))
        }.onFailure { Logger.w(TAG, "backupNow: 写入自动备份状态失败: ${it.message}", it) }
    }

    private fun lastSnapshotUsable(backupDir: File, state: AutoBackupState): Boolean = runCatching {
        val path = state.lastSuccessPath
        if (path.isBlank()) return@runCatching false
        val file = File(path)
        if (!file.isFile) return@runCatching false
        if (file.parentFile?.canonicalFile != backupDir.canonicalFile) return@runCatching false
        if (state.lastSuccessSize > 0L && file.length() != state.lastSuccessSize) return@runCatching false
        if (state.archiveDigest.isBlank() || archiveDigest(file) != state.archiveDigest) return@runCatching false
        inspectAutoBackup(file)
        true
    }.getOrDefault(false)

    private fun recordSuccess(backupDir: File, target: File, fingerprint: String?) {
        writeState(
            backupDir,
            AutoBackupState(
                lastSuccessFingerprint = fingerprint.orEmpty(),
                lastSuccessPath = target.absolutePath,
                lastSuccessSize = target.length(),
                archiveDigest = archiveDigest(target).orEmpty(),
                consecutiveFailures = 0,
                lastFailureAt = 0L,
                nextAttemptAt = 0L,
            ),
        )
    }

    private fun recordFailure(backupDir: File, now: Long) {
        val previous = readState(backupDir) ?: AutoBackupState()
        val failures = previous.consecutiveFailures.coerceAtLeast(0) + 1
        writeState(
            backupDir,
            previous.copy(
                consecutiveFailures = failures,
                lastFailureAt = now,
                nextAttemptAt = now + failureBackoffMillis(failures),
            ),
        )
    }

    /**
     * 把多个数据库快照打包为 zip。
     */
    private fun zipSnapshots(snapshotFiles: List<Pair<String, File>>, target: File): Boolean {
        if (snapshotFiles.isEmpty()) return false
        return runCatching {
            FileOutputStream(target).use { fos ->
                ZipOutputStream(fos).use { zos ->
                    for ((name, file) in snapshotFiles) {
                        zos.putNextEntry(ZipEntry(name))
                        file.inputStream().use { it.copyTo(zos) }
                        zos.closeEntry()
                    }
                }
            }
            true
        }.getOrElse {
            Logger.e(TAG, "zipSnapshots: 打包失败: ${it.message}", it)
            target.delete()
            false
        }
    }

    private fun backupBlocksRestore(operation: String): Boolean {
        if (!io.zer0.common.ProcessWriteGate.restoring) return false
        Logger.w(TAG, "备份恢复进行中，跳过自动备份${operation}写入")
        return true
    }

    /**
     * 清理旧备份文件与日志,仅保留最近 [keepCount] 份。
     *
     * 文件按文件名时间戳降序保留(兼容旧版 .db 单文件备份);日志表同步调用 [AutoBackupLogDao.trim]。
     * 在 [AppDispatchers.io] 上执行。
     *
     * @param keepCount 保留份数,默认 [DEFAULT_KEEP_COUNT]
     */
    suspend fun trimOldBackups(keepCount: Int = DEFAULT_KEEP_COUNT) = autoBackupOperationMutex.withLock { trimSnapshots(keepCount) }

    private suspend fun trimSnapshots(keepCount: Int) = withContext(AppDispatchers.io) {
        val backupDir = ensureBackupDir()
        if (backupDir == null) {
            Logger.w(TAG, "trimOldBackups: 备份目录不可用")
            return@withContext
        }

        // 日期与时间都在固定宽度文件名中，按完整文件名排序才会先比较日期。
        val files = backupDir.listFiles { f ->
            f.isFile && f.name.startsWith(BACKUP_FILE_PREFIX) && f.extension in setOf("zip", "db")
        }?.sortedByDescending(File::getName) ?: emptyList()

        val toDelete = if (files.size > keepCount) files.drop(keepCount) else emptyList()
        var deleted = 0
        for (f in toDelete) {
            try {
                if (f.delete()) {
                    deleted++
                } else {
                    Logger.w(TAG, "trimOldBackups: 删除失败 ${f.absolutePath}")
                }
            } catch (e: Exception) {
                Logger.w(TAG, "trimOldBackups: 删除异常 ${f.absolutePath}", e)
            }
        }

        try {
            autoBackupLogDao.trim(keepCount)
        } catch (e: Exception) {
            Logger.w(TAG, "trimOldBackups: 清理日志表失败: ${e.message}", e)
        }

        Logger.i(TAG, "trimOldBackups: 保留 $keepCount 份,删除 $deleted 个旧备份文件")
    }

    /**
     * 获取(必要时创建)备份目录;无法获取或创建时返回 null。
     */
    private fun ensureBackupDir(): File? {
        val dbFile = context.getDatabasePath("muse.db")
        val parent = dbFile.parentFile ?: return null
        val backupDir = File(parent, BACKUP_DIR_NAME)
        if (!backupDir.exists() && !backupDir.mkdirs()) {
            Logger.w(TAG, "ensureBackupDir: 创建备份目录失败 ${backupDir.absolutePath}")
            return null
        }
        return backupDir
    }

    /**
     * 审计修复 (0.4): 用 VACUUM INTO 生成一致性备份快照。
     *
     * VACUUM INTO 会生成一个包含当前库全部已提交数据(含 WAL 中未 checkpoint 部分)的
     * 全新数据库文件,且不阻塞写入连接;替代"PASSIVE checkpoint + 复制主库"的旧方案
     * (后者在活跃写事务时丢帧、且从不复制 -wal/-shm,备份是旧状态)。
     *
     * @return true 表示备份成功
     */
    private fun vacuumInto(dbFile: File, target: File): Boolean {
        var conn: SQLiteDatabase? = null
        try {
            conn = SQLiteDatabase.openDatabase(
                dbFile.absolutePath,
                null,
                SQLiteDatabase.OPEN_READWRITE,
            )
            // VACUUM INTO 路径中的单引号需转义
            val escaped = target.absolutePath.replace("'", "''")
            conn.execSQL("VACUUM INTO '$escaped'")
            Logger.d(TAG, "vacuumInto: 一致性快照已生成 ${target.absolutePath} (${target.length()} bytes)")
            return true
        } catch (e: Exception) {
            Logger.e(TAG, "vacuumInto: 生成快照失败: ${e.message}", e)
            // VACUUM INTO 失败(旧设备/权限)时回退:先强制 checkpoint 再复制主库
            return runCatching {
                val database = checkNotNull(conn) { "database unavailable for checkpoint" }
                fun dataVersion(): Int = database.rawQuery("PRAGMA data_version", null).use { cursor ->
                    check(cursor.moveToFirst()) { "database version unavailable" }
                    cursor.getInt(0)
                }
                val before = dataVersion()
                database.rawQuery("PRAGMA wal_checkpoint(FULL)", null).use { cursor ->
                    check(cursor.moveToFirst() && cursor.getInt(0) == 0 && cursor.getLong(1) == cursor.getLong(2)) {
                        "database checkpoint incomplete"
                    }
                }
                dbFile.copyTo(target, overwrite = true)
                check(dataVersion() == before) { "database changed while copying" }
                true
            }.getOrElse {
                Logger.e(TAG, "vacuumInto: 回退复制也失败: ${it.message}", it)
                false
            }
        } finally {
            try {
                conn?.close()
            } catch (e: Exception) {
                Logger.w(TAG, "vacuumInto: 关闭连接失败: ${e.message}", e)
            }
        }
    }

    /**
     * 写入一条备份结果日志。写日志本身失败时仅记录错误,不影响主流程。
     *
     * @param success 是否成功
     * @param path 备份文件绝对路径
     * @param size 备份文件大小(字节)
     * @param now 时间戳
     * @param error 失败时的错误信息(成功时传空串)
     * @param messageCount 备份时消息总数
     */
    private suspend fun logResult(success: Boolean, path: String, size: Long, now: Long, error: String, messageCount: Long = 0L) {
        try {
            autoBackupLogDao.insert(
                AutoBackupLogEntity(
                    backupPath = path,
                    fileSizeBytes = size,
                    status = if (success) "success" else "failed",
                    errorMessage = error,
                    messageCount = messageCount,
                    createdAt = now,
                ),
            )
        } catch (e: Exception) {
            Logger.e(TAG, "logResult: 写入备份日志失败", e)
        }
    }
}

/** 自动快照去重与失败退避状态；只保存指纹、路径与时间，不含用户正文或凭据。 */
@Serializable
internal data class AutoBackupState(
    val lastSuccessFingerprint: String = "",
    val lastSuccessPath: String = "",
    val lastSuccessSize: Long = 0L,
    val archiveDigest: String = "",
    val consecutiveFailures: Int = 0,
    val lastFailureAt: Long = 0L,
    val nextAttemptAt: Long = 0L,
)
