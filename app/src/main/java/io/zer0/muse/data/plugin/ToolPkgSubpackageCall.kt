package io.zer0.muse.data.plugin

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

internal class ToolPkgSubpackageCall(val revalidate: suspend () -> Unit) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ToolPkgSubpackageCall>
}
