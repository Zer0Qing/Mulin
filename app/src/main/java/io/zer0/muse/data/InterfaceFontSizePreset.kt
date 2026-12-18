package io.zer0.muse.data

internal enum class InterfaceFontSizePreset(val storedValue: String, val factor: Float) {
    SMALL("small", 0.85f),
    MEDIUM("medium", 1f),
    LARGE("large", 1.15f),
    EXTRA_LARGE("xlarge", 1.3f),
    ;

    companion object {
        const val MIN_NUMERIC_FACTOR = 0.8f
        const val MAX_NUMERIC_FACTOR = 1.6f

        fun factorFor(value: String): Float? = entries.find { it.storedValue == value }?.factor
            ?: value.toFloatOrNull()?.takeIf { it in MIN_NUMERIC_FACTOR..MAX_NUMERIC_FACTOR }
    }
}
