package io.zer0.muse.data

import io.zer0.ai.core.AcceptedModelRequest
import io.zer0.ai.core.AcceptedModelRequestObserver
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ReasoningControl
import io.zer0.ai.core.ReasoningLevel
import io.zer0.ai.core.reasoningControl
import io.zer0.common.AppJson
import io.zer0.common.Logger
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import java.util.concurrent.atomic.AtomicReference

@Serializable
enum class ReasoningSource { GLOBAL, CONVERSATION, ASSISTANT, DEFAULT }

@Serializable
data class ReasoningSelection(val requested: ReasoningLevel, val source: ReasoningSource)

data class ReasoningDecision(
    val selection: ReasoningSelection,
    val control: ReasoningControl?,
    val model: Model?,
) {
    val effective: ReasoningLevel? get() = control?.requestLevel(selection.requested)
}

internal object ThinkingPolicyResolver {
    fun select(preferences: ChatPreferences, conversationLevel: ReasoningLevel?, assistantDefault: String?): ReasoningSelection {
        val assistantLevel = ReasoningLevel.entries.firstOrNull { it.name.equals(assistantDefault, ignoreCase = true) }
        return when {
            preferences.forceReasoning -> ReasoningSelection(preferences.forceReasoningLevel, ReasoningSource.GLOBAL)
            conversationLevel != null -> ReasoningSelection(conversationLevel, ReasoningSource.CONVERSATION)
            assistantLevel != null -> ReasoningSelection(assistantLevel, ReasoningSource.ASSISTANT)
            else -> ReasoningSelection(ReasoningLevel.OFF, ReasoningSource.DEFAULT)
        }
    }

    fun selectAgent(
        preferences: ChatPreferences,
        assistantDefault: String?,
        conversationLevel: ReasoningLevel? = null,
    ): ReasoningSelection {
        val configured = select(preferences, conversationLevel, assistantDefault)
        return if (configured.source == ReasoningSource.DEFAULT) {
            configured.copy(requested = ReasoningLevel.AUTO)
        } else {
            configured
        }
    }

    fun resolve(selection: ReasoningSelection, model: Model?, provider: ProviderConfig?): ReasoningDecision {
        val control = if (model == null || provider == null) null else provider.reasoningControl(model)
        return ReasoningDecision(selection, control, model)
    }
}

@Serializable
data class ReplyReasoningReceipt(val selection: ReasoningSelection, val request: AcceptedModelRequest) {
    fun encode(): String = AppJson.encodeToString(serializer(), this)
}

internal fun decodeReplyReasoningReceipt(value: String): ReplyReasoningReceipt? = try {
    AppJson.decodeFromString(ReplyReasoningReceipt.serializer(), value)
} catch (error: SerializationException) {
    Logger.w("ReplyReasoningReceipt", "Could not read persisted model request metadata", error)
    null
}

internal class ModelRequestCapture {
    private val accepted = AtomicReference<AcceptedModelRequest?>()

    suspend fun <T> observe(block: suspend () -> T): T = withContext(AcceptedModelRequestObserver(accepted::set)) {
        block()
    }

    fun route(): AcceptedModelRequest? = accepted.get()

    fun receipt(selection: ReasoningSelection): ReplyReasoningReceipt? = route()?.let { ReplyReasoningReceipt(selection, it) }
}
