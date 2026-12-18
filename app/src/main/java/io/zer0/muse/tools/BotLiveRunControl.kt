package io.zer0.muse.tools

import kotlinx.coroutines.CancellationException

/** The native task host supplies this capability after binding the execution to an authorized run. */
public interface BotLiveRunControl {
    /** Returns the verified corrections for this request. The runner keeps them only in memory. */
    suspend fun beforeModel(): List<String>

    suspend fun afterModel()

    suspend fun beforeTool(name: String, callId: String, arguments: String)

    /** Owns final admission and recovery. For a private browser call, handle it directly. */
    suspend fun dispatch(name: String, callId: String, arguments: String, local: Boolean, invoke: suspend () -> String): String

    /** Only narrows an existing authorization. */
    suspend fun current(): Boolean
}

/** Carries a control reason code to the task host without turning a yield into a failed reply. */
public class BotLiveYield(val reason: String) : CancellationException(reason)
