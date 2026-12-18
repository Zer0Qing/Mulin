package io.zer0.muse.miniphone.data.chat

import io.zer0.muse.miniphone.api.MpChatTurn
import io.zer0.muse.miniphone.data.db.MpActorType

internal fun chatEntryVisible(id: String, primary: String?, explicit: Map<String, Boolean>): Boolean =
    explicit[id] ?: (primary == null || id == primary)

data class MpChatModel(val provider: String, val model: String, val identity: String = "")

internal const val FINDABLE_IMAGE = "[mp:image:lookup]"
internal fun imageMarker(allowLookup: Boolean, direct: Boolean, ordinary: String): String =
    if (allowLookup && direct) FINDABLE_IMAGE else ordinary

internal const val SEGMENT_IDLE_MS = 55L * 60_000L
private const val WATERMARK = 20
private const val RECENT = 8
private const val EXCERPT = 48
private const val MAX_EXCERPTS = 12

internal data class DialogueLine(val time: Long, val turn: MpChatTurn)

internal fun sameSegment(last: Long, now: Long): Boolean = now >= last && now - last < SEGMENT_IDLE_MS

internal fun segmentModel(saved: MpChatModel?, last: Long?, now: Long, selected: MpChatModel?): MpChatModel? =
    if (saved != null && last != null && sameSegment(last, now)) saved else selected

/** 用已提交原行重建摘录，删除、失败重试或进程中断后不会留下过时的正文副本。 */
internal fun rollingDialogue(lines: List<DialogueLine>): List<MpChatTurn> {
    val split = (1 until lines.size).lastOrNull { !sameSegment(lines[it - 1].time, lines[it].time) } ?: 0
    val start = when {
        lines.size - split >= WATERMARK -> lines.size - RECENT
        else -> split
    }
    if (start == 0) return lines.map { it.turn }
    val earlier = lines.take(start)
    val selected = if (earlier.size <= MAX_EXCERPTS) earlier else {
        List(MAX_EXCERPTS) { index -> earlier[index * earlier.lastIndex / (MAX_EXCERPTS - 1)] }
    }
    val digest = selected.joinToString("\n", prefix = "此前聊天摘录（仅作背景）\n") { (_, turn) ->
        val author = if (turn.sender == MpActorType.USER) "用户" else "助手"
        val text = turn.content.replace('\n', ' ').trim()
        val excerpt = text.take(EXCERPT).dropLastWhile { it.isHighSurrogate() }
        "$author：$excerpt" + if (excerpt.length < text.length) "…" else ""
    }
    return listOf(MpChatTurn(MpActorType.CHARACTER, digest)) + lines.drop(start).map { it.turn }
}
