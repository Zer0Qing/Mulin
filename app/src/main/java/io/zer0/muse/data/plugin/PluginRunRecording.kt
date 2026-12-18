package io.zer0.muse.data.plugin

import android.content.Context
import io.zer0.muse.extension.ExtensionOperation
import io.zer0.muse.extension.ExtensionRunHistory
import kotlin.coroutines.coroutineContext

internal fun PluginManager.InstalledPlugin.runHistoryVersion(): String =
    ExtensionRunHistory.key(version, contentSha256, installedAt.toString())

internal suspend fun startPluginRecording(
    context: Context,
    installed: PluginManager.InstalledPlugin,
    functionName: String,
): ExtensionRunHistory.Recording {
    val session = coroutineContext[PluginSessionContext]
    return ExtensionRunHistory.get(context, ExtensionRunHistory.Domain.PLUGIN).start(
        ExtensionRunHistory.key(installed.id),
        ExtensionOperation.PLUGIN_CALL,
        version = installed.runHistoryVersion(),
        execution = session?.execution,
        sessionId = session?.sessionId,
        target = ExtensionRunHistory.key(functionName),
    )
}
