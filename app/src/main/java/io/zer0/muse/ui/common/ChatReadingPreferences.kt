package io.zer0.muse.ui.common

import io.zer0.muse.data.ChatPreferences

internal fun ChatPreferences.forReading(): ChatPreferences {
    val visibility = resolveReadingDensity(
        preset = ReadingDensityPreset.fromShowProcess(showProcess),
        granular = GranularMessageDisplayPreferences(
            showModelName = showModelName,
            showThinkingProcess = showReasoning,
            showToolProgress = showToolCallDetails,
            showTokenUsage = showTokenEstimate,
        ),
    )
    if (visibility.showProcessDetails) return this
    return copy(
        showReasoning = visibility.showThinkingSteps,
        showReflectionBlock = false,
        showToolCallDetails = visibility.showRoutineToolSteps,
        showModelName = visibility.showModelName,
        showReasoningReceipt = false,
        showTokenEstimate = visibility.showTokenUsage,
        agentShowThinking = false,
    )
}
