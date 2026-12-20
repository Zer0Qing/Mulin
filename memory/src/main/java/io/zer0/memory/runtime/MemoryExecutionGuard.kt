package io.zer0.memory.runtime

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

private class MemoryExecutionGuard(val current: suspend () -> Boolean) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<MemoryExecutionGuard>
}

/** Compose live execution permission with the original turn's policy across dispatcher and Room hops. */
suspend fun <T> withMemoryExecutionGuard(mayExecute: suspend () -> Boolean, block: suspend () -> T): T {
    val outer = currentCoroutineContext()[MemoryExecutionGuard]
    val guard = MemoryExecutionGuard { outer?.current?.invoke() != false && mayExecute() }
    return withContext(guard) {
        checkMemoryExecution()
        val result = block()
        checkMemoryExecution()
        result
    }
}

internal suspend fun checkMemoryExecution() {
    val context = currentCoroutineContext()
    context.ensureActive()
    requireFact(context[MemoryExecutionGuard]?.current?.invoke() != false, "denied")
    context.ensureActive()
}
