package io.zer0.muse.ui.markdown

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow

internal data class StreamingMarkdownBlocks(val text: String, val blocks: List<MarkdownBlock>)

internal suspend fun collectStreamingMarkdown(
    chunks: Flow<String>,
    latest: () -> String,
    parse: suspend (String) -> List<MarkdownBlock>,
    publish: (StreamingMarkdownBlocks) -> Unit,
) {
    chunks.collect { chunk ->
        val blocks = parse(chunk)
        currentCoroutineContext().ensureActive()
        if (latest().startsWith(chunk)) publish(StreamingMarkdownBlocks(chunk, blocks))
    }
}
