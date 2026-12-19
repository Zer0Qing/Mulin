package io.zer0.muse.ui.debug

import android.content.res.Resources
import io.zer0.muse.R
import io.zer0.muse.data.LegacyDisplayText
import io.zer0.muse.data.usesAuditLocalization
import io.zer0.muse.debug.DebugLogEntry


internal fun DebugLogEntry.localizedMessage(resources: Resources): String {
    if (!resources.usesAuditLocalization()) return message
    return when (tag) {
        "MuseApp" -> if (message == LegacyDisplayText.processStop) {
            resources.getString(R.string.audit_debug_process_stop)
        } else message
        "MemoryTicker" -> when (message) {
            LegacyDisplayText.memoryStop -> resources.getString(R.string.audit_debug_memory_stop)
            else -> LegacyDisplayText.memoryStart.matchEntire(message)?.groupValues?.get(1)?.let {
                resources.getString(R.string.audit_debug_memory_start, it)
            } ?: message
        }
        "UpdateNotifier" -> message.removePrefix("already up to date: current=")
            .takeIf { it != message }
            ?.let { resources.getString(R.string.audit_debug_update_current, it) }
            ?: message
        else -> message
    }
}
