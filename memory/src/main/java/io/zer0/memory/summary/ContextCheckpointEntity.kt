package io.zer0.memory.summary

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable

/**
 * 上下文检查点 —— 会话压缩（context compaction）的持久化产物。
 *
 * ## 为什么需要它
 *
 * 压缩如果只改内存里的消息列表，会有三个后果：重新打开会话就回到全量历史（等于没压）、
 * 每次重载都要再花一次摘要调用、以及"压缩"在用户眼里只是插了一条消息而不是一次上下文重置。
 * 把压缩结果落成一条**有边界指针的会话事件**，才能让"压缩后的上下文"成为稳定事实。
 *
 * ## 边界指针与来源集合
 *
 * 消息表已有单调递增的 `seq` 列。以 `covered_seq`（"覆盖到最后一条消息的 seq"）为边界：
 *  - 组装上下文只需 `seq > covered_seq` 一个条件；
 *  - 跨进程稳定，重开应用依然成立。
 *
 * [sourceMessageIdsJson] 记录被覆盖的完整消息 id 集合，[sourceStartSeq] 记录起点。
 * 二者只用于**来源校验**：任何一条来源消息被删除/编辑，说明摘要已经无法代表当前历史，
 * 检查点应作废（见 [ContextCheckpointReader]）。旧记录的来源集合为空，只能退回边界校验。
 *
 * [lastCoveredMessageId] 与 [coveredCount] 仅作**边界一致性校验**：边界当刻最后一条消息的 id 与
 * 覆盖条数。读回时若该 id 已不存在，说明历史被改动过，检查点应作废并重新生成（见 DAO 使用方）。
 *
 * ## 滚动而非追加
 *
 * 每个会话只保留一条检查点（[sessionId] 主键，覆盖式 upsert）：新一次压缩把"旧检查点 + 新增区间"
 * 一起改写成新检查点。结构上杜绝"摘要套摘要"层层叠加。
 *
 * @property coveredSeq 已并入检查点的最后一条消息的 seq；组装上下文时只取 seq 大于它的消息
 * @property lastCoveredMessageId 边界当刻最后一条消息 id（一致性校验用，可为空字符串）
 * @property coveredCount 已覆盖的消息条数（审计/展示用）
 * @property summary 检查点正文（结构化格式，见 ContextCheckpointFormat）
 * @property tokensBefore 压缩前上下文 token 估算
 * @property tokensAfter 压缩后上下文 token 估算
 * @property strategy 产出方式：summary(模型摘要) / local(零请求本地重建) / truncate(硬截断)
 * @property reason 触发原因：auto(占用率) / manual(用户手动) / midrun(生成中途接缝)
 * @property updatedAt 写入时间（epoch millis）
 */
@Serializable
@Entity(tableName = "context_checkpoints")
data class ContextCheckpointEntity(
    @PrimaryKey
    @ColumnInfo(name = "session_id")
    val sessionId: String,

    @ColumnInfo(name = "covered_seq")
    val coveredSeq: Long,

    @ColumnInfo(name = "last_covered_message_id", defaultValue = "''")
    val lastCoveredMessageId: String = "",

    @ColumnInfo(name = "covered_count", defaultValue = "0")
    val coveredCount: Int = 0,

    /**
     * 累计并入摘要的消息总条数（滚动累加，仅用于界面展示"已压缩多少条"）。
     *
     * 与 [coveredCount] 的区别：[coveredCount] 是本次压缩新并入的条数（审计/校验用），
     * 这里是历史累计值，语义随时间单调增长，适合展示。
     */
    @ColumnInfo(name = "total_covered_count", defaultValue = "0")
    val totalCoveredCount: Int = 0,

    @ColumnInfo(name = "summary")
    val summary: String,

    @ColumnInfo(name = "tokens_before", defaultValue = "0")
    val tokensBefore: Int = 0,

    @ColumnInfo(name = "tokens_after", defaultValue = "0")
    val tokensAfter: Int = 0,

    @ColumnInfo(name = "strategy", defaultValue = "summary")
    val strategy: String = STRATEGY_SUMMARY,

    @ColumnInfo(name = "reason", defaultValue = "auto")
    val reason: String = REASON_AUTO,

    @ColumnInfo(name = "updated_at")
    val updatedAt: Long,

    @ColumnInfo(name = "space_id", defaultValue = "default")
    val spaceId: String = "default",

    /**
     * 摘要契约版本。用于区分产出该摘要的提示词/解析规则；缺失时按 1 处理。
     *
     * 升级摘要契约后，旧版本摘要仍可读，但调用方应知道它由旧规则产出。
     */
    @ColumnInfo(name = "summary_version", defaultValue = "1")
    val summaryVersion: Int = 1,

    /**
     * 被摘要覆盖区间第一条消息的 seq（0 = 旧记录未记录）。
     *
     * 与 [coveredSeq] 一起构成闭区间 [sourceStartSeq, coveredSeq]；只用于审计与
     * 快速判断"删除的消息是否落在摘要范围内"，不替代消息 id 集合的精确校验。
     */
    @ColumnInfo(name = "source_start_seq", defaultValue = "0")
    val sourceStartSeq: Long = 0,

    /**
     * 被摘要覆盖的完整消息 id 集合（JSON 字符串数组，按时间顺序）。
     *
     * 旧记录为 "[]"——没有来源集合，只能退回边界校验；新记录必须能证明摘要
     * 由哪些原话生成，任何一条来源消息被删除/编辑后整份摘要失效。
     */
    @ColumnInfo(name = "source_message_ids_json", defaultValue = "[]")
    val sourceMessageIdsJson: String = "[]",

    /**
     * 产出该摘要的助手 id（空串 = 旧记录未记录助手归属）。
     *
     * 读取时必须与当前会话助手一致；空串只对旧记录放行（兼容升级前的检查点）。
     */
    @ColumnInfo(name = "assistant_id", defaultValue = "")
    val assistantId: String = "",

    /** 失效时间（epoch millis）；非空表示该检查点已不可用于组装上下文。 */
    @ColumnInfo(name = "invalidated_at", defaultValue = "NULL")
    val invalidatedAt: Long? = null,

    /** 失效原因（message_deleted / message_edited / source_missing / space_mismatch 等）。 */
    @ColumnInfo(name = "invalid_reason", defaultValue = "")
    val invalidReason: String = "",
) {
    /** 压缩净省下的 token（可能为 0 或负值，读回方自行决定如何展示）。 */
    val savedTokens: Int get() = (tokensBefore - tokensAfter).coerceAtLeast(0)

    companion object {
        /** 模型摘要产出。 */
        const val STRATEGY_SUMMARY = "summary"

        /** 零模型请求的本地重建产出。 */
        const val STRATEGY_LOCAL = "local"

        /** 硬截断产出（摘要不可用时的最后一道防线）。 */
        const val STRATEGY_TRUNCATE = "truncate"

        /** 占用率触发。 */
        const val REASON_AUTO = "auto"

        /** 用户手动触发。 */
        const val REASON_MANUAL = "manual"

        /** 生成过程中每轮接缝触发。 */
        const val REASON_MIDRUN = "midrun"
    }
}
