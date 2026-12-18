package io.zer0.muse.tools

import io.zer0.common.Logger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

private const val BUDGET_TAG = "AgentRequestBudget"
private const val BUDGET_FORMAT_VERSION = 1
private const val BUDGET_FILE_PREFIX = "root-"
private const val BUDGET_FILE_SUFFIX = ".budget"
private const val BUDGET_CLEANUP_INTERVAL_MS = 10L * 60 * 1000
private const val BUDGET_HEX = "0123456789abcdef"

/**
 * 请求级预算的根标识元素。
 *
 * - [rootId] 是稳定任务键（用户轮次 / 运行 / 任务 / 线程标识），只用于关联计数，不携带消息或凭据；
 * - [tokenLimit] 是该根请求允许消耗的 token 上限；null 表示不限制；
 * - 协程上下文携带同一元素时共享同一份预算，嵌套 [AgentConcurrencyLimiter.withRequest] 保留外层元素。
 */
internal class RequestBudgetRoot(
    val rootId: String,
    val tokenLimit: Int? = null,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<RequestBudgetRoot>
}

/**
 * 取当前请求预算上下文：已在外层请求内时保留外层，否则用 [rootId] / [tokenLimit] 创建新元素。
 */
internal suspend fun requestBudgetContext(rootId: String, tokenLimit: Int? = null): RequestBudgetRoot {
    currentCoroutineContext()[RequestBudgetRoot]?.let { return it }
    require(rootId.isNotBlank()) { "请求预算 rootId 不能为空" }
    return RequestBudgetRoot(rootId, tokenLimit?.takeIf { it > 0 })
}

/**
 * 请求级 token 预算已用尽或超限。
 *
 * 继承 [IllegalStateException], 与既有派发上限拒绝保持同一异常体系。
 */
internal class RequestBudgetExceededException(
    val rootId: String,
    val limit: Int,
    val spent: Int,
) : IllegalStateException("请求 token 预算已用尽或超限(上限 $limit, 已用 $spent)")

/**
 * 请求级预算的本地计数存储。
 *
 * 只持久化每个稳定任务键的派发次数、token 消耗与更新时间：
 *  - 文件名是任务键的 SHA-256，不落盘原始键、消息内容或凭据；
 *  - 写入按需发生在派发 / token 记账 / 请求结束时，全部切到 [ioDispatcher]（默认 IO），不占 UI 线程；
 *  - 读取与清理会删除超过 [ttlMs] 的过期记录，避免本地文件无限增长。
 *
 * [directory] 为 null 时仅驻留内存（单测与未配置存储的调用方），不做任何磁盘访问。
 */
class AgentRequestBudget(
    private val directory: File? = null,
    private val now: () -> Long = System::currentTimeMillis,
    private val ttlMs: Long = DEFAULT_TTL_MS,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    internal data class Usage(
        val dispatches: Int,
        val tokensSpent: Int,
        val updatedAt: Long,
    )

    companion object {
        /** 请求预算本地计数默认保留 24 小时。 */
        const val DEFAULT_TTL_MS = 24L * 60 * 60 * 1000
    }

    @Volatile
    private var lastCleanupAt = Long.MIN_VALUE
    private val cleanupLock = Any()

    internal suspend fun load(rootId: String): Usage? {
        val dir = directory ?: return null
        return withContext(ioDispatcher) {
            val file = fileFor(dir, rootId)
            val usage = read(file)
            if (usage == null) {
                if (file.exists()) file.delete()
                return@withContext null
            }
            if (now() - usage.updatedAt > ttlMs) {
                file.delete()
                return@withContext null
            }
            cleanupExpired(dir)
            usage
        }
    }

    internal suspend fun save(rootId: String, dispatches: Int, tokensSpent: Int) {
        val dir = directory ?: return
        withContext(ioDispatcher) {
            try {
                if (!dir.exists() && !dir.mkdirs()) return@withContext
                val file = fileFor(dir, rootId)
                val temp = File(dir, "${file.name}.${UUID.randomUUID()}.tmp")
                temp.writeText("$BUDGET_FORMAT_VERSION\n$dispatches\n$tokensSpent\n${now()}\n")
                try {
                    try {
                        Files.move(
                            temp.toPath(),
                            file.toPath(),
                            StandardCopyOption.REPLACE_EXISTING,
                            StandardCopyOption.ATOMIC_MOVE,
                        )
                    } catch (failure: Exception) {
                        Logger.w(BUDGET_TAG, "原子重命名失败, 回退普通替换: ${failure.javaClass.simpleName}")
                        Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
                    }
                } finally {
                    if (temp.exists()) temp.delete()
                }
                cleanupExpired(dir)
            } catch (e: Exception) {
                Logger.w(BUDGET_TAG, "请求预算持久化失败: ${e.javaClass.simpleName}")
            }
        }
    }

    /** 立即清理过期记录。 */
    internal suspend fun cleanup() {
        val dir = directory ?: return
        withContext(ioDispatcher) { cleanupExpired(dir, force = true) }
    }

    private fun cleanupExpired(dir: File, force: Boolean = false) {
        val stamp = now()
        synchronized(cleanupLock) {
            if (!force && lastCleanupAt != Long.MIN_VALUE && stamp - lastCleanupAt < BUDGET_CLEANUP_INTERVAL_MS) return
            lastCleanupAt = stamp
            val files = dir.listFiles { file ->
                file.isFile && file.name.startsWith(BUDGET_FILE_PREFIX) && file.name.endsWith(BUDGET_FILE_SUFFIX)
            } ?: return
            for (file in files) {
                val usage = read(file)
                if (usage == null || stamp - usage.updatedAt > ttlMs) file.delete()
            }
        }
    }

    private fun read(file: File): Usage? {
        if (!file.isFile) return null
        return try {
            val lines = file.readText().split('\n').map { it.trim() }.filter { it.isNotEmpty() }
            if (lines.size < 4 || lines[0].toIntOrNull() != BUDGET_FORMAT_VERSION) return null
            val dispatches = lines[1].toIntOrNull() ?: return null
            val tokensSpent = lines[2].toIntOrNull() ?: return null
            val updatedAt = lines[3].toLongOrNull() ?: return null
            if (dispatches < 0 || tokensSpent < 0 || updatedAt <= 0) return null
            Usage(dispatches, tokensSpent, updatedAt)
        } catch (e: Exception) {
            Logger.w(BUDGET_TAG, "请求预算记录不可读: ${e.javaClass.simpleName}")
            null
        }
    }

    private fun fileFor(dir: File, rootId: String): File {
        val digest = MessageDigest.getInstance("SHA-256").digest(rootId.toByteArray(Charsets.UTF_8))
        val builder = StringBuilder(digest.size * 2)
        for (byte in digest) {
            val value = byte.toInt() and 0xFF
            builder.append(BUDGET_HEX[value ushr 4]).append(BUDGET_HEX[value and 0x0F])
        }
        return File(dir, "$BUDGET_FILE_PREFIX${builder}$BUDGET_FILE_SUFFIX")
    }
}
