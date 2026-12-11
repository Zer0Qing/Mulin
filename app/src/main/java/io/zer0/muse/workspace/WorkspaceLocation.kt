package io.zer0.muse.workspace

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.common.Result
import io.zer0.common.resultOf
import io.zer0.muse.data.AtomicFileStore
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.util.UUID
import java.util.WeakHashMap
import kotlinx.serialization.Serializable

/** A process keeps one workspace root so existing tools and new sessions use the same files. */
object WorkspaceLocation {
    private const val TAG = "WorkspaceLocation"
    const val INTERNAL_DIR_NAME = "workspace"
    const val DOWNLOAD_DIR_NAME = "Muse"
    private const val PREFS = "workspace_location"
    private const val KEY_PREFER_DOWNLOADS = "prefer_downloads"
    private val roots = WeakHashMap<Context, File>()
    private val pending = WeakHashMap<Context, Migration.Moved>()
    private val migrationLock = Any()

    fun internalRoot(context: Context): File = File(context.applicationContext.filesDir, INTERNAL_DIR_NAME)

    fun downloadsRoot(): File = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), DOWNLOAD_DIR_NAME)

    fun hasBroadStorageAccess(context: Context): Boolean = resultOf {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            context.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
        }
    }.onError { _, error -> Logger.w(TAG, "无法核对下载目录的访问权限", error) }.getOrNull() == true

    fun prefersDownloads(context: Context): Boolean = readSelection(context).downloads

    fun resolve(context: Context): File = synchronized(roots) {
        roots.getOrPut(context.applicationContext) {
            val selection = readSelection(context)
            val internal = internalRoot(context)
            val downloads = downloadsRoot()
            when {
                selection.downloads && hasBroadStorageAccess(context) &&
                    hasPreparedEntries(downloads, selection) && downloads.canWriteInto() -> downloads
                !selection.downloads && !hasPreparedEntries(internal, selection) &&
                    hasBroadStorageAccess(context) && downloads.isDirectory -> downloads
                else -> internal.ensureDir()
            }
        }
    }

    fun pendingChange(context: Context): Migration.Moved? = synchronized(roots) {
        pending[context.applicationContext]
    }

    internal fun setPrefersDownloads(context: Context, prefer: Boolean) {
        saveSelection(context, Selection(downloads = prefer))
    }

    sealed interface Migration {
        data class AlreadyThere(val path: String) : Migration
        data class Moved(val from: String, val to: String, val files: Int) : Migration
        data class Failed(val reason: String) : Migration
    }

    fun migrateToDownloads(context: Context): Migration = migrate(context, toDownloads = true)

    fun migrateBackInternal(context: Context): Migration = migrate(context, toDownloads = false)

    private fun migrate(context: Context, toDownloads: Boolean): Migration = synchronized(migrationLock) {
        pendingChange(context)?.let { return@synchronized it }
        if (!hasBroadStorageAccess(context)) {
            return@synchronized Migration.Failed("请先在系统设置中允许「所有文件访问」")
        }
        val result = resultOf {
            recoverPendingTransfer(context)
            val previous = storedSelection(context)
            val internal = internalRoot(context)
            val downloads = downloadsRoot()
            val source = if (toDownloads) internal else downloads
            val target = if (toDownloads) downloads else internal
            if (resolve(context) == target && previous.downloads == toDownloads) {
                return@synchronized Migration.AlreadyThere(target.absolutePath)
            }
            if (previous.archiveId != null) {
                finishPendingArchive(context)
                if (readSelection(context).archiveId != null) {
                    return@synchronized Migration.Failed("旧位置的文件仍在等待归档，请重新打开应用后重试")
                }
            }
            if (!target.canWriteInto()) throw WorkspaceIoException("目标目录不可写：${target.absolutePath}")
            if (!source.isDirectory) throw WorkspaceIoException("无法读取原工作区：${source.absolutePath}")
            val id = UUID.randomUUID().toString()
            val count = transferWorkspaceLocation(source.toPath(), target.toPath(), toDownloads, id, transferJournal(context)) { entries ->
                saveSelection(context, Selection(toDownloads, id, entries))
            }
            Migration.Moved(source.absolutePath, target.absolutePath, count).also { move ->
                synchronized(roots) { pending[context.applicationContext] = move }
            }
        }.onError { _, error -> Logger.w(TAG, "无法迁移工作区", error) }
        when (result) {
            is Result.Success -> result.data
            is Result.Error -> Migration.Failed(
                (result.throwable as? WorkspaceIoException)?.message ?: "请检查目录和可用空间，然后重试",
            )
        }
    }

    internal fun recoverLocationChanges(context: Context) = synchronized(migrationLock) {
        resultOf {
            recoverPendingTransfer(context)
            finishPendingArchive(context)
        }.onError { _, error -> Logger.w(TAG, "上次工作区迁移仍待恢复", error) }
        Unit
    }

    private fun recoverPendingTransfer(context: Context) {
        val journal = transferJournal(context)
        val record = journal.read() ?: return
        val target = if (record.toDownloads) downloadsRoot() else internalRoot(context)
        val selection = storedSelection(context)
        val committed = selection.archiveId == record.id && selection.downloads == record.toDownloads
        if (!hasBroadStorageAccess(context)) throw WorkspaceIoException("请恢复下载目录的访问权限，再继续迁移")
        if (!committed && resolve(context) == target) {
            throw WorkspaceIoException("请重新打开应用，完成上次工作区迁移的恢复")
        }
        journal.recover(target.toPath(), committed)
    }

    /** Keep the previous files intact until the next process selects the prepared root. */
    private fun finishPendingArchive(context: Context) = synchronized(migrationLock) {
        val selection = readSelection(context)
        val id = selection.archiveId ?: return@synchronized
        val internal = internalRoot(context)
        val downloads = downloadsRoot()
        val target = if (selection.downloads) downloads else internal
        if (pendingChange(context) != null || resolve(context) != target || !hasPreparedEntries(target, selection)) {
            return@synchronized
        }
        val source = if (selection.downloads) internal else downloads
        resultOf {
            val sourceRoot = workspaceLocationRoot(source.toPath())
            check(UUID.fromString(id).toString() == id)
            val entries = workspaceLocationEntries(sourceRoot, keepSkills = selection.downloads)
            if (entries.isNotEmpty()) {
                val archive = sourceRoot.resolveSibling("Muse-workspace-backup-$id")
                if (Files.notExists(archive, NOFOLLOW_LINKS)) Files.createDirectory(archive)
                check(archive.toRealPath() == archive)
                for (entry in entries) {
                    val name = entry.fileName
                    val destination = archive.resolve(name)
                    val available = if (Files.exists(destination, NOFOLLOW_LINKS)) {
                        archive.resolve("${UUID.randomUUID()}-$name")
                    } else {
                        destination
                    }
                    Files.move(entry, available)
                }
            }
            saveSelection(context, selection.copy(archiveId = null, preparedEntries = emptyList()))
        }.onError { _, error -> Logger.w(TAG, "旧工作区仍待归档", error) }
        Unit
    }

    fun requestBroadStorageAccessIntent(context: Context): Intent? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
            data = Uri.parse("package:${context.packageName}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    private fun selectionFile(context: Context): File = File(context.applicationContext.noBackupFilesDir, "workspace-location.json")

    internal fun transferJournal(context: Context): WorkspaceLocationTransferJournal =
        WorkspaceLocationTransferJournal(File(context.applicationContext.noBackupFilesDir, "workspace-location-transfer.json"))

    private fun readSelection(context: Context): Selection = resultOf { storedSelection(context) }
        .onError { _, error -> Logger.w(TAG, "无法读取工作区位置", error) }.getOrNull() ?: Selection(downloads = false)

    private fun storedSelection(context: Context): Selection {
        val file = selectionFile(context)
        return if (file.exists()) {
            AppJson.decodeFromString(Selection.serializer(), file.readText())
        } else {
            val legacy = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            Selection(downloads = legacy.getBoolean(KEY_PREFER_DOWNLOADS, false))
        }
    }

    private fun saveSelection(context: Context, selection: Selection) {
        AtomicFileStore.writeText(selectionFile(context), AppJson.encodeToString(Selection.serializer(), selection))
    }

    private fun hasPreparedEntries(root: File, selection: Selection): Boolean {
        if (selection.archiveId == null) return true
        val directory = root.toPath()
        return resultOf {
            Files.isDirectory(directory, NOFOLLOW_LINKS) && selection.preparedEntries.all { name ->
                val child = directory.resolve(name)
                child.parent == directory && child.fileName.toString() == name && name != "." && name != ".." &&
                    Files.exists(child, NOFOLLOW_LINKS) && !Files.isSymbolicLink(child)
            }
        }.onError { _, error -> Logger.w(TAG, "无法核对准备好的工作区文件", error) }.getOrNull() == true
    }

    private fun File.ensureDir(): File = apply {
        if (!isDirectory && !mkdirs() && !isDirectory) Logger.w(TAG, "无法创建工作区目录")
    }

    private fun File.canWriteInto(): Boolean = resultOf {
        if (!isDirectory && !mkdirs() && !isDirectory) return false
        val dir = workspaceLocationRoot(toPath())
        val probe = Files.createTempFile(dir, ".muse-write-", ".probe")
        Files.delete(probe)
        true
    }.onError { _, error -> Logger.w(TAG, "无法在工作区创建临时文件", error) }.getOrNull() == true

    @Serializable
    private data class Selection(
        val downloads: Boolean,
        val archiveId: String? = null,
        val preparedEntries: List<String> = emptyList(),
    )
}
