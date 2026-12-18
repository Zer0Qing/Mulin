package io.zer0.muse.ui.chat

data class ChatReplyDebugInfo(val modelName: String, val metrics: String) {
    internal fun format(modelLabel: String): String = "$modelLabel: $modelName | $metrics"
}
