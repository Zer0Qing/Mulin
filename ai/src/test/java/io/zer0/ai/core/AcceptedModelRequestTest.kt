package io.zer0.ai.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class AcceptedModelRequestTest {
    private val provider = ProviderConfig("fixture", "Fixture")
    private val model = Model("fixture-model", "Fixture", provider.id, abilities = setOf(ModelAbility.REASONING))

    @Test
    fun observesOnlyActualReasoningValuesAndWireModel() {
        var observed: AcceptedModelRequest? = null
        val request = ChatRequest(
            messages = emptyList(),
            model = model,
            reasoningLevel = ReasoningLevel.XHIGH,
            acceptedRequestObserver = AcceptedModelRequestObserver { observed = it },
        )
        request.reportAcceptedModelRequest(
            provider,
            ProviderType.OPENAI,
            """{"model":"wire-model","reasoning_effort":"low","unknown":"ignore","messages":[{"content":"not metadata"}]}""",
        )
        assertNotNull(observed)
        assertEquals("wire-model", observed?.modelId)
        assertEquals(mapOf("reasoning_effort" to "low"), observed?.reasoningParameters)
    }

    @Test
    fun protocolValueFollowsActualRetryBodyAndKeepsOmissionDistinctFromOff() {
        val recorded = mutableListOf<AcceptedModelRequest>()
        val request = ChatRequest(emptyList(), model, acceptedRequestObserver = AcceptedModelRequestObserver { recorded.add(it) })
        request.reportAcceptedModelRequest(
            provider,
            ProviderType.GEMINI,
            """{"generationConfig":{"thinkingConfig":{"thinkingLevel":"high"}}}""",
        )
        request.reportAcceptedModelRequest(provider, ProviderType.OPENAI_RESPONSES, """{"model":"wire-model"}""")
        assertEquals(mapOf("thinkingConfig.thinkingLevel" to "high"), recorded[0].reasoningParameters)
        assertEquals(emptyMap<String, String>(), recorded[1].reasoningParameters)
    }
}
