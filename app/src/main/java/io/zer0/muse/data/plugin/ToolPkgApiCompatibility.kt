package io.zer0.muse.data.plugin

/** The declared API is kept separate from the package's release version. */
data class ToolPkgApiCompatibilityResult(
    val declaredVersion: String?,
    val normalizedVersion: String,
)

class ToolPkgImportException internal constructor(
    val problem: Problem,
    val detail: String,
    message: String,
) : IllegalArgumentException(message) {
    enum class Problem {
        INVALID_VERSION,
        UNSUPPORTED_VERSION,
        FLOATING_WINDOWS,
        HOST_FEATURE,
        MAIN_ENTRY_UNAVAILABLE,
        SUBPACKAGE_ENTRY_UNAVAILABLE,
        EXPORT_DECLARATION_UNAVAILABLE,
        INVALID_PACKAGE,
    }
}

internal object ToolPkgApiCompatibility {
    const val LEGACY_API_VERSION = "1.0.0"
    const val STANDALONE_API_VERSION = "1.1.0"

    const val CHAT_API_VERSION = "1.0.1"
    const val CONTEXT_API_VERSION = "1.2.0"

    // A package release and the minimum version of an individual method are separate checks.
    val versions = listOf(LEGACY_API_VERSION, CHAT_API_VERSION, STANDALONE_API_VERSION, CONTEXT_API_VERSION)
    private val versionPattern = Regex("""^[0-9]+\.[0-9]+\.[0-9]+$""")

    fun requireStandaloneDeclaration(declared: String?): ToolPkgApiCompatibilityResult {
        val trimmed = declared?.trim().orEmpty().ifEmpty { LEGACY_API_VERSION }
        if (!versionPattern.matches(trimmed)) throw invalidVersion(trimmed)
        val normalized = trimmed.split('.').joinToString(".") { part ->
            (part.toIntOrNull() ?: throw invalidVersion(trimmed)).toString()
        }
        if (normalized !in versions) {
            throw ToolPkgImportException(
                ToolPkgImportException.Problem.UNSUPPORTED_VERSION,
                normalized,
                "ToolPkg API $normalized 不在支持范围内（${versions.joinToString()}）",
            )
        }
        return ToolPkgApiCompatibilityResult(declared, normalized)
    }

    fun invalidVersion(version: String): ToolPkgImportException {
        val detail = version.take(80).filterNot { it.isISOControl() }
        return ToolPkgImportException(
            ToolPkgImportException.Problem.INVALID_VERSION,
            detail,
            "ToolPkg API 版本无效：$detail",
        )
    }
}
