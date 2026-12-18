package io.zer0.muse.computenode

import io.zer0.common.AppJson
import io.zer0.common.Hashing
import io.zer0.common.Logger
import io.zer0.muse.data.AtomicFileStore
import io.zer0.muse.data.agentbot.TaskDeviceRun
import io.zer0.muse.runtime.RuntimeId
import io.zer0.muse.runtime.RuntimeStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File

/**
 * 一次工具运行的身份：任务、运行、会话与工作区。
 *
 * [workspaceScope] 可能是宿主的私有目录，只保存它的摘要，不写入绑定文件、日志或提示词。
 * 只有能识别到任务或运行身份时才固定自动分配的位置；前台单次对话保持原有动态路由。
 */
data class ExecutionRunIdentity(
    val taskId: String = "",
    val runId: String = "",
    val sessionId: String = "",
    val workspaceScope: String = "",
) {
    val pinning: Boolean get() = taskId.isNotBlank() || runId.isNotBlank()

    val workspaceDigest: String
        get() = Hashing.sha256Hex("muse-workspace-v1\u0000" + workspaceScope.trim())

    val key: String
        get() = Hashing.sha256Hex(
            listOf("muse-execution-run-v1", taskId.trim(), runId.trim(), sessionId.trim()).joinToString("\u0000"),
        )
}

/**
 * 为一次运行固定下来的执行位置。
 *
 * [authorization] 只保存节点配对身份的摘要，[workspaceDigest] 只保存工作区摘要；
 * 不含令牌、口令、主机地址、端口或私有目录。
 */
@Serializable
data class ExecutionRunBinding(
    val place: String,
    val taskId: String = "",
    val runId: String = "",
    val deviceName: String = "",
    val environmentVersion: String = "",
    val authorization: String = "",
    val workspaceDigest: String = "",
    val materialLocation: String = "",
    val explicit: Boolean = false,
    val boundAt: Long = 0L,
)

/** 可安全交给模型与用户的执行环境摘要：不含凭据、主机地址、端口或私有目录。 */
data class ExecutionEnvironmentSummary(
    val place: String,
    val deviceName: String = "",
    val nodeVersion: String = "",
    val pythonVersion: String = "",
    val packs: List<String> = emptyList(),
    val materialLocation: String = "",
) {
    fun describe(): String {
        val parts = ArrayList<String>()
        parts.add(if (place == ComputeTargetRouter.TARGET_LOCAL) "此手机" else deviceName.ifBlank { "已配对电脑" })
        if (nodeVersion.isNotBlank()) parts.add("Node $nodeVersion")
        if (pythonVersion.isNotBlank()) parts.add("Python $pythonVersion")
        if (packs.isNotEmpty()) parts.add("已装包 " + packs.joinToString("、"))
        if (materialLocation.isNotBlank()) parts.add("材料位置 $materialLocation")
        return parts.joinToString(" · ")
    }
}

@Serializable
internal data class ExecutionRunBindingDocument(
    val bindings: Map<String, ExecutionRunBinding> = emptyMap(),
)

/**
 * 运行绑定的本地账本。
 *
 * 同一运行第一次实际执行的位置写入后，自动分配不会再覆盖它；显式选择可以迁移。
 * 写入走原子替换，条目按绑定时间保留最近 [MAX_BINDINGS] 条。
 */
class ExecutionRunBindingStore internal constructor(private val directory: File) {
    private val mutex = Mutex()
    private val documentFile: File get() = File(directory, DOCUMENT_NAME)

    suspend fun find(key: String): ExecutionRunBinding? = withContext(Dispatchers.IO) {
        mutex.withLock { read().bindings[key] }
    }

    /**
     * 写入运行绑定并返回最终生效的绑定。
     *
     * 已有绑定时，自动写入永远不会覆盖；显式选择可以迁移到新位置。
     */
    suspend fun bind(key: String, binding: ExecutionRunBinding): ExecutionRunBinding = withContext(Dispatchers.IO) {
        mutex.withLock {
            val document = read()
            val existing = document.bindings[key]
            if (existing != null && (!binding.explicit || existing.place == binding.place)) return@withLock existing
            if (existing == binding) return@withLock binding
            val updated = (document.bindings + (key to binding))
                .entries.sortedByDescending { it.value.boundAt }
                .take(MAX_BINDINGS)
                .associate { it.key to it.value }
            write(ExecutionRunBindingDocument(updated))
            binding
        }
    }

    private fun read(): ExecutionRunBindingDocument {
        if (!documentFile.isFile) return ExecutionRunBindingDocument()
        return try {
            AppJson.decodeFromString(ExecutionRunBindingDocument.serializer(), documentFile.readText())
        } catch (error: Exception) {
            Logger.w(TAG, "执行环境绑定文件无法读取 (${error.javaClass.simpleName})")
            throw IllegalStateException("无法确认原执行设备，已暂停本次操作")
        }
    }

    private fun write(document: ExecutionRunBindingDocument) {
        AtomicFileStore.writeText(documentFile, AppJson.encodeToString(ExecutionRunBindingDocument.serializer(), document))
    }

    companion object {
        private const val TAG = "ExecutionRunBinding"
        private const val DIRECTORY_NAME = "execution-environment"
        private const val DOCUMENT_NAME = "run-bindings.json"
        private const val MAX_BINDINGS = 64
        private val shared = HashMap<String, ExecutionRunBindingStore>()

        /** 应用私有目录下的共享账本，多个工具在同一进程里复用同一个实例。 */
        fun forAppFiles(filesDir: File): ExecutionRunBindingStore = forDirectory(File(filesDir, DIRECTORY_NAME))

        fun forDirectory(directory: File): ExecutionRunBindingStore {
            val key = directory.absolutePath
            synchronized(shared) {
                shared[key]?.let { return it }
                val created = ExecutionRunBindingStore(directory)
                shared[key] = created
                return created
            }
        }
    }
}

/** 当前工具调用所属的运行：任务、运行、会话、工作区。没有运行上下文的调用保持空身份。 */
suspend fun executionRunIdentity(
    taskId: String?,
    sessionId: String?,
    workspaceScope: String?,
): ExecutionRunIdentity = ExecutionRunIdentity(
    taskId = taskId.orEmpty(),
    runId = currentCoroutineContext()[TaskDeviceRun]?.runId.orEmpty(),
    sessionId = sessionId.orEmpty(),
    workspaceScope = workspaceScope.orEmpty(),
)

/**
 * 本机运行环境版本，只用于识别环境变化；不读取凭据，也不暴露私有路径。
 *
 * 只读取运行时指针里的版本号，不检查 native 文件，所以 [nativeLibraryDir] 缺省时仅占位。
 */
fun localExecutionEnvironmentVersion(filesDir: File, nativeLibraryDir: File? = null): String = runCatching {
    RuntimeStore(filesDir) { nativeLibraryDir ?: File(filesDir, "native") }
        .currentRevision(RuntimeId.UBUNTU_NODE)
        .orEmpty()
}.getOrDefault("")
