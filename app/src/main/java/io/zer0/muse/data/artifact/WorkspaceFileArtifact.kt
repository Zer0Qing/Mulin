package io.zer0.muse.data.artifact

import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.muse.workspace.WorkspaceMount
import io.zer0.muse.workspace.WorkspacePathParser
import kotlinx.serialization.Serializable

internal const val WORKSPACE_FILE_ARTIFACT_TYPE = "workspace_file"

@Serializable
internal data class WorkspaceFileArtifact(
    val path: String,
    val fileName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val pendingMove: WorkspaceArtifactMove? = null,
    val contentSha256: String? = null,
    /** 真实的本机生成步骤/调用 ID；没有时交付记录写 [WORKSPACE_DELIVERY_UNKNOWN_STEP]，不用文件扩展名代替。 */
    val generationStep: String? = null,
    /**
     * 正式交付时固定的不可变记录：摘要、大小、出处、生成步骤和可复核版本。
     *
     * 随引用一起写入已有的 content 字段（不改表结构）；移动、重命名只改 [path]，不改这里的交付出处。
     */
    val delivery: WorkspaceFileDelivery? =
        deliverySnapshot(path, fileName, mimeType, sizeBytes, contentSha256, generationStep),
) {
    fun encode(): String = AppJson.encodeToString(serializer(), this)

    val recoverySha256: String? get() = contentSha256 ?: pendingMove?.sha256

    fun afterMove(mountId: String, from: String, to: String, includesChildren: Boolean): WorkspaceFileArtifact? {
        val explicitMount = path.substringBefore(WorkspacePathParser.PREFIX_SEPARATOR, "").takeIf { WorkspaceMount.isValidId(it) }
        val parsed = WorkspacePathParser.parse(path, setOfNotNull(mountId, WorkspacePathParser.DEFAULT_MOUNT_ID, explicitMount))
        if ((parsed.mountId ?: WorkspacePathParser.DEFAULT_MOUNT_ID) != mountId) return null
        if (WorkspacePathParser.hasParentSegment(parsed.relative)) return null
        val next = when {
            parsed.relative == from -> to
            includesChildren && parsed.relative.startsWith("$from/") -> to + parsed.relative.removePrefix(from)
            else -> return null
        }
        val display = if (mountId == WorkspacePathParser.DEFAULT_MOUNT_ID) next else WorkspacePathParser.format(mountId, next)
        return copy(path = display, fileName = next.substringAfterLast('/'))
    }

    companion object {
        fun decode(encoded: String): WorkspaceFileArtifact? = runCatching { AppJson.decodeFromString(serializer(), encoded) }
            .onFailure { Logger.w("WorkspaceFileArtifact", "无法读取产物文件引用: ${it.javaClass.simpleName}") }
            .getOrNull()
    }
}

@Serializable
internal data class WorkspaceArtifactMove(
    val sourceRoot: String,
    val destinationRoot: String,
    val destinationPath: String,
    val mountIdentity: String,
    val sha256: String?,
)
