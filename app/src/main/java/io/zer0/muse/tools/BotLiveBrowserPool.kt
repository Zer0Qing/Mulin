package io.zer0.muse.tools

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.MainThread
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import io.zer0.common.ProcessWriteGate

internal sealed interface BotLiveBrowserOpen {
    data class Opened(val session: BotLiveBrowserSession) : BotLiveBrowserOpen
    data class SystemBrowser(val trustedLanding: okhttp3.HttpUrl) : BotLiveBrowserOpen
    data object Rejected : BotLiveBrowserOpen
}

internal class BotLiveBrowserPool internal constructor(
    private val context: Context,
    private val transport: BotLiveBrowserTransport = BotLiveBrowserHttpsTransport(),
    private val views: BotLiveBrowserViewFactory = BotLiveBrowserViewFactory(context),
    private val lifecycle: Lifecycle = ProcessLifecycleOwner.get().lifecycle,
    private val isLocked: () -> Boolean = { context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked != false },
) {
    private val handler = Handler(Looper.getMainLooper())
    private val sessions = mutableMapOf<String, BotLiveBrowserSession>()
    private val expiryCallbacks = mutableMapOf<BotLiveBrowserSession, Runnable>()

    @Volatile private var foreground = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
    private var closed = false

    private val observer = object : DefaultLifecycleObserver {
        override fun onResume(owner: LifecycleOwner) {
            foreground = true
        }

        override fun onPause(owner: LifecycleOwner) {
            protect()
        }
    }
    private val lockReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> protect()
                Intent.ACTION_USER_PRESENT -> foreground = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            }
        }
    }

    init {
        requireMainThread()
        lifecycle.addObserver(observer)
        val lockEvents = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        ContextCompat.registerReceiver(context, lockReceiver, lockEvents, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    @MainThread
    fun open(binding: BotLiveBrowserBinding, grant: BotLiveBrowserGrant, authority: BotLiveBrowserAuthority): BotLiveBrowserOpen {
        requireMainThread()
        if (closed || !binding.isComplete() || !generationMatches(binding) ||
            !foreground || isLocked() || SystemClock.elapsedRealtime() >= grant.expiresAtElapsedMs ||
            grant.accountCheck?.let { it.accountScopeId != binding.accountScopeId } == true ||
            !authority.permits(binding, BotLiveBrowserPermission.OPEN)
        ) {
            return BotLiveBrowserOpen.Rejected
        }

        val previous = sessions[binding.taskId]
        if (previous != null) {
            return if (!previous.isClosed && previous.binding == binding && previous.grant === grant) {
                BotLiveBrowserOpen.Opened(previous)
            } else {
                BotLiveBrowserOpen.Rejected
            }
        }
        val session = BotLiveBrowserSession(binding, grant, authority, transport, { foreground && !isLocked() }) { finished ->
            if (sessions[binding.taskId] === finished) sessions.remove(binding.taskId)
            expiryCallbacks.remove(finished)?.let(handler::removeCallbacks)
        }
        val view = views.create(
            grant, session::permitsHumanNetwork, session::humanNavigation, session::useSystemBrowser,
            session::protect, { session.close(rendererGone = true) },
        ) ?: return BotLiveBrowserOpen.SystemBrowser(grant.trustedFallback)
        session.install(view)
        sessions[binding.taskId] = session
        val expiry = Runnable { session.close() }
        expiryCallbacks[session] = expiry
        handler.postDelayed(expiry, (grant.expiresAtElapsedMs - SystemClock.elapsedRealtime()).coerceAtLeast(0))
        return BotLiveBrowserOpen.Opened(session)
    }

    @MainThread
    fun invalidate(binding: BotLiveBrowserBinding) {
        requireMainThread()
        sessions[binding.taskId]?.takeIf { it.binding == binding }?.close()
    }

    @MainThread
    fun protect() {
        requireMainThread()
        foreground = false
        sessions.values.toList().forEach(BotLiveBrowserSession::protect)
    }

    @MainThread
    fun close() {
        requireMainThread()
        if (closed) return
        closed = true
        lifecycle.removeObserver(observer)
        context.unregisterReceiver(lockReceiver)
        sessions.values.toList().forEach { it.close() }
    }

    companion object {
        private var applicationPool: BotLiveBrowserPool? = null

        @MainThread
        fun get(context: Context): BotLiveBrowserPool {
            requireMainThread()
            return applicationPool ?: BotLiveBrowserPool(context.applicationContext).also { applicationPool = it }
        }
    }
}

internal fun requireMainThread() = check(Looper.myLooper() == Looper.getMainLooper())

internal fun generationMatches(binding: BotLiveBrowserBinding): Boolean =
    !ProcessWriteGate.restoring && ProcessWriteGate.generation == binding.writeGeneration
