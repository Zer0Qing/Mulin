package io.zer0.muse.data.plugin

/**
 * ToolPkg 声明 API 与实际宿主能力的对照结果。
 *
 * 只依据宿主已经实现并验证过的契约给出 true；元数据能解析不等于脚本能运行。
 * [declaredVersion] 保留用户原始声明（含空白），[normalizedVersion] 是按 major.minor.patch
 * 解析后的规范值，便于界面和投稿预检展示同一份判断。
 */
data class ToolPkgApiCompatibilityResult(
    val declaredVersion: String?,
    val normalizedVersion: String?,
    val supportedVersions: List<String>,
    val compatible: Boolean,
    val reason: String?,
) {
    val supportedText: String get() = supportedVersions.joinToString(", ")
}

/**
 * ToolPkg API 版本判定。
 *
 * 兼容语义与包格式保持一致：
 *  - 省略或空白声明按 legacy 1.0.0 处理；
 *  - 声明值允许首尾空白，按主.次.补丁三段解析；
 *  - 只有宿主确实实现过的版本才进入支持集合。Muse 当前只实现 1.0.0 的
 *    无宿主 JS 子包契约，因此 1.0.1、1.1.0、2.0.0 都必须给出明确原因而不是静默导入。
 */
internal object ToolPkgApiCompatibility {
    const val LEGACY_API_VERSION = "1.0.0"

    /** 宿主已实现并实跑过的 API 版本；新增版本必须先补对应运行时契约与回归。 */
    val supportedVersions: List<String> = listOf(LEGACY_API_VERSION)

    private val VERSION_PATTERN = Regex("""^(\d+)\.(\d+)\.(\d+)$""")

    fun evaluate(declared: String?): ToolPkgApiCompatibilityResult {
        val raw = declared
        if (raw == null || raw.isBlank()) {
            return compatible(raw, LEGACY_API_VERSION)
        }
        val trimmed = raw.trim()
        val match = VERSION_PATTERN.matchEntire(trimmed)
            ?: return incompatible(raw, "ToolPkg API 版本必须使用 主.次.补丁 三段数字格式：$trimmed")
        val parts = match.groupValues.drop(1).map { part ->
            part.toIntOrNull() ?: return incompatible(raw, "ToolPkg API 版本数字超出范围：$trimmed")
        }
        val normalized = parts.joinToString(".")
        return if (normalized in supportedVersions) {
            compatible(raw, normalized)
        } else {
            incompatible(
                raw,
                "当前宿主支持 ToolPkg API ${supportedVersions.joinToString(", ")}，该包声明 $normalized",
            )
        }
    }

    /** 供导入/预检路径使用的断言入口；失败消息可直接展示给用户。 */
    fun requireSupported(declared: String?): ToolPkgApiCompatibilityResult {
        val result = evaluate(declared)
        require(result.compatible) { result.reason ?: "ToolPkg API 版本不受支持" }
        return result
    }

    private fun compatible(declared: String?, normalized: String) = ToolPkgApiCompatibilityResult(
        declaredVersion = declared,
        normalizedVersion = normalized,
        supportedVersions = supportedVersions,
        compatible = true,
        reason = null,
    )

    private fun incompatible(declared: String?, reason: String) = ToolPkgApiCompatibilityResult(
        declaredVersion = declared,
        normalizedVersion = null,
        supportedVersions = supportedVersions,
        compatible = false,
        reason = reason,
    )
}
