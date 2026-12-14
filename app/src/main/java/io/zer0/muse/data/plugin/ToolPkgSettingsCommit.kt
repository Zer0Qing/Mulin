package io.zer0.muse.data.plugin

import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext

internal class ToolPkgSettingsCommit(
    private val request: Job,
    private val space: Pair<String, Long>? = null,
    private val live: () -> Unit = {},
    private val authorize: suspend (Boolean) -> Unit,
) : AbstractCoroutineContextElement(Key) {
    suspend fun check(checkedStore: Boolean = false) {
        checkNow()
        authorize(checkedStore)
        checkNow()
    }

    fun checkNow() {
        request.ensureActive()
        live()
    }

    suspend fun checkStore(spaceId: String, spaceEpoch: Long, enabled: Boolean) {
        requireSettings(enabled && space == (spaceId to spaceEpoch)) { "Settings authorization ended" }
        check(checkedStore = true)
    }

    companion object Key : CoroutineContext.Key<ToolPkgSettingsCommit>
}

internal suspend fun checkToolPkgSettingsCommit() {
    coroutineContext[ToolPkgSettingsCommit]?.check()
}
