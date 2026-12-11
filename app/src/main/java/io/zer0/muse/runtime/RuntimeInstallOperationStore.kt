package io.zer0.muse.runtime

import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.muse.data.AtomicFileStore
import java.io.File

class RuntimeInstallOperationStore(private val file: File) {

    fun load(quarantineOnFailure: Boolean = true): RuntimeInstallOperation? {
        if (!file.isFile) return null
        return runCatching {
            AppJson.decodeFromString<RuntimeInstallOperation>(file.readText())
        }.onFailure { error ->
            Logger.w(TAG, "持久安装状态无法解析", error)
            if (quarantineOnFailure) AtomicFileStore.quarantine(file, "runtime-operation")
        }.getOrNull()
    }

    fun saveAtomic(operation: RuntimeInstallOperation) {
        AtomicFileStore.writeText(file, AppJson.encodeToString(operation))
    }

    fun recordPublished(operation: RuntimeInstallOperation) {
        runCatching {
            saveAtomic(operation.copy(phase = RuntimeInstallPhase.COMPLETED, lastError = null, updatedAt = System.currentTimeMillis()))
        }.onFailure { Logger.w(TAG, "当前版本已切换，操作记录将在恢复时同步", it) }
    }

    fun clear() {
        if (file.exists() && !file.delete()) Logger.w(TAG, "无法清理安装状态文件: ${file.name}")
    }

    private companion object {
        const val TAG = "RuntimeInstallOperationStore"
    }
}
