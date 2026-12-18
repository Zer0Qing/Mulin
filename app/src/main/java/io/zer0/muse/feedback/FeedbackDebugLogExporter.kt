package io.zer0.muse.feedback

import io.zer0.muse.debug.DebugLogEntry
import io.zer0.muse.debug.DebugLogStore
import java.time.Instant

object FeedbackDebugLogExporter {
    private const val HEADER = "Mulin debug log\nfields=timestamp,level,module,event,error,site\n"
    private val moduleNames = setOf(
        "AnrWatcher", "MuseCrashHandler", "MuseRuntime", "ProotRuntime", "RuntimeDownloader",
        "RuntimeStore", "TarGzExtractor", "ChatVM", "ChatStream", "FeedbackHttp", "FeedbackAttachments",
        "RuntimeInstaller", "RuntimeManifestSource", "RuntimeInstallOperationStore", "ProotProbe",
    )

    private val fixedEvents = mapOf(
        "ChatVM" to mapOf(
            "persistCurrentAssistant failed" to "chat_snapshot_write_failed",
            "persistInterruptedAssistant upsertMessage failed" to "chat_interrupted_snapshot_write_failed",
        ),
        "ChatStream" to mapOf("Could not read prompt rules for the conversation" to "chat_prompt_rules_read_failed"),
        "RuntimeDownloader" to mapOf("下载断点元数据损坏，重新读取响应校验头" to "runtime_resume_metadata_invalid"),
        "RuntimeInstallOperationStore" to mapOf("持久安装状态无法解析" to "runtime_operation_read_failed"),
        "RuntimeManifestSource" to mapOf("无法访问远程清单，继续读取内置版本" to "runtime_remote_manifest_unavailable"),
        "MuseCrashHandler" to mapOf(
            "Compose runtime exception" to "compose_runtime_error",
            "Could not persist the crash reporting queue" to "crash_queue_write_failed",
        ),
    )

    fun build(entries: List<DebugLogEntry>, maxBytes: Long = FeedbackLimits.MAX_DEBUG_LOG_BYTES): String? {
        val limit = maxBytes.coerceAtMost(FeedbackLimits.MAX_DEBUG_LOG_BYTES)
        val lines = mutableListOf<String>()
        // The output is ASCII, so character and UTF-8 byte counts are identical.
        var size = HEADER.length.toLong()
        for (entry in entries.asReversed()) {
            val line = safeLine(entry)
            size += line.length + 1
            if (size > limit) break
            lines.add(line)
        }
        if (lines.isEmpty()) return null
        return lines.asReversed().joinToString("\n", prefix = HEADER, postfix = "\n")
    }

    private fun safeLine(entry: DebugLogEntry): String {
        val level = when (entry.level) {
            DebugLogStore.LEVEL_DEBUG -> "DEBUG"
            DebugLogStore.LEVEL_INFO -> "INFO"
            DebugLogStore.LEVEL_WARN -> "WARN"
            DebugLogStore.LEVEL_ERROR -> "ERROR"
            else -> "OTHER"
        }
        val module = moduleNames.firstOrNull { it == entry.tag } ?: "other"
        val event = eventFor(entry)
        val diagnostics = entry.diagnostics
        val error = diagnostics?.errors?.takeIf { it.isNotEmpty() }?.joinToString(",")
            ?: if (entry.throwable.isNullOrEmpty()) "none" else "unknown"
        val site = diagnostics?.sites?.takeIf { it.isNotEmpty() }?.joinToString(",") ?: "-"
        return "${Instant.ofEpochMilli(entry.timestamp)} $level [$module] event=$event error=$error site=$site"
    }

    private fun eventFor(entry: DebugLogEntry): String {
        if (entry.level != DebugLogStore.LEVEL_WARN && entry.level != DebugLogStore.LEVEL_ERROR) return "-"
        val fixed = fixedEvents[entry.tag]?.entries?.firstOrNull { it.key == entry.message }?.value
        if (fixed != null) return fixed
        // Only a fixed event name crosses the boundary. Interpolated parts are ignored.
        return when {
            entry.tag == "RuntimeInstaller" && entry.message.startsWith("运行环境解包或切换失败: ") ->
                "runtime_extract_or_activate_failed"
            entry.tag == "RuntimeInstaller" && entry.message.startsWith("安装失败: ") ->
                "runtime_install_failed"
            entry.tag == "AnrWatcher" && entry.message.startsWith("检测到 ANR! 主线程无响应 ") ->
                "main_thread_unresponsive"
            else -> "-"
        }
    }
}
