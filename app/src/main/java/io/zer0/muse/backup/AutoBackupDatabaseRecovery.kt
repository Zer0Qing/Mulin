package io.zer0.muse.backup

import android.content.Context
import androidx.room.RoomDatabase
import androidx.room.withTransaction
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.muse.data.AtomicFileStore
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.Serializable
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID

internal val autoBackupOperationMutex = Mutex()

internal class AutoBackupDatabaseRecovery private constructor(
    private val savedFiles: Map<File, File?>,
    private val directory: File,
) {
    fun restore() {
        savedFiles.forEach { (target, saved) ->
            if (saved == null) {
                Files.deleteIfExists(target.toPath())
            } else {
                saved.copyTo(target, overwrite = true)
            }
        }
    }

    fun markCommitted() {
        AtomicFileStore.writeText(File(directory, COMMITTED), "committed")
    }

    companion object {
        fun capture(databases: List<File>, directory: File): AutoBackupDatabaseRecovery {
            check(directory.mkdirs()) { "无法创建恢复保护副本目录" }
            val files = databases.flatMap(::databaseFiles)
            return AutoBackupDatabaseRecovery(
                files.associateWith { current ->
                    // WAL 可能含尚未写进主库文件的已提交内容。
                    if (current.exists()) current.copyTo(File(directory, current.name)) else null
                },
                directory,
            )
        }

        fun captureDurable(databases: List<File>, directory: File, settingsFile: File): AutoBackupDatabaseRecovery {
            val recovery = capture(databases, directory)
            val targets = databases.flatMap(::databaseFiles) + settingsFile
            check(targets.map { it.name }.distinct().size == targets.size) { "恢复副本文件名重复" }
            if (settingsFile.exists()) settingsFile.copyTo(File(directory, settingsFile.name))
            val entries = targets.map { target ->
                val saved = File(directory, target.name)
                if (saved.isFile) {
                    FileOutputStream(saved, true).use { it.fd.sync() }
                    RecoveryEntry(target.name, sha256(saved))
                } else {
                    RecoveryEntry(target.name, null)
                }
            }
            AtomicFileStore.writeText(
                File(directory, READY),
                AppJson.encodeToString(RecoveryManifest.serializer(), RecoveryManifest(entries)),
            )
            return recovery
        }

        fun recoverPending(context: Context, scheduleCleanup: (() -> Unit) -> Unit = { it() }) {
            val entries = checkNotNull(context.filesDir.listFiles()) { "无法读取恢复点目录" }
            val directories = entries.filter { it.name.startsWith(PREFIX) && it.isDirectory }
            val retired = entries.filter { it.name.startsWith(CLEANUP_PREFIX) && it.isDirectory }.toMutableList()
            if (directories.isEmpty() && retired.isEmpty()) return
            val databaseNames = listOf("muse.db", "memory.db", "facts.db")
            val allowed by lazy {
                (
                    databaseNames.flatMap { databaseFiles(context.getDatabasePath(it)) } +
                        File(context.filesDir, "datastore/muse_settings.preferences_pb")
                    ).associateBy { it.name }
            }
            directories.forEach { directory ->
                val ready = File(directory, READY)
                if (!ready.isFile) {
                    retired.add(retire(directory))
                    return@forEach
                }
                val committed = File(directory, COMMITTED)
                if (committed.isFile) {
                    check(committed.readText() == "committed") { "恢复提交标记损坏" }
                    retired.add(retire(directory))
                    return@forEach
                }
                val manifest = AppJson.decodeFromString(RecoveryManifest.serializer(), ready.readText())
                check(manifest.entries.isNotEmpty() && manifest.entries.map { it.name }.distinct().size == manifest.entries.size)
                val entryNames = manifest.entries.map { it.name }.toSet()
                check("muse.db" in entryNames && "muse_settings.preferences_pb" in entryNames) { "恢复副本不完整" }
                databaseNames.filter { it in entryNames }.forEach { name ->
                    check(databaseFiles(allowed.getValue(name)).all { it.name in entryNames }) { "数据库恢复副本不完整" }
                }
                manifest.entries.forEach { entry ->
                    check(entry.name in allowed) { "恢复副本包含未知文件" }
                    if (entry.sha256 != null) {
                        val saved = File(directory, entry.name)
                        check(saved.isFile && sha256(saved) == entry.sha256) { "恢复副本损坏" }
                    }
                }
                // 本机库来自更高版本应用时不得用旧恢复副本覆盖，保留副本与当前库等待升级。
                manifest.entries.forEach { entry ->
                    if (entry.name in databaseNames) {
                        ensureLocalDatabaseSupported(allowed.getValue(entry.name))
                    }
                }
                manifest.entries.forEach { entry ->
                    val target = allowed.getValue(entry.name)
                    if (entry.sha256 == null) {
                        Files.deleteIfExists(target.toPath())
                    } else {
                        target.parentFile?.mkdirs()
                        // 大库减少小块读写，仍须在开放数据库前刷盘。
                        File(directory, entry.name).copyTo(target, overwrite = true, bufferSize = 256 * 1024)
                        FileOutputStream(target, true).use { it.fd.sync() }
                    }
                }
                retired.add(retire(directory))
            }
            // 仅清理本轮已原子移出恢复集合的目录，不能扫到稍后新建的保护副本。
            if (retired.isNotEmpty()) {
                scheduleCleanup {
                    retired.forEach { directory ->
                        if (!Files.isSymbolicLink(directory.toPath()) && !directory.deleteRecursively()) {
                            Logger.w("AutoBackupRecovery", "恢复副本清理未完成，稍后重试")
                        }
                    }
                }
            }
        }

        internal fun retire(directory: File): File {
            require(directory.name.startsWith(PREFIX)) { "不是恢复副本目录" }
            val retired = File(requireNotNull(directory.parentFile), "$CLEANUP_PREFIX${UUID.randomUUID()}")
            Files.move(directory.toPath(), retired.toPath(), StandardCopyOption.ATOMIC_MOVE)
            return retired
        }

        fun discard(directory: File) {
            if (!directory.exists()) return
            val retired = retire(directory)
            if (!retired.deleteRecursively()) Logger.w("AutoBackupRecovery", "恢复副本清理未完成，稍后重试")
        }

        fun hasUncommittedRecovery(filesDir: File): Boolean = recoveryDirectories(filesDir).any { directory ->
            val committed = File(directory, COMMITTED)
            File(directory, READY).isFile && (!committed.isFile || committed.readText() != "committed")
        }

        private fun recoveryDirectories(filesDir: File): List<File> = checkNotNull(filesDir.listFiles()) { "无法读取恢复点目录" }
            .filter { it.isDirectory && it.name.startsWith(PREFIX) }

        private fun sha256(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
        }

        private const val PREFIX = "auto_restore_recovery_"
        private const val CLEANUP_PREFIX = "auto_restore_cleanup_"
        private const val READY = "recovery.json"
        private const val COMMITTED = "committed"

        fun replace(snapshot: File, target: File) {
            snapshot.copyTo(target, overwrite = true)
            databaseFiles(target).drop(1).forEach { Files.deleteIfExists(it.toPath()) }
        }

        /** 当前应用可读取的本地数据库 schema 版本；高于它的数据库来自更新版本应用。 */
        internal fun supportedDatabaseVersions(): Map<String, Int> = mapOf(
            "muse.db" to io.zer0.muse.data.session.MuseDb.LATEST_SCHEMA_VERSION,
            "memory.db" to io.zer0.memory.summary.MEMORY_DB_VERSION,
            "facts.db" to io.zer0.memory.fact.FACT_DB_VERSION,
        )

        /**
         * 读取数据库实际 user_version：先读文件头，存在未 checkpoint 的 WAL 时再用只读连接确认。
         * 文件不存在、不是 SQLite 或无法读取时返回 null，由调用方按“未知”处理而不是阻断。
         * 只读打开不会修改或删除任何文件。
         */
        internal fun readDatabaseVersion(file: File): Int? {
            if (!file.isFile) return null
            val headerVersion = BackupService.readSnapshotUserVersion(file) ?: return null
            val wal = File("${file.path}-wal")
            if (!wal.isFile || wal.length() == 0L) return headerVersion
            return runCatching {
                android.database.sqlite.SQLiteDatabase.openDatabase(
                    file.absolutePath,
                    null,
                    android.database.sqlite.SQLiteDatabase.OPEN_READONLY,
                    android.database.DatabaseErrorHandler {
                        Logger.w("AutoBackupRecovery", "数据库版本检查失败，保留原文件")
                    },
                ).use { it.version }
            }.onFailure { error ->
                Logger.w("AutoBackupRecovery", "Could not verify WAL version: " + error.javaClass.simpleName)
            }.getOrNull()
        }

        /** 本地数据库版本高于当前应用时抛出专用异常，避免降级或恢复覆盖更高版本的数据。 */
        internal fun ensureLocalDatabaseSupported(file: File) {
            val supported = supportedDatabaseVersions()[file.name] ?: return
            val version = readDatabaseVersion(file) ?: run {
                val wal = File(file.path + "-wal")
                check(!file.isFile || !wal.isFile || wal.length() == 0L) { "Cannot verify database version with pending WAL" }
                return
            }
            if (version > supported) {
                throw BackupService.LocalDatabaseVersionTooNewException(file.name, version, supported)
            }
        }

        /**
         * 启动快照安全检查：在 Room 打开任何数据库前探测本地库版本。
         * 拒绝降级打开与无法验证的非空 WAL，不覆盖原文件。
         */
        fun verifyStartupDatabaseVersions(context: Context) {
            supportedDatabaseVersions().keys.forEach { name ->
                val file = context.getDatabasePath(name) ?: return@forEach
                ensureLocalDatabaseSupported(file)
            }
        }

        private fun databaseFiles(database: File): List<File> =
            listOf(database, File(database.path + "-wal"), File(database.path + "-shm"), File(database.path + "-journal"))
    }
}

@Serializable
private data class RecoveryEntry(val name: String, val sha256: String?)

@Serializable
private data class RecoveryManifest(val entries: List<RecoveryEntry>)

internal suspend fun reopenSnapshotDatabase(database: RoomDatabase) {
    io.zer0.memory.db.SnapshotOpenHelperFactory.reopen(database.openHelper)
    database.openHelper.writableDatabase
    // 底层替换没有触发行级更新。事务先让 Room 重新安装活跃订阅的触发器，再通知这些订阅重新查询。
    database.withTransaction {
        val connection = database.openHelper.writableDatabase
        val tracksChanges = connection.query(
            "SELECT 1 FROM sqlite_temp_master WHERE name = 'room_table_modification_log' " +
                "UNION ALL SELECT 1 FROM sqlite_master WHERE name = 'room_table_modification_log'",
        ).use { it.moveToFirst() }
        if (tracksChanges) connection.execSQL("UPDATE room_table_modification_log SET invalidated = 1")
    }
    database.invalidationTracker.refreshAsync()
}
