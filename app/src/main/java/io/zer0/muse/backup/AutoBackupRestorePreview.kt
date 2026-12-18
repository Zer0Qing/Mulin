package io.zer0.muse.backup

import io.zer0.muse.data.stats.AutoBackupHelper
import io.zer0.muse.data.stats.AutoBackupLogEntity
import java.io.File
import java.util.zip.ZipFile

internal val autoBackupSnapshotEntryNames = setOf(
    AutoBackupHelper.ENTITY_MUSE_DB,
    AutoBackupHelper.ENTITY_MEMORY_DB,
    AutoBackupHelper.ENTITY_FACTS_DB,
    AutoBackupHelper.ENTITY_SETTINGS,
    AutoBackupHelper.ENTITY_FORMAT,
)

internal class AutoBackupRestorePreview(
    val file: File,
    private val fileSize: Long,
    private val modifiedAt: Long,
    val includesSummaries: Boolean,
    val includesFacts: Boolean,
    val includesSettings: Boolean,
) {
    fun checkStillAvailable() {
        check(file.isFile && file.length() == fileSize && file.lastModified() == modifiedAt) {
            "The selected snapshot changed after preview"
        }
    }
}

internal fun inspectAutoBackup(file: File): AutoBackupRestorePreview {
    require(file.isFile) { "The selected snapshot is missing" }
    val fileSize = file.length()
    val modifiedAt = file.lastModified()
    val names = if (file.extension.equals("db", ignoreCase = true)) {
        setOf(AutoBackupHelper.ENTITY_MUSE_DB)
    } else {
        inspectAutoBackupEntries(file)
    }
    return AutoBackupRestorePreview(
        file = file,
        fileSize = fileSize,
        modifiedAt = modifiedAt,
        includesSummaries = AutoBackupHelper.ENTITY_MEMORY_DB in names,
        includesFacts = AutoBackupHelper.ENTITY_FACTS_DB in names,
        includesSettings = AutoBackupHelper.ENTITY_SETTINGS in names,
    ).also { it.checkStillAvailable() }
}

private fun inspectAutoBackupEntries(file: File): Set<String> = ZipFile(file).use { zip ->
    val names = mutableSetOf<String>()
    zip.entries().asSequence().filterNot { it.isDirectory }.forEach { entry ->
        val name = entry.name.substringAfterLast('/')
        if (name !in autoBackupSnapshotEntryNames) return@forEach
        check(names.add(name)) { "The snapshot contains duplicate entries" }
        if (name == AutoBackupHelper.ENTITY_FORMAT) {
            val expected = AutoBackupHelper.FORMAT_COMPLETE.encodeToByteArray()
            check(
                zip.getInputStream(entry).use { input ->
                    expected.all { byte -> input.read() == (byte.toInt() and 0xFF) } && input.read() == -1
                },
            ) { "Unsupported snapshot format" }
        }
    }
    check(AutoBackupHelper.ENTITY_MUSE_DB in names) { "The snapshot is missing the main database" }
    check(AutoBackupHelper.ENTITY_FORMAT !in names || names.containsAll(autoBackupSnapshotEntryNames)) {
        "The snapshot is incomplete"
    }
    names
}

internal fun localSnapshotHistory(directory: File, logs: List<AutoBackupLogEntity>): List<AutoBackupLogEntity> {
    // 恢复旧库时库内日志也会倒退，发布目录才是仍可选择的快照集合。
    val local = logs.filter { it.backupPath != "cloud" }
    val snapshots = directory.listFiles().orEmpty().filter {
        it.isFile && it.name.startsWith("muse_backup_") && it.extension in setOf("zip", "db") &&
            !java.nio.file.Files.isSymbolicLink(it.toPath())
    }.mapNotNull { file ->
        runCatching { inspectAutoBackup(file) }.getOrNull() ?: return@mapNotNull null
        local.firstOrNull { it.status == "success" && it.backupPath == file.absolutePath }
            ?: AutoBackupLogEntity(
                backupPath = file.absolutePath, fileSizeBytes = file.length(), createdAt = file.lastModified(),
            )
    }
    return (snapshots + local.filter { it.status != "success" }).sortedByDescending { it.createdAt }
}

internal class SnapshotRolledBack(cause: Exception) : IllegalStateException("Snapshot rolled back", cause)
