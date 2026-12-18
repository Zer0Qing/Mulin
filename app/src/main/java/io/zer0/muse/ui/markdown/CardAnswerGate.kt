package io.zer0.muse.ui.markdown

/**
 * 点击卡片时冻结的回答来源。
 *
 * @property cardId 卡片身份（聊天场景为承载它的消息 id）。
 * @property cardRevision 点击那一刻卡片数据的版本（[io.zer0.muse.data.card.CardDataStore] 的 revision）。
 * @property sourceSessionId 卡片所属会话；切会话后操作只回这个会话。
 * @property eventId 一次性事件号，同一事件只放行一次。
 */
data class CardAnswerOrigin(
    val cardId: String,
    val cardRevision: Long,
    val sourceSessionId: String?,
    val eventId: Long,
) {
    init {
        require(cardId.isNotBlank()) { "cardId must not be blank" }
        require(eventId > 0L) { "eventId must be positive" }
    }
}

/** 接收卡片回答时的现场：目标卡片、它此刻的数据版本、当前会话与读写状态。 */
data class CardAnswerTarget(
    val cardId: String?,
    val cardRevision: Long,
    val sessionId: String?,
    /** 页面处于只读态（多选、预览等）：不允许把回答发出去。 */
    val readOnly: Boolean = false,
    /** 宿主暂时禁用交互（恢复中、上下文切换中）：不允许把回答发出去。 */
    val disabled: Boolean = false,
)

/** 回答被拒绝的原因。 */
enum class CardAnswerReject {
    /** 目标不是点击时那张卡（例如同名的另一张卡）。 */
    CARD_CHANGED,

    /** 目标卡片的数据版本已经变了，旧回答不能改新状态。 */
    VERSION_CHANGED,

    /** 同一个一次性事件号已经放行过。 */
    DUPLICATE_EVENT,

    /** 卡片页面只读，交互结果不能回传成消息。 */
    READ_ONLY,

    /** 宿主当前禁用交互。 */
    DISABLED,

    /** 来源卡片已无法确认（数据版本读不到）。 */
    SOURCE_INVALID,
}

/** 卡片回答的放行结论。 */
sealed interface CardAnswerVerdict {
    /** 目标与冻结来源一致，可落到原卡片。 */
    data object Deliver : CardAnswerVerdict

    /** 当前已切到别的会话：操作只回原会话，不落进当前会话。 */
    data class ReturnToOrigin(val sessionId: String) : CardAnswerVerdict

    /** 身份、版本或事件号对不上：拒绝，不修改任何卡片。 */
    data class Reject(val reason: CardAnswerReject) : CardAnswerVerdict
}

/**
 * 卡片回答闸门：按点击时冻结的身份、版本、来源会话和一次性事件号决定放行。
 *
 * 事件号账本有界（按最近使用淘汰），不会随长会话无限增长。
 */
class CardAnswerGate(private val maxEvents: Int = DEFAULT_MAX_EVENTS) {

    private val seenEvents = object : LinkedHashMap<Long, Unit>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Unit>?): Boolean =
            size > maxEvents.coerceAtLeast(1)
    }

    @Synchronized
    fun admit(origin: CardAnswerOrigin, target: CardAnswerTarget): CardAnswerVerdict {
        if (target.readOnly) {
            return CardAnswerVerdict.Reject(CardAnswerReject.READ_ONLY)
        }
        if (target.disabled) {
            return CardAnswerVerdict.Reject(CardAnswerReject.DISABLED)
        }
        val source = origin.sourceSessionId
        if (target.sessionId != null && source != null && target.sessionId != source) {
            return CardAnswerVerdict.ReturnToOrigin(source)
        }
        if (target.cardId != origin.cardId) {
            return CardAnswerVerdict.Reject(CardAnswerReject.CARD_CHANGED)
        }
        if (target.cardRevision != origin.cardRevision) {
            return CardAnswerVerdict.Reject(CardAnswerReject.VERSION_CHANGED)
        }
        if (seenEvents.containsKey(origin.eventId)) {
            return CardAnswerVerdict.Reject(CardAnswerReject.DUPLICATE_EVENT)
        }
        seenEvents[origin.eventId] = Unit
        return CardAnswerVerdict.Deliver
    }

    companion object {
        const val DEFAULT_MAX_EVENTS = 128
    }
}

/**
 * 群聊、中枢 Spaces 等非单聊入口在实际发送前的统一放行。
 *
 * 与单聊共用同一闸门：来源会话、卡片身份、数据版本、一次性事件号之外，
 * 还先核对只读、禁用与来源是否仍可确认；任何拒绝都不消耗事件号，
 * 用户回到可交互状态后同一次点击仍可重新提交。
 */
internal fun admitCardAnswerDelivery(
    gate: CardAnswerGate,
    origin: CardAnswerOrigin,
    targetCardId: String?,
    liveRevision: Long,
    sessionId: String?,
    readOnly: Boolean = false,
    disabled: Boolean = false,
): CardAnswerVerdict {
    if (readOnly) return CardAnswerVerdict.Reject(CardAnswerReject.READ_ONLY)
    if (disabled) return CardAnswerVerdict.Reject(CardAnswerReject.DISABLED)
    if (targetCardId.isNullOrBlank() || sessionId.isNullOrBlank() || origin.sourceSessionId.isNullOrBlank()) {
        return CardAnswerVerdict.Reject(CardAnswerReject.SOURCE_INVALID)
    }
    return gate.admit(
        origin,
        CardAnswerTarget(
            cardId = targetCardId,
            cardRevision = liveRevision,
            sessionId = sessionId,
        ),
    )
}

/**
 * 卡片回答被拒绝时给用户看的文案资源；放行（[CardAnswerVerdict.Deliver]）返回 0。
 *
 * 群聊、中枢 Spaces 与单聊共用同一套拒绝原因，避免各入口只留日志不给反馈。
 */
internal fun cardAnswerRejectMessageRes(verdict: CardAnswerVerdict): Int = when (verdict) {
    CardAnswerVerdict.Deliver -> 0
    is CardAnswerVerdict.ReturnToOrigin -> io.zer0.muse.R.string.card_answer_return_to_origin
    is CardAnswerVerdict.Reject -> io.zer0.muse.R.string.card_answer_stale
}
