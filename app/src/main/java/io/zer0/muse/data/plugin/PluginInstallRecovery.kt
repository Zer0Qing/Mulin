package io.zer0.muse.data.plugin

import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.muse.data.AtomicFileStore
import kotlinx.serialization.Serializable
import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID

internal class PluginInstallRecovery(private val plugins: File, private val journals: File) {
    @Serializable
    data class Identity(val version: String, val digest: String, val publisher: String, val fingerprint: String)

    @Serializable
    data class Update(
        val token: String,
        val previous: Identity,
        val next: Identity,
        val previousEnabledSkills: Map<String, Boolean>,
        val affectedSkillIds: Set<String>,
    )

    enum class Side { PREVIOUS, NEXT }

    fun newToken(): String = UUID.randomUUID().toString()

    fun staging(id: String, token: String): File = File(plugins, ".staging_${checkedId(id)}_${checkedToken(token)}")

    fun backup(id: String, token: String): File = File(plugins, ".backup_${checkedId(id)}_${checkedToken(token)}")

    fun pending(id: String): Boolean = id.matches(pluginIdPattern) && journal(id).existsIncludingLink()

    fun pendingIds(): List<String> = journals.listFiles().orEmpty().mapNotNull { file ->
        if (file.extension != "json") return@mapNotNull null
        file.nameWithoutExtension.takeIf(pluginIdPattern::matches)
    }

    fun begin(id: String, update: Update) {
        check(!pending(id))
        validate(update)
        check(!Files.isSymbolicLink(journals.toPath()))
        checkSafeRoot()
        AtomicFileStore.writeText(journal(id), AppJson.encodeToString(Update.serializer(), update))
    }

    fun read(id: String): Update {
        val file = journal(id)
        check(!Files.isSymbolicLink(journals.toPath()))
        check(Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS) && file.length() in 1..MAX_JOURNAL_BYTES.toLong())
        return AppJson.decodeFromString<Update>(file.readText()).also(::validate)
    }

    fun side(update: Update, registered: Identity): Side = when (registered) {
        update.previous -> Side.PREVIOUS
        update.next -> Side.NEXT
        else -> error("插件注册记录与挂起更新不匹配")
    }

    fun recoverActive(id: String, update: Update, side: Side, matches: (File, Identity) -> Boolean): File {
        checkSafeRoot()
        val active = File(plugins, checkedId(id))
        val backup = backup(id, update.token)
        val staging = staging(id, update.token)
        val hasBackup = backup.existsIncludingLink()
        val hasStaging = staging.existsIncludingLink()
        if (hasBackup) check(safeMatches(backup, update.previous, matches))
        if (hasStaging) check(safeMatches(staging, update.next, matches))
        when (side) {
            Side.NEXT -> check(hasBackup && safeMatches(active, update.next, matches))
            Side.PREVIOUS -> {
                if (safeMatches(active, update.previous, matches)) return active
                check(hasBackup)
                if (active.existsIncludingLink()) {
                    check(!hasStaging && safeMatches(active, update.next, matches))
                    check(active.renameTo(staging))
                }
                check(backup.renameTo(active))
                check(safeMatches(active, update.previous, matches))
            }
        }
        return active
    }

    fun finish(id: String, update: Update) {
        checkSafeRoot()
        check(journal(id).delete())
        for (directory in listOf(backup(id, update.token), staging(id, update.token))) {
            if (!directory.existsIncludingLink()) continue
            runCatching { deleteTemporaryTree(directory) }
                .onFailure { error -> Logger.w("PluginInstallRecovery", "无法清理本次更新的临时目录", error) }
        }
    }

    private fun deleteTemporaryTree(directory: File) {
        check(Files.isDirectory(directory.toPath(), LinkOption.NOFOLLOW_LINKS))
        Files.walkFileTree(
            directory.toPath(),
            object : SimpleFileVisitor<Path>() {
                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    Files.delete(file)
                    return FileVisitResult.CONTINUE
                }

                override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                    if (exc != null) throw exc
                    Files.delete(dir)
                    return FileVisitResult.CONTINUE
                }
            },
        )
    }

    private fun checkSafeRoot() {
        check(Files.isDirectory(plugins.toPath(), LinkOption.NOFOLLOW_LINKS))
    }

    private fun validate(update: Update) {
        checkedToken(update.token)
        check(update.previous.digest != update.next.digest)
        check(update.previous.digest.matches(digestPattern) && update.next.digest.matches(digestPattern))
        check(update.affectedSkillIds.containsAll(update.previousEnabledSkills.keys))
    }

    private fun safeMatches(file: File, identity: Identity, matches: (File, Identity) -> Boolean): Boolean =
        Files.isDirectory(file.toPath(), LinkOption.NOFOLLOW_LINKS) && matches(file, identity)

    private fun journal(id: String): File = File(journals, "${checkedId(id)}.json")
    private fun File.existsIncludingLink(): Boolean = Files.exists(toPath(), LinkOption.NOFOLLOW_LINKS)
    private fun checkedId(id: String): String = id.also { require(it.matches(pluginIdPattern)) }
    private fun checkedToken(token: String): String = token.also { require(it.matches(tokenPattern)) }

    private companion object {
        const val MAX_JOURNAL_BYTES = 1024 * 1024
        val pluginIdPattern = Regex("[a-z0-9][a-z0-9_-]*")
        val tokenPattern = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")
        val digestPattern = Regex("[0-9a-f]{64}")
    }
}
