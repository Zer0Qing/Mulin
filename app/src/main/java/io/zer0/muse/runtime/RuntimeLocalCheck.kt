package io.zer0.muse.runtime

import android.content.Context
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class RuntimeLocalCheck(
    val generation: RuntimeGeneration,
    val checkedAt: Long,
    val hasPython: Boolean,
    val result: RuntimeHealthCheck,
)

internal suspend fun checkLocalRuntime(context: Context, store: RuntimeStore): RuntimeLocalCheck? = withContext(Dispatchers.IO) {
    val id = RuntimeId.UBUNTU_NODE
    val installed = store.installedGeneration(id) ?: return@withContext null
    val rootfs = File(store.dirFor(id), installed.directoryRevision)
    val hasPython = PythonRuntime.hasPythonEntrypoint(rootfs)
    val health = ProotProbe(context).healthCheck(rootfs, installed.revision, requiresPython = hasPython)
    if (!store.isCurrentGeneration(id, installed.revision, installed.directoryRevision)) return@withContext null
    RuntimeLocalCheck(installed, System.currentTimeMillis(), hasPython, health)
}
