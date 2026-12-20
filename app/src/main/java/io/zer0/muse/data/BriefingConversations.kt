package io.zer0.muse.data

import android.content.Context
import android.graphics.Bitmap
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.memory.runtime.ConversationMemoryAuthorization
import io.zer0.memory.space.MemorySpaceEntity
import io.zer0.memory.space.MemorySpaceRepository
import io.zer0.muse.data.assistant.AssistantOpeningOwner
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.assistant.openingOwner
import io.zer0.muse.data.chat.ConversationTree
import io.zer0.muse.data.chat.ConversationTreeSnapshotStore
import io.zer0.muse.data.proactive.FollowUpEvidence
import io.zer0.muse.data.proactive.ThoughtStatus
import io.zer0.muse.data.session.MessageEntity
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.schedule.withLiveStructure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.withContext
import org.koin.core.context.GlobalContext
import java.time.LocalDate
import java.time.ZoneId
import kotlin.uuid.Uuid

internal class BriefingConversations(
    private val settings: SettingsRepository,
    private val sessions: SessionRepository,
    private val assistants: AssistantRepository,
    private val trees: ConversationTreeSnapshotStore,
    private val spaceExists: suspend (String) -> Boolean = ::memorySpaceExists,
) {
    private val localEvidence = Ui107BriefingEvidence(settings, assistants, ::memorySourceExcerpt)

    private fun interestStore(): Ui107DailyInterests? =
        GlobalContext.getOrNull()?.getOrNull<Context>()?.let { Ui107DailyInterests.get(it) }

    data class Material(
        val source: BriefingSource,
        val assistantId: String,
        val assistantName: String,
        val text: String,
        val image: BriefingImageRef? = null,
        val observedAt: Long = 0,
        val topicId: String? = null,
        val contentFingerprint: String? = null,
        val searchTerms: List<String> = emptyList(),
        val local: BriefingLocalEvidence? = null,
    )

    data class ModelMaterial(val source: BriefingSource, val excerpt: String)

    sealed interface Content {
        data class Available(
            val excerpt: String,
            val image: Bitmap?,
            val article: BriefingArticle? = null,
            val eventAt: Long? = null,
            val sourceTitle: String? = null,
            val canRecordObservation: Boolean = false,
        ) : Content
        data object Unavailable : Content
    }

    suspend fun editorialCandidates(
        from: Long,
        until: Long,
        alreadyIncluded: Set<String>,
        now: Long,
    ): List<Material> {
        if (!settings.memoryEnabledFlow.first()) return emptyList()
        val space = settings.currentSpaceIdFlow.first()
        val interests = interestStore()?.snapshot() ?: Ui107DailyInterestState()
        val eligible = mutableListOf<RankedMaterial>()
        val seen = mutableSetOf<Pair<String, String>>()
        val candidates = sessions.getBriefingSourceCandidates(from, until)
        for (message in candidates) {
            if (eligible.size >= MAX_CANDIDATES) break
            if (message.id in alreadyIncluded || !briefingEditorialSourceAllowed(message.content)) continue
            val session = sessions.getSessionById(message.sessionId) ?: continue
            val assistant = assistants.getById(session.assistantId) ?: continue
            if (!assistant.enabled || !assistant.memoryEnabled) continue
            if (settings.dailyBriefingIsReduced(space, assistant.id, followUp = false, now = now)) continue
            val source = BriefingSource(session.id, message.id, space, briefingDigest(message.content))
            if (source.versionKey() in alreadyIncluded || source.editorialSkipKey() in alreadyIncluded) continue
            val live = authorizedMessage(source, assistant.id, space) ?: continue
            val text = live.excerpt()
            val correction = text.isBriefingClarification()
            val fingerprint = text.ifBlank { live.id }.briefingFingerprint()
            if (fingerprintKey(assistant.id, fingerprint) in alreadyIncluded || (assistant.id to fingerprint) in seen) continue
            if (supersededBySelectedTurn(source, text)) continue
            val profile = interests.profile(space, assistant.id)
            if (interests.failed) continue
            val matched = profile.match(live.content)
            if (matched.any { it.blocked || it.id in profile.removedIds || it.reducedUntil > now }) continue
            val topic = matched.firstOrNull()?.takeIf { profile.enabled }
            if (!briefingEditorialIsRecent(live.createdAt, now, followed = topic != null)) continue
            val inferred = text.ifBlank { live.id }.inferredBriefingTopic()
            if (inferred in profile.removedIds || profile.topic(inferred)?.blocked == true ||
                (profile.topic(inferred)?.reducedUntil ?: 0L) > now
            ) continue
            val topicId = (topic?.id ?: inferred).takeIf { profile.enabled }
            if (topicId != null && !correction && topicDayKey(assistant.id, topicId) in alreadyIncluded) continue
            val image = findImage(live)
            val searchTerms = (topic?.keywords.orEmpty() + topic?.name.orEmpty() + text.briefingSearchTerms())
                .filter { it.isNotBlank() && !it.isSensitiveBriefingText() }
                .sortedByDescending { text.contains(it, ignoreCase = true) }.distinct().take(6)
            val item = Material(source, assistant.id, assistant.name, text, image, live.createdAt, topicId, fingerprint, searchTerms)
            val contextualCorrection = correction && modelMaterials(item).isNotEmpty()
            if (!text.isBriefingTopic() && !contextualCorrection) continue
            seen += assistant.id to fingerprint
            val ageInHours = (now - live.createdAt) / 3_600_000L
            val priority = when {
                contextualCorrection -> 320L
                topic != null -> 250L
                else -> 170L
            }
            eligible += RankedMaterial(item, priority - ageInHours)
        }
        val chosen = eligible.sortedByDescending(RankedMaterial::priority).distinctBy {
            it.value.assistantId to (it.value.topicId ?: it.value.source.messageId)
        }
        val results = mutableListOf<Material>()
        for (choice in chosen) {
            val material = withLocalEvidence(choice.value, alreadyIncluded)
            val completed = material.topicId?.let { completedTopicKey(material.assistantId, it) in alreadyIncluded } == true
            if (!completed || material.local != null || material.text.isBriefingClarification()) results += material
        }
        return results
    }

    private data class RankedMaterial(val value: Material, val priority: Long)

    private suspend fun withLocalEvidence(material: Material, alreadyIncluded: Set<String>): Material {
        if (material.topicId == null || material.text.isBriefingClarification() || material.searchTerms.isEmpty()) return material
        return try {
            val ref = localEvidence.find(material) ?: return material
            if (fingerprintKey(material.assistantId, ref.digest) in alreadyIncluded) return material
            val excerpt = localEvidence.resolve(ref, material.source, material.assistantId) ?: return material
            if (material.text.briefingFingerprint() == excerpt.excerpt.briefingFingerprint()) return material
            material.copy(local = ref)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Logger.w("DailyBriefing", "Could not retrieve optional local evidence (${error.javaClass.simpleName})")
            material
        }
    }

    private suspend fun supersededBySelectedTurn(source: BriefingSource, text: String): Boolean {
        val selected = selectedMessages(source.sessionId).filter { it.role == MessageRole.USER }
        val index = selected.indexOfFirst { it.id.toString() == source.messageId }
        if (index < 0) return true
        return briefingSuperseded(text, selected.drop(index + 1).take(MAX_CANDIDATES).map { it.content })
    }

    suspend fun currentMaterial(material: Material): Material? {
        val source = material.source
        val live = authorizedMessage(source, material.assistantId, source.spaceId) ?: return null
        val image = findImage(live)
        val current = authorizedMessage(source, material.assistantId, source.spaceId) ?: return null
        val retainedImage = image.takeIf { live.imageBase64Json == current.imageBase64Json }
        val text = current.excerpt()
        if (material.topicId != null && !topicIsAuthorized(material.topicId, source, material.assistantId, current, forSelection = true)) {
            return null
        }
        return material.copy(text = text, image = retainedImage, observedAt = current.createdAt).takeIf {
            text.isNotEmpty() || retainedImage != null
        }
    }

    suspend fun modelMaterials(material: Material): List<ModelMaterial> {
        val source = material.source
        val assistantId = material.assistantId
        val message = authorizedMessage(source, assistantId, source.spaceId) ?: return emptyList()
        if (settings.dailyBriefingIsReduced(source.spaceId, assistantId, followUp = false, now = System.currentTimeMillis())) {
            return emptyList()
        }
        if (!briefingEditorialSourceAllowed(message.content) || !briefingModelTextAllowed(message.content) ||
            !topicIsAuthorized(material.topicId, source, assistantId, message, forSelection = true)
        ) return emptyList()
        val excerpt = message.excerpt()
        val primary = ModelMaterial(source, excerpt)
        if (!excerpt.isBriefingClarification()) {
            return if (excerpt.isBriefingTopic()) listOf(primary) else emptyList()
        }

        // A correction can refer to the preceding turn, but only within the selected branch.
        val selectedUsers = selectedMessages(source.sessionId).filter { it.role == MessageRole.USER }
        val index = selectedUsers.indexOfFirst { it.id.toString() == source.messageId }
        val previous = selectedUsers.getOrNull(index - 1) ?: return emptyList()
        val age = message.createdAt - previous.createdAt
        if (age !in 0..MAX_CONTEXT_AGE_MS) return emptyList()
        val original = sessions.getMessageById(previous.id.toString()) ?: return emptyList()
        val previousSource = source.copy(messageId = original.id, contentDigest = briefingDigest(original.content))
        val supporting = authorizedMessage(previousSource, assistantId, source.spaceId) ?: return emptyList()
        if (!briefingEditorialSourceAllowed(supporting.content) || !briefingModelTextAllowed(supporting.content) ||
            !supporting.excerpt().isBriefingTopic() ||
            !briefingTopicAllowed(null, previousSource, assistantId, supporting, forSelection = true)
        ) return emptyList()
        return listOf(primary, ModelMaterial(previousSource, supporting.excerpt()))
    }

    private suspend fun findImage(message: MessageEntity): BriefingImageRef? {
        if (!message.imageBase64Json.contains("file://")) return null
        return withContext(Dispatchers.IO) {
            sessions.briefingImages.first(message.id, message.imageBase64Json)
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeContent(entry: DailyBriefingRecord, includeImage: Boolean): Flow<Content?> {
        val policy = combine(
            settings.memoryEnabledFlow,
            settings.memoryPolicyChangedAtFlow,
            settings.currentSpaceIdFlow,
            settings.currentSpaceChangedAtFlow,
        ) { _, _, _, _ -> Unit }
        val storage = ProcessWriteGate.restoreChanges.flatMapLatest {
            if (ProcessWriteGate.restoring) {
                flowOf(Unit)
            } else {
                sessions.observeBriefingSourceChanges().map { }.catch { error ->
                    Logger.w("DailyBriefing", "Could not observe briefing source changes", error)
                    emit(Unit)
                }
            }
        }
        val ref = entry.article?.localEvidence
        val assistant = entry.assistantId
        val space = entry.source?.spaceId
        val interestChanges = if (assistant != null && space != null) {
            interestStore()?.state?.map { it.profile(space, assistant) }?.distinctUntilChanged()?.map { } ?: flowOf(Unit)
        } else flowOf(Unit)
        val localChanges = if (ref != null && assistant != null) localEvidence.changes(ref, assistant) else flowOf(Unit)
        val expiryChanges = flow {
            val expiry = (ref as? BriefingLocalEvidence.Memory)?.expiresAt ?: return@flow
            delay((expiry - System.currentTimeMillis()).coerceAtLeast(0))
            emit(Unit)
        }
        val changes = merge(storage, trees.briefingSelectionChanges.map { }, policy, interestChanges, localChanges, expiryChanges)
        val messageId = entry.source?.messageId
        val watched = if (includeImage && entry.image != null && messageId != null) {
            val files = ProcessWriteGate.restoreChanges.flatMapLatest {
                if (ProcessWriteGate.restoring) flowOf(Unit) else sessions.briefingImages.changes(messageId)
            }
            merge(changes, files)
        } else {
            changes
        }
        return watched.transformLatest {
            emit(null)
            val resolved = try {
                resolveContent(entry, includeImage)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Logger.w("DailyBriefing", "Could not validate the briefing source", error)
                Content.Unavailable
            }
            emit(resolved)
        }
    }

    suspend fun canOpenSource(entry: DailyBriefingRecord): Boolean {
        val source = entry.source ?: return false
        val assistantId = entry.assistantId ?: return false
        val message = authorizedMessage(source, assistantId, source.spaceId) ?: return false
        return entryIsAuthorized(entry, source, assistantId, message)
    }

    private suspend fun entryIsAuthorized(
        entry: DailyBriefingRecord,
        source: BriefingSource,
        assistantId: String,
        message: MessageEntity,
    ): Boolean {
        if (entry.kind == BriefingKind.CONTENT && message.content.isNotBlank() &&
            !briefingEditorialSourceAllowed(message.content)
        ) return false
        if (entry.topicId != null && !topicIsAuthorized(entry.topicId, source, assistantId, message)) return false
        if (entry.isFollowUp && (message.content.isBriefingEditorialNoise() || supersededBySelectedTurn(source, message.content))) {
            return false
        }
        val article = entry.article ?: return true
        return articleIsAuthorized(article, source, assistantId)
    }

    private suspend fun articleIsAuthorized(article: BriefingArticle, source: BriefingSource, assistantId: String): Boolean {
        if (!article.isValidFor(source)) return false
        if (article.supportingSources.any { !articleInputIsAuthorized(it, assistantId, topicId = null) }) return false
        val input = article.editorial?.selectionContext
        if (input != null && !articleInputIsAuthorized(input.source, assistantId, input.topicId)) return false
        val local = article.localEvidence
        return local == null || localEvidence.resolve(local, source, assistantId) != null
    }

    private suspend fun articleInputIsAuthorized(source: BriefingSource, assistantId: String, topicId: String?): Boolean {
        val message = authorizedMessage(source, assistantId, source.spaceId) ?: return false
        return briefingEditorialSourceAllowed(message.content) && briefingTopicAllowed(topicId, source, assistantId, message)
    }

    private suspend fun topicIsAuthorized(
        topicId: String?,
        source: BriefingSource,
        assistantId: String,
        message: MessageEntity,
        forSelection: Boolean = false,
    ): Boolean = briefingTopicAllowed(topicId, source, assistantId, message, forSelection) &&
        (topicId == null || (!message.content.isSensitiveBriefingText() && !supersededBySelectedTurn(source, message.content)))

    private suspend fun briefingTopicAllowed(
        topicId: String?,
        source: BriefingSource,
        assistantId: String,
        message: MessageEntity,
        forSelection: Boolean = false,
    ): Boolean {
        val interests = interestStore()?.snapshot() ?: Ui107DailyInterestState()
        if (interests.failed) return false
        val profile = interests.profile(source.spaceId, assistantId)
        val matched = profile.match(message.content)
        val now = System.currentTimeMillis()
        if (matched.any { it.blocked || it.id in profile.removedIds || (forSelection && it.reducedUntil > now) }) return false
        if (topicId == null) return true
        if (!profile.allows(topicId) || (forSelection && (profile.topic(topicId)?.reducedUntil ?: 0L) > now)) return false
        if (!topicId.startsWith("inferred:") && matched.none { it.id == topicId }) return false
        return true
    }

    suspend fun resolveLocalEvidence(entry: DailyBriefingRecord): BriefingLocalEvidenceContent? {
        val source = entry.source ?: return null
        val assistantId = entry.assistantId ?: return null
        val ref = entry.article?.localEvidence ?: return null
        if (!canOpenSource(entry)) return null
        val content = localEvidence.resolve(ref, source, assistantId) ?: return null
        return content.takeIf { canOpenSource(entry) }
    }

    suspend fun canRecordUi107Observation(entry: DailyBriefingRecord): Boolean {
        val source = entry.source ?: return false
        val assistantId = entry.assistantId ?: return false
        val message = authorizedMessage(source, assistantId, source.spaceId) ?: return false
        return !entry.isFollowUp && matchesUi107Observation(message.content) &&
            entryIsAuthorized(entry, source, assistantId, message) &&
            (entry.topicId != null || topicIsAuthorized(null, source, assistantId, message)) &&
            authorizedMessage(source, assistantId, source.spaceId) != null
    }

    suspend fun canPreviewImage(entry: DailyBriefingRecord): Boolean =
        (resolveContent(entry, includeImage = true) as? Content.Available)?.image != null

    private suspend fun resolveContent(entry: DailyBriefingRecord, includeImage: Boolean): Content {
        val source = entry.source ?: return Content.Unavailable
        val assistant = entry.assistantId ?: return Content.Unavailable
        val message = authorizedMessage(source, assistant, source.spaceId) ?: return Content.Unavailable
        if (!entryIsAuthorized(entry, source, assistant, message)) return Content.Unavailable
        val image = entry.image?.takeIf { includeImage }
        val bitmap = image?.let {
            withContext(Dispatchers.IO) { sessions.briefingImages.load(message.id, message.imageBase64Json, it) }
        }
        val eventAt = eventAt(entry, source, assistant)
        val sourceTitle = sessions.getSessionById(source.sessionId)?.title?.trim()?.takeIf(String::isNotBlank)
        val current = authorizedMessage(source, assistant, source.spaceId) ?: return Content.Unavailable
        if (!entryIsAuthorized(entry, source, assistant, current)) return Content.Unavailable
        val storedArticle = entry.article
        val article = if (storedArticle?.liveStructure == true) {
            val context = GlobalContext.getOrNull()?.getOrNull<Context>() ?: return Content.Unavailable
            val evidenceRef = storedArticle.localEvidence
            val evidence = if (evidenceRef == null) null else {
                localEvidence.resolve(evidenceRef, source, assistant) ?: return Content.Unavailable
            }
            if (authorizedMessage(source, assistant, source.spaceId) == null ||
                !entryIsAuthorized(entry, source, assistant, current)
            ) return Content.Unavailable
            storedArticle.withLiveStructure(context, current.content, evidence)
        } else storedArticle
        return Content.Available(
            excerpt = current.excerpt(),
            image = bitmap.takeIf { current.imageBase64Json == message.imageBase64Json },
            article = article,
            eventAt = eventAt,
            sourceTitle = sourceTitle,
            canRecordObservation = !entry.isFollowUp && matchesUi107Observation(current.content) &&
                (entry.topicId != null || topicIsAuthorized(null, source, assistant, current)),
        )
    }

    private suspend fun eventAt(entry: DailyBriefingRecord, source: BriefingSource, assistantId: String): Long? {
        val id = entry.followUpId ?: return null
        val thought = sessions.getBriefingFollowUp(id) ?: return null
        val evidence = FollowUpEvidence.fromSourceRef(thought.sourceRef) ?: return null
        if (thought.assistantId != assistantId || evidence.source != source || thought.statusEnum() == ThoughtStatus.DROPPED) return null
        val date = when (entry.kind) {
            BriefingKind.BEFORE_EVENT -> evidence.eventStart.takeIf { evidence.stage == "before" }
            BriefingKind.AFTER_EVENT -> evidence.eventEnd.takeIf { evidence.stage == "after" }
            BriefingKind.CONTENT, null -> null
        } ?: return null
        return runCatching { LocalDate.parse(date).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli() }
            .onFailure { Logger.w("DailyBriefing", "Could not read the follow-up date", it) }
            .getOrNull()
    }

    // Before seeding there is no target session. Once resolved its owner must still match.
    internal suspend fun promptTargetCurrent(owner: AssistantOpeningOwner, sessionId: String?): Boolean {
        if (sessionId != null && sessions.getSearchConversation(sessionId)?.assistantId != owner.id) return false
        val assistant = assistants.getById(owner.id) ?: return false
        return assistant.enabled && assistant.openingOwner == owner
    }

    suspend fun continueWith(
        entry: DailyBriefingRecord,
        assistantId: String,
        title: String,
        canSeed: (suspend () -> Boolean)? = null,
    ): String? {
        if (canSeed != null && !canSeed()) return null
        if (entry.source != null) {
            return entry.source.sessionId.takeIf { assistantId == entry.assistantId && canOpenSource(entry) }
        }
        if (!settings.hasDailyBriefingContent(entry)) return null
        val sessionId = entry.continuationId(assistantId)
        val saved = sessions.openBriefingConversation(
            sessionId,
            assistantId,
            title,
            UIMessage(
                id = Uuid.parse(briefingSeedId(sessionId)),
                role = MessageRole.ASSISTANT,
                content = entry.text,
                createdAt = System.currentTimeMillis(),
            ),
            canSeed = canSeed,
        )
        if (canSeed != null && !canSeed()) return null
        if (saved) settings.saveBriefingContinuation(sessionId, entry.id)
        return sessionId.takeIf { saved }
    }

    /**
     * 为公开的今日拾光内容新建一条独立空白会话，返回新会话 id；不满足条件时返回 null。
     *
     * 只校验：当前未处于恢复写入窗口；[spaceId] 是当前空间且存在；[assistantId] 存在并已启用；
     * 标题去除首尾空白后非空（超长截断到 [MAX_DISCUSSION_TITLE]）。不要求个人记忆启用，
     * 不写入任何消息或 [BriefingSource]，不读写已有会话、草稿与简报映射。
     */
    internal suspend fun discussionSession(spaceId: String, assistantId: String, title: String): String? {
        val confirmedTitle = title.trim().take(MAX_DISCUSSION_TITLE)
        if (confirmedTitle.isEmpty() || ProcessWriteGate.restoring) return null
        if (settings.currentSpaceIdFlow.first() != spaceId || !spaceExists(spaceId)) return null
        val assistant = assistants.getById(assistantId) ?: return null
        if (!assistant.enabled) return null
        return try {
            val sessionId = sessions.createSession(assistantId = assistant.id)
            sessions.renameSession(sessionId, confirmedTitle)
            sessionId
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Logger.w("DailyBriefing", "Could not create the discussion conversation (${error.javaClass.simpleName})")
            null
        }
    }

    suspend fun suggestionFor(entry: DailyBriefingRecord, sessionId: String): String? {
        if (entry.source?.sessionId != sessionId || !canOpenSource(entry)) return null
        return entry.article?.suggestion
    }

    suspend fun isDeletedContinuation(entry: DailyBriefingRecord, assistantId: String): Boolean =
        entry.source == null && sessions.getSessionById(entry.continuationId(assistantId))?.deletedAt != null

    suspend fun sourceExcerpt(source: BriefingSource, assistantId: String, spaceId: String): String? =
        authorizedMessage(source, assistantId, spaceId)?.excerpt()?.takeIf { it.isNotEmpty() }

    private suspend fun memorySourceExcerpt(source: BriefingSource, assistantId: String, spaceId: String): String? {
        val excerpt = sourceExcerpt(source, assistantId, spaceId) ?: return null
        return excerpt.takeUnless { supersededBySelectedTurn(source, it) }
    }

    private suspend fun authorizedMessage(source: BriefingSource, assistantId: String, spaceId: String): MessageEntity? {
        if (ProcessWriteGate.restoring || source.spaceId != spaceId || settings.currentSpaceIdFlow.first() != spaceId ||
            !settings.memoryEnabledFlow.first()
        ) {
            return null
        }
        val ticket = ConversationMemoryAuthorization.capture(assistantId, source.sessionId) ?: return null
        val assistant = assistants.getById(assistantId)
        if (assistant?.enabled != true || !assistant.memoryEnabled) return null
        val session = sessions.getSessionById(source.sessionId) ?: return null
        if (session.deletedAt != null || session.ignoreMemory || session.assistantId != assistantId ||
            session.externalA2aSession || session.isMiniPhone
        ) {
            return null
        }
        val authorizedSince = maxOf(
            settings.memoryPolicyChangedAtFlow.first(),
            assistant.memoryPolicyChangedAt,
            session.memoryPolicyChangedAt,
            settings.currentSpaceChangedAtFlow.first(),
        )
        val message = sessions.getMessageById(source.messageId) ?: return null
        if (!message.matches(source) || message.createdAt <= authorizedSince || !isSelected(message)) return null
        if (ProcessWriteGate.restoring || !ticket.isCurrent() || settings.currentSpaceIdFlow.first() != spaceId) return null
        return message
    }

    private suspend fun isSelected(message: MessageEntity): Boolean =
        selectedMessages(message.sessionId).any { it.role == MessageRole.USER && it.id.toString() == message.id }

    private suspend fun selectedMessages(sessionId: String): List<UIMessage> =
        ConversationTree.build(sessions.getBriefingTreeMessages(sessionId), trees.load(sessionId)).displayMessages

    private fun MessageEntity.excerpt(): String = content.trim().take(MAX_EXCERPT)

    private fun MessageEntity.matches(source: BriefingSource): Boolean =
        sessionId == source.sessionId && deletedAt == null && role == MessageRole.USER.name &&
            briefingDigest(content) == source.contentDigest

    companion object {
        private const val MAX_CANDIDATES = 8
        private const val MAX_EXCERPT = 180
        private const val MAX_CONTEXT_AGE_MS = 30 * 60 * 1000L
        private const val MAX_DISCUSSION_TITLE = 160
    }
}

/** 默认空间随首次启动创建，始终可用；其余空间以记忆空间表为准。 */
internal suspend fun memorySpaceExists(spaceId: String): Boolean =
    spaceId == MemorySpaceEntity.DEFAULT_SPACE_ID ||
        GlobalContext.getOrNull()?.getOrNull<MemorySpaceRepository>()?.getSpace(spaceId) != null

internal fun briefingSeedId(sessionId: String): String = DailyBriefingRecord.stableUuid("briefing-seed:$sessionId")

internal fun briefingDigest(content: String): String = io.zer0.common.Hashing.sha256Hex(content)

internal fun topicDayKey(assistantId: String, topicId: String): String = "topic:$assistantId:$topicId"

internal fun fingerprintKey(assistantId: String, fingerprint: String): String = "fingerprint:$assistantId:$fingerprint"


internal fun BriefingSource.versionKey(): String = "source:$sessionId:$messageId:$contentDigest"


internal fun completedTopicKey(assistantId: String, topicId: String): String = "completed:$assistantId:$topicId"


internal fun BriefingSource.editorialSkipKey(): String =
    briefingDigest("$spaceId\u0000" + versionKey())

internal fun briefingEditorialIsRecent(observedAt: Long, now: Long, followed: Boolean): Boolean {
    val maxAge = if (followed) 7 * 24 * 60 * 60 * 1000L else 48 * 60 * 60 * 1000L
    return observedAt <= now && now - observedAt in 0..maxAge
}
