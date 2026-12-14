package io.zer0.muse.data.export

import io.zer0.muse.data.ShareTemplateConfig

internal enum class SessionShareField(private vararg val configurableFormats: ExportFormat) {
    TIMESTAMP(ExportFormat.MARKDOWN),
    MODEL(ExportFormat.MARKDOWN),
    TOKEN_COUNT(ExportFormat.MARKDOWN),
    MOOD(ExportFormat.MARKDOWN),
    REASONING(ExportFormat.MARKDOWN, ExportFormat.HTML),
    ;

    fun isConfigurable(format: ExportFormat, reasoningVisible: Boolean): Boolean =
        format in configurableFormats && (this != REASONING || reasoningVisible)

    fun isFixed(format: ExportFormat): Boolean =
        this == TIMESTAMP && (format == ExportFormat.HTML || format == ExportFormat.PDF)

    fun isIncluded(format: ExportFormat, template: ShareTemplateConfig, reasoningVisible: Boolean = false): Boolean =
        isFixed(format) || (isConfigurable(format, reasoningVisible) && isSelected(template))

    fun isSelected(template: ShareTemplateConfig): Boolean = when (this) {
        TIMESTAMP -> template.includeTimestamp
        MODEL -> template.includeModelName
        TOKEN_COUNT -> template.includeTokenCount
        MOOD -> template.includeMoodBlock
        REASONING -> template.includeReasoning
    }

    fun update(template: ShareTemplateConfig, selected: Boolean): ShareTemplateConfig = when (this) {
        TIMESTAMP -> template.copy(includeTimestamp = selected)
        MODEL -> template.copy(includeModelName = selected)
        TOKEN_COUNT -> template.copy(includeTokenCount = selected)
        MOOD -> template.copy(includeMoodBlock = selected)
        REASONING -> template.copy(includeReasoning = selected)
    }
}
