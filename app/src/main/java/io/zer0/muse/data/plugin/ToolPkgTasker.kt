package io.zer0.muse.data.plugin

import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.common.CurrentActivityTracker
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

internal class ToolPkgTasker(private val context: Context, private val settings: SettingsRepository) {
    suspend fun trigger(name: String, access: ToolPkgDeviceAccess, event: ToolPkgTaskerEvent): String {
        val grant = checkReady(access.activity)
        check(slot.tryLock()) { "A Tasker request is already in progress" }
        return try {
            withContext(Dispatchers.Main.immediate) {
                val guard: suspend () -> Boolean = { access.isExecutable() && stillEnabled(access.activity, grant) }
                check(confirm(name, access.activity, event, guard)) { "Tasker request canceled" }
                deliver(access.activity, event, guard)
                access.activity.getString(R.string.toolpkg_tasker_received)
            }
        } finally {
            slot.unlock()
        }
    }

    suspend fun testConnection(activity: Activity) {
        val foreground = CurrentActivityTracker.foregroundGeneration()
        val grant = checkReady(activity)
        check(slot.tryLock()) { activity.getString(R.string.toolpkg_tasker_busy) }
        try {
            withContext(Dispatchers.Main.immediate) {
                val guard: suspend () -> Boolean = {
                    stillEnabled(activity, grant) && CurrentActivityTracker.foregroundGeneration() == foreground
                }
                deliver(activity, ToolPkgTaskerEvent(ToolPkgTaskerEvent.TEST, emptyMap()), guard)
            }
        } finally {
            slot.unlock()
        }
    }

    private suspend fun checkReady(activity: Activity): String {
        val grant = settings.taskerAuthorizationFlow.first()
        check(grant != null && ToolPkgDeviceAccess.isForeground(activity)) { activity.getString(R.string.toolpkg_tasker_unavailable) }
        val installed = try {
            @Suppress("DEPRECATION")
            context.packageManager.getApplicationInfo(TASKER_PACKAGE, 0).enabled
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
        check(installed) { activity.getString(R.string.toolpkg_tasker_missing) }
        return grant
    }

    private suspend fun stillEnabled(activity: Activity, grant: String): Boolean =
        settings.taskerAuthorizationFlow.first() == grant && ToolPkgDeviceAccess.isForeground(activity)

    private suspend fun confirm(name: String, activity: Activity, event: ToolPkgTaskerEvent, guard: suspend () -> Boolean): Boolean {
        check(guard() && activity.hasWindowFocus()) { activity.getString(R.string.toolpkg_tasker_unavailable) }
        val vote = CompletableDeferred<Boolean>()
        val message = activity.getString(R.string.toolpkg_tasker_confirm, name, event.type) +
            event.arguments.entries.joinToString("") { "\n\n${it.key}\n${it.value}" }
        val dialog = AlertDialog.Builder(activity)
            .setTitle(R.string.toolpkg_tasker_title)
            .setMessage(message)
            .setPositiveButton(R.string.toolpkg_tasker_send) { _, _ -> vote.complete(true) }
            .setNegativeButton(android.R.string.cancel) { _, _ -> vote.complete(false) }
            .setOnDismissListener { vote.complete(false) }
            .show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).filterTouchesWhenObscured = true
        return try {
            untilLost(25_000, guard) { vote.await() } == true
        } finally {
            dialog.dismiss()
        }
    }

    private suspend fun deliver(activity: Activity, event: ToolPkgTaskerEvent, guard: suspend () -> Boolean) {
        val outcome = ToolPkgTaskerTransport.await(context, 8_000, guard) { id ->
            val intent = Intent(EVENT_ACTION).setPackage(TASKER_PACKAGE).apply {
                putExtra(ToolPkgTaskerTransport.REQUEST_ID, id)
                putExtra("reply_package", context.packageName)
                putExtra("task_type", event.type)
                event.arguments.forEach { (key, value) -> putExtra(key, value) }
            }
            context.sendBroadcast(intent)
        }
        when (outcome) {
            ToolPkgTaskerTransport.Outcome.ACKNOWLEDGED -> Unit
            ToolPkgTaskerTransport.Outcome.REVOKED -> error(activity.getString(R.string.toolpkg_tasker_unavailable))
            ToolPkgTaskerTransport.Outcome.NO_REPLY -> error(activity.getString(R.string.toolpkg_tasker_no_receipt))
        }
    }

    companion object {
        private const val TASKER_PACKAGE = "net.dinglisch.android.taskerm"
        const val EVENT_ACTION = "io.zer0.muse.action.TOOLPKG_TASKER_EVENT"
        private val slot = Mutex()
    }
}

internal object ToolPkgTaskerTransport {
    const val RECEIPT_ACTION = "io.zer0.muse.action.TOOLPKG_TASKER_ACK"
    const val REQUEST_ID = "request_id"
    enum class Outcome { ACKNOWLEDGED, REVOKED, NO_REPLY }

    suspend fun await(context: Context, timeout: Long, guard: suspend () -> Boolean, send: (String) -> Unit): Outcome {
        if (!guard()) return Outcome.REVOKED
        val id = UUID.randomUUID().toString()
        val receipt = ToolPkgTaskerReceipt(id)
        val listener = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == RECEIPT_ACTION) receipt.accept(intent.getStringExtra(REQUEST_ID))
            }
        }
        ContextCompat.registerReceiver(context, listener, IntentFilter(RECEIPT_ACTION), ContextCompat.RECEIVER_EXPORTED)
        return try {
            val received = untilLost(timeout, guard) {
                if (!guard()) return@untilLost false
                send(id)
                receipt.await()
                true
            }
            when {
                !guard() -> Outcome.REVOKED
                received == true -> Outcome.ACKNOWLEDGED
                else -> Outcome.NO_REPLY
            }
        } finally {
            context.unregisterReceiver(listener)
        }
    }
}

private suspend fun <T> untilLost(timeout: Long, guard: suspend () -> Boolean, block: suspend () -> T): T? = withTimeoutOrNull(timeout) {
    coroutineScope {
        val result = async { block() }
        try {
            while (!result.isCompleted && guard()) delay(150)
            if (result.isCompleted && guard()) result.await() else null
        } finally {
            result.cancel()
        }
    }
}
