package io.zer0.muse.knowledge.ingest

import android.content.Context
import androidx.core.net.toUri
import io.zer0.muse.data.knowledge.KnowledgeDocEntity
import io.zer0.muse.doc.DocumentParser
import io.zer0.muse.doc.OcrManager
import io.zer0.muse.rag.KnowledgeSourceUnavailable
import io.zer0.muse.rag.RagConfig
import io.zer0.muse.ui.knowledge.KnowledgeParsedArtifact
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import java.io.Reader
import java.util.Locale

internal class KnowledgeOriginalDocumentSource(
    private val context: Context,
    parser: DocumentParser,
    private val ocr: OcrManager,
) {
    private val adapter = DocumentParserAdapter(parser)

    fun read(doc: KnowledgeDocEntity, config: RagConfig): Flow<String>? {
        val uri = doc.filePath.toUri()
        if (uri.scheme != "content" && uri.scheme != "file") return null
        return flow {
            when (val type = doc.fileType.lowercase(Locale.ROOT)) {
                "pdf", "docx", "epub", "pptx", "xlsx" -> {
                    val parsed = adapter.parseToOutcome(
                        uri = uri,
                        context = context,
                        fileName = "${doc.title}.$type",
                        parserType = config.documentParserType,
                        cloudEndpoint = config.cloudParserEndpoint,
                        mineruEndpoint = config.mineruEndpoint,
                        mineruToken = config.mineruToken,
                    )
                    when (parsed.coverage) {
                        ParseCoverage.FAILED, ParseCoverage.NO_TEXT -> throw KnowledgeSourceUnavailable()
                        ParseCoverage.PARTIAL, ParseCoverage.COMPLETE -> emit(KnowledgeParsedArtifact.joinedText(parsed.blocks))
                    }
                }
                "ocr" -> emit(ocr.recognize(uri, context))
                else -> {
                    val input = context.contentResolver.openInputStream(uri) ?: throw KnowledgeSourceUnavailable()
                    input.bufferedReader(Charsets.UTF_8).use { it.collectKnowledgeText { text -> emit(text) } }
                }
            }
        }.flowOn(Dispatchers.IO)
    }
}

internal suspend fun Reader.collectKnowledgeText(consume: suspend (String) -> Unit) {
    val buffer = CharArray(64 * 1024)
    var carry = 0
    while (true) {
        val count = read(buffer, carry, buffer.size - carry)
        if (count < 0) break
        if (count == 0) continue
        val length = carry + count
        // Keep surrogate pairs together so hashes are independent of reader buffer boundaries.
        carry = if (buffer[length - 1].isHighSurrogate()) 1 else 0
        if (length > carry) consume(String(buffer, 0, length - carry))
        if (carry != 0) buffer[0] = buffer[length - 1]
    }
    if (carry != 0) consume(String(buffer, 0, carry))
}
