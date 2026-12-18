package io.zer0.muse.data.plugin

import android.app.KeyguardManager
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import io.zer0.common.Logger
import io.zer0.muse.util.GlobalCoroutineExceptionHandler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap

internal fun toolPkgUnlocked(context: Context): Boolean =
    context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == false &&
        context.getSystemService(PowerManager::class.java)?.isInteractive == true

internal class ToolPkgHandoff(private val context: Context) {
    sealed interface Action {
        data class Chooser(val intent: Intent) : Action
        data class Upload(val target: String, val paths: List<String>) : Action
    }

    class Request(val owner: ToolPkgIdentity, val source: String, val action: Action, val valid: suspend () -> Unit) {
        val result = CompletableDeferred<Boolean>()
    }

    private val pending = MutableStateFlow<Request?>(null)
    val requests = pending.asStateFlow()
    private val panels = ConcurrentHashMap<Pair<ToolPkgIdentity, String>, Boolean>()
    private val cleanup = CoroutineScope(SupervisorJob() + Dispatchers.IO + GlobalCoroutineExceptionHandler)

    fun attach(owner: ToolPkgIdentity, source: String, foreground: Boolean) {
        panels[owner to source] = foreground
    }
    fun detach(owner: ToolPkgIdentity, source: String) {
        panels.remove(owner to source)
    }
    fun isAttached(owner: ToolPkgIdentity, source: String) = panels.containsKey(owner to source)
    fun isForeground(owner: ToolPkgIdentity, source: String) = panels[owner to source] == true

    suspend fun ask(owner: ToolPkgIdentity, source: String, action: Action, valid: suspend () -> Unit): Boolean {
        valid()
        check(toolPkgUnlocked(context)) { "Unlock the device first" }
        val request = Request(owner, source, action, valid)
        check(pending.compareAndSet(null, request)) { "Another file action is open" }
        return try {
            val accepted = withTimeoutOrNull(60_000) { request.result.await() } ?: false
            valid()
            check(toolPkgUnlocked(context)) { "Device locked during file action" }
            accepted
        } finally {
            request.result.cancel()
            pending.compareAndSet(request, null)
        }
    }

    suspend fun open(
        owner: ToolPkgIdentity,
        source: String,
        path: String,
        share: Boolean,
        title: String?,
        valid: suspend () -> Unit,
        remainsGranted: suspend () -> Boolean,
        copy: suspend (File) -> String,
    ) = run {
        val stage = File.createTempFile("toolpkg-handoff-", ".part", context.cacheDir)
        var uri: Uri? = null
        var offered = false
        try {
            val filename = copy(stage)
            val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(filename.substringAfterLast('.', "").lowercase())
                ?: "application/octet-stream"
            val exported = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", stage, filename)
            uri = exported
            val action = if (share) {
                Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, exported)
            } else {
                Intent(Intent.ACTION_VIEW).setDataAndType(exported, mime)
            }
            action.clipData = ClipData.newRawUri(filename, exported)
            action.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            val chooser = Intent.createChooser(action, title?.take(80)?.filterNot(Char::isISOControl))
            offered = ask(owner, source, Action.Chooser(chooser), valid)
            buildJsonObject {
                put("env", "android")
                put("path", path)
                put("operation", if (share) "share" else "open")
                put("successful", offered)
                put("cancelled", !offered)
                put("details", if (offered) "System chooser opened" else "File action cancelled")
            }
        } finally {
            if (offered && uri != null) {
                cleanup.launch {
                    try {
                        repeat(120) {
                            delay(1000)
                            if (!toolPkgUnlocked(context) || !remainsGranted()) return@launch
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        Logger.w("ToolPkgHandoff", "Export permission could not be rechecked and will be revoked", failure)
                    } finally {
                        dispose(stage, uri)
                    }
                }
            } else {
                dispose(stage, uri)
            }
        }
    }

    private fun dispose(stage: File, uri: Uri?) {
        try {
            if (uri != null) context.revokeUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (failure: SecurityException) {
            Logger.w("ToolPkgHandoff", "Could not revoke the grant, removing the exported copy", failure)
        } finally {
            try {
                Files.deleteIfExists(stage.toPath())
            } catch (error: java.io.IOException) {
                Logger.w("ToolPkgHandoff", "Temporary export will be removed by cache cleanup", error)
            }
        }
    }
}
