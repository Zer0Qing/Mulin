package io.zer0.muse.ui.markdown

import android.content.Context
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.AtomicFileStore
import io.zer0.muse.data.artifact.ArtifactEntity
import io.zer0.muse.data.artifact.ArtifactRepository
import io.zer0.muse.data.card.CardDataStore
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.ui.artifact.RichCardArtifacts
import io.zer0.muse.ui.common.feedback.MuseToast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.io.File

/** 群聊和独立小应用没有普通会话外键，快照由已有的卡片容器保管。 */
class CardLibrary(
    private val context: Context,
    private val sessions: SessionRepository,
    private val artifacts: ArtifactRepository,
) {
    private val recentFile = File(context.applicationContext.filesDir, RECENT_FILE_NAME)
    private val trashFile = File(context.applicationContext.filesDir, TRASH_FILE_NAME)

    suspend fun store(sourceId: String, action: CardAction) {
        val feedback = resultOf {
            when (action) {
                is CardAction.Favorite -> {
                    val cardId = action.cardId ?: sourceId
                    sessions.favoriteCard(cardId, action.language, action.content)
                    rememberRecent(
                        sourceId = sourceId,
                        cardId = cardId,
                        language = action.language,
                        content = action.content,
                        title = action.title,
                    )
                    R.string.card_favorite_done
                }
                is CardAction.Save -> {
                    require(action.content.isNotBlank())
                    artifacts.upsert(
                        ArtifactEntity(
                            id = RichCardArtifacts.id(sourceId, action.language, action.content),
                            sessionId = sessions.ensureCardFavoriteSession(),
                            messageId = sourceId,
                            title = RichCardArtifacts.deriveTitle(action.language, action.content, context),
                            type = "rich_card",
                            content = action.content,
                            language = action.language,
                        ),
                    )
                    rememberRecent(
                        sourceId = sourceId,
                        cardId = sourceId,
                        language = action.language,
                        content = action.content,
                        title = RichCardArtifacts.deriveTitle(action.language, action.content, context),
                    )
                    R.string.artifact_saved_to_library
                }
                is CardAction.Send -> error("Send requires a conversation")
            }
        }.onError { _, error -> Logger.w("CardLibrary", "Card write failed", error) }
            .getOrNull() ?: R.string.common_save_failed
        MuseToast.show(context.getString(feedback))
    }

    // ── H55 最近使用栏：继续使用 vs 保存当时这份 ────────────────────

    /** 可恢复的最近使用列表（最多 [MAX_RECENT] 条，新的在前）；文件读放在 IO。 */
    suspend fun recentCards(): List<RecentCard> = withContext(Dispatchers.IO) { readRecent() }

    /**
     * 打开最近卡片：返回要展示的内容与状态。
     *
     * [CardResumeMode.SAVE_THIS_COPY] 会先保存一份当前状态快照（产物副本 + 最近项快照），
     * 保存失败时返回 [RecentOpenResult.StateUnavailable]，不给空白副本。
     */
    suspend fun openRecent(
        card: RecentCard,
        mode: CardResumeMode,
        now: Long = System.currentTimeMillis(),
    ): RecentOpenResult = withContext(Dispatchers.IO) {
        when (val plan = planResume(card, mode, now = now)) {
            is CardResumePlan.StateUnavailable -> RecentOpenResult.StateUnavailable(plan.explanationRes)
            is CardResumePlan.Continue -> RecentOpenResult.Open(card.content, card.language, card.title, plan.liveState)
            is CardResumePlan.SaveCopy -> {
                val saved = saveSnapshot(card, plan.state, plan.savedAt)
                if (saved) {
                    RecentOpenResult.Open(card.content, card.language, card.title, plan.state)
                } else {
                    RecentOpenResult.StateUnavailable(R.string.common_save_failed)
                }
            }
        }
    }

    /** 保存当时这份：把固定的状态快照写成独立的产物副本，并回写最近项的 capturedState。 */
    private suspend fun saveSnapshot(card: RecentCard, state: String, savedAt: Long): Boolean = runCatching {
        artifacts.upsert(
            ArtifactEntity(
                id = "card_snapshot_" + io.zer0.common.Hashing.sha256Hex(card.cardId + "\u0000" + state + "\u0000" + savedAt).take(16),
                sessionId = sessions.ensureCardFavoriteSession(),
                messageId = card.sourceId,
                title = card.title.ifBlank { card.language },
                type = "rich_card",
                content = card.content,
                language = card.language,
            ),
        )
        val updated = readRecent().map { if (it.cardId == card.cardId) it.copy(capturedState = state, savedAt = savedAt) else it }
        persistRecent(updated)
        true
    }.onFailure { error -> Logger.w("CardLibrary", "卡片快照保存失败: ${error.message}") }.getOrDefault(false)

    /** 卡片被收藏/保存时记入最近使用栏，并夹带当时那份状态快照。 */
    suspend fun rememberRecent(
        sourceId: String,
        cardId: String,
        language: String,
        content: String,
        title: String,
        now: Long = System.currentTimeMillis(),
    ) {
        val state = dataStore()?.get(cardId)
        val entry = RecentCard(
            sourceId = sourceId,
            cardId = cardId,
            language = language,
            content = content,
            title = title,
            capturedState = state,
            savedAt = now,
        )
        val updated = (listOf(entry) + readRecent().filterNot { it.cardId == cardId }).take(MAX_RECENT)
        withContext(Dispatchers.IO) { persistRecent(updated) }
    }

    private fun persistRecent(items: List<RecentCard>) {
        runCatching { CardLibraryStorage.writeRecent(recentFile, items) }
            .onFailure { error -> Logger.w("CardLibrary", "最近使用卡片写入失败: ${error.message}") }
    }

    /** 分享前预览：卡片里有敏感输入时要求先确认再分享。 */
    fun previewShare(content: String): CardSharePreview = CardSharePolicy.previewShare(content)

    /** 打开最近卡片时选择「继续使用」还是「保存当时这份」；无法保存状态时提前说明，不给空白副本。 */
    fun planResume(
        card: RecentCard,
        mode: CardResumeMode,
        liveState: String? = dataStore()?.get(card.cardId),
        canSaveState: Boolean = dataStore() != null,
        now: Long = System.currentTimeMillis(),
    ): CardResumePlan = planCardResume(card, mode, liveState, canSaveState, now)

    // ── H56 卡片回收站（可恢复删除）与撤权站点复核 ──────────────────

    /** 把卡片移入回收站（保留 [TRASH_RETENTION_MS]），可从回收站恢复。 */
    suspend fun moveToTrash(
        cardId: String,
        sourceId: String = cardId,
        language: String = "html",
        content: String,
        title: String = "",
        now: Long = System.currentTimeMillis(),
    ) = withContext(Dispatchers.IO) {
        if (cardId.isBlank() || content.isBlank()) return@withContext
        val entry = TrashedCard(
            cardId = cardId,
            sourceId = sourceId,
            language = language,
            content = content,
            title = title,
            state = dataStore()?.get(cardId),
            deletedAt = now,
            referencedSites = TrashedCardPolicy.referencedSites(content),
        )
        val updated = (listOf(entry) + readTrash().filterNot { it.cardId == cardId }).take(MAX_TRASH)
        persistTrash(updated)
    }

    /** 回收站分页读取：过期条目顺带剔除，旧记录很多也不会一次拖住首页。 */
    suspend fun trashPage(
        limit: Int = TRASH_PAGE_SIZE,
        offset: Int = 0,
        now: Long = System.currentTimeMillis(),
    ): List<TrashedCard> = withContext(Dispatchers.IO) {
        CardLibraryStorage.trashPage(readTrash(), limit, offset, now)
    }

    /**
     * 恢复回收站里的卡片：先把收藏本身恢复成功，再移除回收站记录；
     * 已撤权站点会重新核对，引用到撤权站点的卡片不恢复它的旧状态（授权）。
     */
    suspend fun restoreFromTrash(
        cardId: String,
        revokedSites: Set<String>,
        now: Long = System.currentTimeMillis(),
    ): CardRestoreResult = restoreFromTrashWith(cardId, revokedSites, now) { entry ->
        runCatching { sessions.favoriteCard(entry.sourceId, entry.language, entry.content) }
            .onFailure { error -> Logger.w("CardLibrary", "恢复收藏失败: ${error.message}") }
            .getOrDefault(false)
    }

    /** 恢复主体：先调 [restoreFavorite] 恢复收藏，成功后才移除回收记录并回写旧状态。 */
    internal suspend fun restoreFromTrashWith(
        cardId: String,
        revokedSites: Set<String>,
        now: Long = System.currentTimeMillis(),
        restoreFavorite: suspend (TrashedCard) -> Boolean,
    ): CardRestoreResult = withContext(Dispatchers.IO) {
        val items = readTrash()
        val entry = items.firstOrNull { it.cardId == cardId } ?: return@withContext CardRestoreResult.NotFound
        if (now - entry.deletedAt > TRASH_RETENTION_MS) {
            persistTrash(items.filterNot { it.cardId == cardId })
            return@withContext CardRestoreResult.Expired
        }
        if (!restoreFavorite(entry)) return@withContext CardRestoreResult.RestoreFailed
        persistTrash(items.filterNot { it.cardId == cardId })
        val recheck = TrashedCardPolicy.revokedReferences(entry, revokedSites)
        val restored = CardLibraryStorage.restoredEntry(entry, revokedSites)
        restored.state?.let { state -> dataStore()?.put(restored.cardId, state) }
        CardRestoreResult.Restored(restored, recheck)
    }

    // ── 持久化 ─────────────────────────────────────────────────────

    private fun readRecent(): List<RecentCard> = CardLibraryStorage.readRecent(recentFile)

    private fun readTrash(): List<TrashedCard> = CardLibraryStorage.readTrash(trashFile)

    private suspend fun persistTrash(items: List<TrashedCard>) {
        runCatching { CardLibraryStorage.writeTrash(trashFile, items) }
            .onFailure { error -> Logger.w("CardLibrary", "回收站写入失败: ${error.message}") }
    }

    /** 卡片数据存储只在宿主装配了 Koin 单例时可用；测试或极早阶段返回 null。 */
    private fun dataStore(): CardDataStore? = runCatching {
        org.koin.core.context.GlobalContext.getOrNull()?.getOrNull<CardDataStore>()
    }.getOrNull()

    companion object {
        const val MAX_RECENT = 8
        const val MAX_TRASH = 200
        const val TRASH_PAGE_SIZE = 20
        const val TRASH_RETENTION_MS = 30L * 24L * 60L * 60L * 1000L
        private const val RECENT_FILE_NAME = "card_library_recent.json"
        private const val TRASH_FILE_NAME = "card_library_trash.json"
    }
}

/** 最近使用栏的一条卡片。 */
@Serializable
data class RecentCard(
    val sourceId: String,
    val cardId: String,
    val language: String,
    val content: String,
    val title: String,
    /** 收藏/保存那一刻夹带的状态快照；没有绑定的状态时为 null。 */
    val capturedState: String? = null,
    val savedAt: Long = 0L,
)

/** 打开最近卡片的结果：可展示的内容，或提前说明的状态不可用。 */
sealed interface RecentOpenResult {
    data class Open(val content: String, val language: String, val title: String, val state: String?) : RecentOpenResult
    data class StateUnavailable(val explanationRes: Int) : RecentOpenResult
}

/** 打开最近卡片时的两种意图，必须让用户明确选一个。 */
enum class CardResumeMode { CONTINUE_USING, SAVE_THIS_COPY }

sealed interface CardResumePlan {
    /** 继续用当前卡片与它的实时状态。 */
    data class Continue(val content: String, val liveState: String?) : CardResumePlan

    /** 保存当时这份（固定的状态快照），不跟随后续改动。 */
    data class SaveCopy(val content: String, val state: String, val savedAt: Long) : CardResumePlan

    /** 状态存不下来：提前说明，不给空白副本。 */
    data class StateUnavailable(val explanationRes: Int) : CardResumePlan
}

internal fun planCardResume(
    card: RecentCard,
    mode: CardResumeMode,
    liveState: String?,
    canSaveState: Boolean,
    now: Long,
): CardResumePlan = when (mode) {
    CardResumeMode.CONTINUE_USING -> CardResumePlan.Continue(card.content, liveState)
    CardResumeMode.SAVE_THIS_COPY -> when {
        liveState != null && canSaveState -> CardResumePlan.SaveCopy(card.content, liveState, now)
        card.capturedState != null -> CardResumePlan.SaveCopy(card.content, card.capturedState, card.savedAt)
        else -> CardResumePlan.StateUnavailable(R.string.card_library_state_unavailable)
    }
}

/** 分享前预览：检测卡片里的敏感输入字段。 */
data class CardSharePreview(val requiresReview: Boolean, val sensitiveFields: List<String>)

object CardSharePolicy {
    private val SENSITIVE_INPUT_REGEX = Regex(
        """<input\b[^>]*?(?:type\s*=\s*["']?(password|email|tel)["']?|autocomplete\s*=\s*["']?(cc-[a-z]+|one-time-code|current-password|new-password)["']?|name\s*=\s*["']?([\w-]*(?:password|passwd|token|secret|otp|pin|api[_-]?key)[\w-]*)["']?)""",
        RegexOption.IGNORE_CASE,
    )

    fun sensitiveFields(content: String): List<String> =
        SENSITIVE_INPUT_REGEX.findAll(content).map { match ->
            match.groupValues.drop(1).firstOrNull { it.isNotBlank() }?.lowercase() ?: "input"
        }.distinct().take(8).toList()

    fun previewShare(content: String): CardSharePreview {
        val fields = sensitiveFields(content)
        return CardSharePreview(requiresReview = fields.isNotEmpty(), sensitiveFields = fields)
    }
}

/** 收藏消息里的卡片正文（围栏语言 + 内容）；不是单张卡片时返回 null。 */
data class FavoriteCardContent(val language: String, val content: String)

private val FAVORITE_CARD_FENCE = Regex("""^```(html|svg|chart|mermaid)\r?\n([\s\S]*)\r?\n```\s*$""", RegexOption.IGNORE_CASE)

internal fun favoriteCardContent(messageContent: String): FavoriteCardContent? {
    val match = FAVORITE_CARD_FENCE.matchEntire(messageContent.trim()) ?: return null
    val code = match.groupValues[2]
    if (code.isBlank()) return null
    return FavoriteCardContent(match.groupValues[1].lowercase(), code)
}

/** 被移入回收站的卡片。 */
@Serializable
data class TrashedCard(
    val cardId: String,
    val sourceId: String,
    val language: String,
    val content: String,
    val title: String = "",
    val state: String? = null,
    val deletedAt: Long = 0L,
    val referencedSites: List<String> = emptyList(),
)

sealed interface CardRestoreResult {
    data class Restored(val card: TrashedCard, val recheckSites: List<String>) : CardRestoreResult
    data object NotFound : CardRestoreResult
    data object Expired : CardRestoreResult
    data object RestoreFailed : CardRestoreResult
}

internal object TrashedCardPolicy {
    private val SITE_REGEX = Regex("""https?://([^/"'\s<>]+)""", RegexOption.IGNORE_CASE)

    /** 卡片正文里引用到的站点域名（小写去重）。 */
    fun referencedSites(content: String): List<String> =
        SITE_REGEX.findAll(content).map { it.groupValues[1].lowercase() }.distinct().take(16).toList()

    /** 已被撤权、恢复时必须重新核对的站点。 */
    fun revokedReferences(card: TrashedCard, revokedSites: Set<String>): List<String> {
        if (revokedSites.isEmpty()) return emptyList()
        val normalized = revokedSites.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
        return card.referencedSites.map { it.lowercase() }.filter { it in normalized }.distinct()
    }
}

/** 最近使用栏与回收站的文件读写（纯函数部分可单独测试）。 */
internal object CardLibraryStorage {
    fun readRecent(file: File): List<RecentCard> = runCatching {
        if (!file.exists()) emptyList()
        else AppJson.decodeFromString(ListSerializer(RecentCard.serializer()), file.readText())
            .filter { it.cardId.isNotBlank() && it.content.isNotBlank() }
            .take(CardLibrary.MAX_RECENT)
    }.onFailure { error -> Logger.w("CardLibrary", "最近使用卡片恢复失败: ${error.message}") }
        .getOrDefault(emptyList())

    fun writeRecent(file: File, cards: List<RecentCard>) {
        AtomicFileStore.writeText(
            file,
            AppJson.encodeToString(ListSerializer(RecentCard.serializer()), cards.take(CardLibrary.MAX_RECENT)),
        )
    }

    fun readTrash(file: File): List<TrashedCard> = runCatching {
        if (!file.exists()) emptyList()
        else AppJson.decodeFromString(ListSerializer(TrashedCard.serializer()), file.readText())
            .filter { it.cardId.isNotBlank() }
            .take(CardLibrary.MAX_TRASH)
    }.onFailure { error -> Logger.w("CardLibrary", "回收站恢复失败: ${error.message}") }
        .getOrDefault(emptyList())

    fun writeTrash(file: File, cards: List<TrashedCard>) {
        AtomicFileStore.writeText(
            file,
            AppJson.encodeToString(ListSerializer(TrashedCard.serializer()), cards),
        )
    }

    fun trashPage(
        items: List<TrashedCard>,
        limit: Int,
        offset: Int,
        now: Long,
    ): List<TrashedCard> = items
        .filter { now - it.deletedAt <= CardLibrary.TRASH_RETENTION_MS }
        .drop(offset.coerceAtLeast(0))
        .take(limit.coerceIn(1, CardLibrary.TRASH_PAGE_SIZE))

    /** 恢复时重建的回收站条目：引用到已撤权站点的卡片不恢复它的旧状态（授权）。 */
    fun restoredEntry(entry: TrashedCard, revokedSites: Set<String>): TrashedCard {
        val recheck = TrashedCardPolicy.revokedReferences(entry, revokedSites)
        return entry.copy(state = if (recheck.isEmpty()) entry.state else null)
    }
}
