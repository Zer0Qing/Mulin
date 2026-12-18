package io.zer0.muse.workspace

import io.zer0.common.Logger
import kotlinx.coroutines.CancellationException
import java.nio.file.AccessDeniedException

internal data class WorkspaceTextRead(val version: String, val bytes: ByteArray)

internal fun WorkspaceFileSnapshot.withContent(read: WorkspaceTextRead): WorkspaceFileSnapshot = copy(
    versionToken = read.version,
    contentSha256 = computeWorkspaceSha256Hex(read.bytes),
    sizeBytes = read.bytes.size.toLong(),
    exists = true,
)

internal class WorkspaceTextSaveStorage(
    private val target: WorkspaceFileSnapshot,
    private val read: () -> WorkspaceTextRead?,
    private val write: (bytes: ByteArray, replaceExisting: Boolean, beforePublish: () -> Unit) -> Long,
    private val checkPermission: () -> Unit,
) : WorkspaceConflictStorage {
    override fun readCurrent(resourceId: String, path: String): WorkspaceReadProbe {
        require(resourceId == target.resourceId && path == target.path)
        return try {
            checkPermission()
            val current = read()
            checkPermission()
            if (current == null) WorkspaceReadProbe.Missing(resourceId, path)
            else WorkspaceReadProbe.Present(target.withContent(current), current.bytes)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            if (isSavePermissionDenied(error)) WorkspaceReadProbe.PermissionRevoked("文件访问权限已失效")
            else {
                Logger.w("WorkspaceTextSave", "无法核对文件", error)
                WorkspaceReadProbe.Unknown("无法核对文件", error)
            }
        }
    }

    override fun writeBytes(resourceId: String, path: String, content: ByteArray): WorkspaceWriteProbe =
        WorkspaceWriteProbe.Refused("请先核对文件版本")

    override fun writeExpectedBytes(expected: WorkspaceFileSnapshot, content: ByteArray): WorkspaceWriteProbe {
        var publishing = false
        return try {
            val written = write(content, expected.exists) {
                val current = when (val probe = readCurrent(expected.resourceId, expected.path)) {
                    is WorkspaceReadProbe.Present -> probe.snapshot
                    is WorkspaceReadProbe.Missing -> target
                    is WorkspaceReadProbe.PermissionRevoked -> throw SecurityException(probe.reason)
                    is WorkspaceReadProbe.Unknown -> throw WorkspaceIoException(probe.reason, probe.cause)
                }
                if (!expected.matchesExpectedState(current)) throw BeforePublishConflict(current)
                publishing = true
            }
            WorkspaceWriteProbe.Written("", written)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            val causes = generateSequence<Throwable>(error) { it.cause }
            val conflict = causes.filterIsInstance<BeforePublishConflict>().firstOrNull()
            val refused = causes.filterIsInstance<WorkspaceSaveRefused>().firstOrNull()
            when {
                conflict != null -> WorkspaceWriteProbe.Conflict(conflict.actual)
                refused != null -> WorkspaceWriteProbe.Refused(refused.message.orEmpty(), refused.canSaveCopy)
                !publishing && isSavePermissionDenied(error) -> WorkspaceWriteProbe.PermissionRevoked("文件访问权限已失效")
                else -> {
                    Logger.w("WorkspaceTextSave", "无法确认保存结果", error)
                    WorkspaceWriteProbe.Unknown("请核对当前文件", error)
                }
            }
        }
    }

    private class BeforePublishConflict(val actual: WorkspaceFileSnapshot) : WorkspaceIoException("文件已变化")
}

internal class WorkspaceSaveRefused(reason: String, val canSaveCopy: Boolean = false) : WorkspaceIoException(reason)

private fun isSavePermissionDenied(error: Throwable): Boolean =
    generateSequence(error) { it.cause }.any { it is SecurityException || it is AccessDeniedException }
