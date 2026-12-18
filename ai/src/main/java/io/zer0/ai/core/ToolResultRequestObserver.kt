package io.zer0.ai.core

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** Captures the tool outputs surviving the provider request's context budget. */
class ToolResultRequestObserver(val observe: (List<UIMessage>) -> Unit) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ToolResultRequestObserver>
}
