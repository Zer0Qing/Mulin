package io.zer0.muse.tools

import android.content.Context
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.session.SessionDao
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.koin.core.context.GlobalContext

/** 页面和历史栈归会话所有。站点存储仍遵循系统的进程级策略。 */
class BrowserManagerRegistry(private val context: Context) {
    private val managers = mutableMapOf<String, BrowserManager>()
    private val _activeSessionIds = MutableStateFlow<Set<String>>(emptySet())
    val activeSessionIds: StateFlow<Set<String>> = _activeSessionIds.asStateFlow()

    fun getForSession(sessionId: String): BrowserManager = synchronized(managers) {
        require(sessionId.isNotBlank())
        managers.getOrPut(sessionId) { BrowserManager(context) { isNativeBotSession(sessionId) } }.also {
            _activeSessionIds.value = managers.keys.toSet()
        }
    }

    fun getIfActive(sessionId: String?): BrowserManager? = synchronized(managers) {
        sessionId?.let { managers[it] }
    }

    internal suspend fun isNativeBotSession(sessionId: String, botId: String? = null): Boolean {
        if (ProcessWriteGate.restoring) return false
        val generation = ProcessWriteGate.generation
        val session = GlobalContext.getOrNull()?.getOrNull<SessionDao>()?.getById(sessionId) ?: return false
        return generation == ProcessWriteGate.generation && !ProcessWriteGate.restoring &&
            session.isAgentSession && !session.externalA2aSession && !session.isMiniPhone &&
            !session.archived && session.deletedAt == null &&
            (botId == null || session.assistantId == botId)
    }

    fun closeSession(sessionId: String) {
        synchronized(managers) {
            managers.remove(sessionId).also { _activeSessionIds.value = managers.keys.toSet() }
        }?.close()
    }

    fun closeAll() {
        val released = synchronized(managers) {
            managers.values.toList().also {
                managers.clear()
                _activeSessionIds.value = emptySet()
            }
        }
        released.forEach { it.close() }
    }
}
