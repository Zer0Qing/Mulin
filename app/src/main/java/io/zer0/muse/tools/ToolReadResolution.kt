package io.zer0.muse.tools

import java.io.File

internal sealed interface ToolReadResolution {
    data class Found(val file: File) : ToolReadResolution
    data object Invalid : ToolReadResolution
    data object Ambiguous : ToolReadResolution
    data object Missing : ToolReadResolution
}

/**
 * 显式回执仅绑定内置只读根。旧相对引用须唯一命中原根，过期时不能借同名文件补位。
 *
 * 不回退到 files/cache/下载目录：工作区只认传入的授权根，工具输出只认 filesDir 下的
 * 真实输出根。files/cache/downloads 仍保留在签名里，供旧调用方与审查探针沿用；
 * cache 与 downloads 不再参与解析。
 */
internal fun resolveToolRead(path: String, workspace: File, files: File, cache: File, downloads: File): ToolReadResolution {
    val workspaceRoot = workspace.canonicalFile
    val filesRoot = files.canonicalFile
    if (workspaceRoot == filesRoot || workspaceRoot == cache.canonicalFile || workspaceRoot == downloads.canonicalFile) {
        return ToolReadResolution.Invalid
    }
    val mounted = path.startsWith("$TOOL_OUTPUTS_DIR:/")
    val legacy = !mounted && path.startsWith("$TOOL_OUTPUTS_DIR/")
    val relative = if (mounted) path.removePrefix("$TOOL_OUTPUTS_DIR:/") else path
    if (!validToolReadRelative(relative)) return ToolReadResolution.Invalid

    val outputRoot = File(filesRoot, TOOL_OUTPUTS_DIR)
    val candidates = when {
        mounted -> listOf(File(outputRoot, relative))
        legacy -> listOf(File(workspaceRoot, relative), File(filesRoot, relative))
        else -> listOf(File(workspaceRoot, relative))
    }
    val matches = mutableSetOf<File>()
    for (candidate in candidates) {
        if (candidate.canonicalFile != candidate) return ToolReadResolution.Invalid
        if (candidate.isFile) matches.add(candidate)
    }
    val target = matches.singleOrNull()
    return when {
        matches.size > 1 -> ToolReadResolution.Ambiguous
        target == null || legacy && target != File(filesRoot, relative) -> ToolReadResolution.Missing
        else -> ToolReadResolution.Found(target)
    }
}

internal fun validToolReadRelative(relative: String): Boolean {
    if (relative.isEmpty()) return false
    if (relative.split('/').any { it.isBlank() || it == "." || it == ".." }) return false
    return relative.none { it == ':' || it == '\\' || it.isISOControl() }
}

private fun validOutputName(relative: String): Boolean {
    if (relative.isEmpty() || relative == "." || relative == "..") return false
    return relative.none { it == '/' || it == '\\' || it == ':' || it.isISOControl() }
}

/**
 * 技能文件工具（read_file/write_file/list_dir/delete_file/file_exists/file_download/
 * save_to_downloads）的路径解析。
 *
 * 相对路径落在当前主工作区；`tool_outputs:/文件` 与旧式 `tool_outputs/文件` 只落在
 * filesDir/tool_outputs 的真实输出根。应用私有记录、datastore、缓存与其他子目录不再
 * 作为沙盒根；同名工作区路径与旧输出引用冲突时拒绝，不静默换根。
 */
internal fun resolveToolSandboxPath(path: String, workspace: File, files: File): File? {
    val outputs = path == TOOL_OUTPUTS_DIR || path == "$TOOL_OUTPUTS_DIR/" || path == "$TOOL_OUTPUTS_DIR:/" ||
        path.startsWith("$TOOL_OUTPUTS_DIR:/") || path.startsWith("$TOOL_OUTPUTS_DIR/")
    return if (outputs) resolveOutputSandboxPath(path, workspace, files) else resolveWorkspaceSandboxPath(path, workspace)
}

private fun resolveOutputSandboxPath(path: String, workspace: File, files: File): File? {
    val outputRoot = File(files.canonicalFile, TOOL_OUTPUTS_DIR)
    if (path == TOOL_OUTPUTS_DIR || path == "$TOOL_OUTPUTS_DIR/" || path == "$TOOL_OUTPUTS_DIR:/") {
        return outputRoot.takeIf { it.canonicalFile == it }
    }
    val mounted = path.startsWith("$TOOL_OUTPUTS_DIR:/")
    val relative = if (mounted) path.removePrefix("$TOOL_OUTPUTS_DIR:/") else path.removePrefix("$TOOL_OUTPUTS_DIR/")
    val shadow = if (mounted) null else File(workspace.canonicalFile, path)
    val noShadow = mounted || shadow?.let { !it.exists() && it.canonicalFile == it } == true
    val candidate = File(outputRoot, relative)
    return candidate.takeIf { noShadow && validOutputName(relative) && it.canonicalFile == it }
}

private fun resolveWorkspaceSandboxPath(path: String, workspace: File): File? {
    val workspaceRoot = workspace.canonicalFile
    val relative = path.trimEnd('/')
    val candidate = when {
        path.isEmpty() -> workspaceRoot
        path.startsWith("/") || path.startsWith("\\") || !validToolReadRelative(relative) -> return null
        else -> File(workspaceRoot, relative)
    }
    val inside = candidate == workspaceRoot || candidate.canonicalPath.startsWith(workspaceRoot.path + File.separator)
    return candidate.takeIf { it.canonicalFile == it && inside }
}
