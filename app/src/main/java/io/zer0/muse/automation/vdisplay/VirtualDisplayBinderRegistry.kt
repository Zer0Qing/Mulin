package io.zer0.muse.automation.vdisplay

import android.os.IBinder

/**
 * v2.2.1 虚拟屏:服务端 Binder 注册表。
 *
 * 服务端(shell uid 进程)经广播把 binder 递交给主应用的
 * [VirtualDisplayBinderReceiver],接收端写入本注册表;
 * [VirtualDisplayServerManager] 从这里取 binder 判断存活与复用。
 */
object VirtualDisplayBinderRegistry {
    private var binder: IBinder? = null
    private var expectedHandoffToken: String? = null
    private val deadGenerations = LinkedHashSet<String>()

    @Synchronized
    fun setExpectedHandoffToken(token: String) {
        require(token.isNotBlank())
        if (expectedHandoffToken != token) binder = null
        expectedHandoffToken = token
    }

    @Synchronized
    fun clearHandoffToken() {
        binder = null
        expectedHandoffToken = null
    }

    @Synchronized
    internal fun cancel(token: String) {
        if (expectedHandoffToken == token) clearHandoffToken()
    }

    @Synchronized
    internal fun restore(token: String) {
        if (expectedHandoffToken == null) setExpectedHandoffToken(token)
    }

    @Synchronized
    fun accept(value: IBinder, handoffToken: String?): Boolean {
        if (handoffToken == null || handoffToken != expectedHandoffToken) return false
        binder = value
        return true
    }

    internal data class Connection(val binder: IBinder, val token: String)

    @Synchronized
    internal fun connection(): Connection? {
        val currentBinder = binder ?: return null
        val token = expectedHandoffToken ?: return null
        if (!currentBinder.isBinderAlive) {
            deadGenerations.add(token)
            if (deadGenerations.size > 32) deadGenerations.remove(deadGenerations.first())
            binder = null
            return null
        }
        return Connection(currentBinder, token)
    }

    @Synchronized
    internal fun forget(connection: Connection) {
        if (binder === connection.binder && expectedHandoffToken == connection.token) binder = null
    }

    @Synchronized
    internal fun isKnownDead(token: String?): Boolean = token != null && token in deadGenerations

    internal fun current(): IBinder? = connection()?.binder
}
