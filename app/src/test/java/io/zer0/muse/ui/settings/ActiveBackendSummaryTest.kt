package io.zer0.muse.ui.settings

import io.zer0.muse.rag.EmbeddingService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ActiveBackendSummaryTest {
    private val fallback = "所选的检索方式暂不可用，已改用本地知识库。"

    @Test
    fun describesTheResolvedBackendInUserLanguage() {
        assertNull(summary(null))
        assertEquals("本地知识库", summary(state("local-keyword"))?.primary)
        assertEquals("本地 ONNX", summary(state("local-onnx"))?.primary)
        assertEquals("云端 API", summary(state("cloud-registered-provider"))?.primary)
        assertNull(summary(state("local-keyword"))?.warning)
    }

    @Test
    fun localizedWarningExplainsFallbackWithoutExposingTheTechnicalError() {
        val active = state("local-keyword").copy(degraded = true, reason = "Missing cloud entitlement")
        assertEquals(ActiveBackendSummary("本地知识库", fallback), summary(active))
    }

    private fun summary(state: EmbeddingService.BackendState?) = resolveActiveBackendSummary(
        state,
        localName = "本地知识库",
        onnxName = "本地 ONNX",
        cloudName = "云端 API",
        degradedFallback = fallback,
    )

    private fun state(id: String) = EmbeddingService.BackendState(id, "Backend", "test-model", false)
}
