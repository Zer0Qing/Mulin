package io.zer0.muse.data.agentbot

import android.content.Context
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.session.SessionRepository
import kotlinx.coroutines.CancellationException
import org.koin.core.context.GlobalContext

internal object BotLiveEnvironment {
    val app: Context get() = GlobalContext.get().get<Context>().applicationContext
    val repository: AgentBotRepository get() = GlobalContext.get().get()
    val sessions: SessionRepository get() = GlobalContext.get().get()
    val scheduler: BotTaskScheduler get() = GlobalContext.get().get()

    suspend fun isCurrent(binding: BotLiveBinding): Boolean {
        if (ProcessWriteGate.restoring || ProcessWriteGate.generation != binding.generation) return false
        return try {
            val ledger = repository.liveLedger ?: return false
            val state = ledger.get(binding.taskId) ?: return false
            state.binding == binding && state.processId == ledger.claimProcessId && !state.revoked &&
                !ProcessWriteGate.restoring && ProcessWriteGate.generation == binding.generation
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            Logger.w("BotLiveEnvironment", "Could not verify live task ownership", error)
            false
        }
    }
}
