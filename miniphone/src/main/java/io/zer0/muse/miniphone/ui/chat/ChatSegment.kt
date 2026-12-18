package io.zer0.muse.miniphone.ui.chat

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import io.zer0.muse.miniphone.api.MiniPhoneHost
import io.zer0.muse.miniphone.api.MpChatTurn
import io.zer0.muse.miniphone.api.MpReplyEvent
import io.zer0.muse.miniphone.data.chat.DialogueLine
import io.zer0.muse.miniphone.data.chat.MpChatModel
import io.zer0.muse.miniphone.data.chat.rollingDialogue
import io.zer0.muse.miniphone.data.chat.sameSegment
import io.zer0.muse.miniphone.data.db.MpActorType
import io.zer0.muse.miniphone.data.db.MpMessageStatus
import io.zer0.muse.miniphone.data.db.MpMessageType
import io.zer0.muse.miniphone.data.db.dao.MpMessageDao
import io.zer0.muse.miniphone.data.db.dao.MpThreadDao
import io.zer0.muse.miniphone.data.db.entity.MpMessageEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.encoding.Base64

private fun digest(vararg parts: String): String {
    val hash = MessageDigest.getInstance("SHA-256")
    for (part in parts) {
        hash.update(part.length.toString().toByteArray())
        hash.update(':'.code.toByte())
        hash.update(part.toByteArray())
    }
    return Base64.encode(hash.digest())
}

internal fun MpMessageEntity.identity() = digest(threadId, characterId, id, createdAt.toString(), content)

private data class Receipt(val time: Long, val source: String, val binding: MpChatModel) {
    fun encode(): String {
        val fields = listOf(time.toString(), source, binding.provider, binding.model, binding.identity)
        return fields.joinToString(".") { Base64.encode(it.toByteArray()) } + "." + digest(*fields.toTypedArray())
    }

    companion object {
        fun decode(value: String): Receipt {
            val parts = value.split('.')
            check(parts.size == 6)
            val fields = parts.take(5).map { Base64.decode(it).decodeToString(throwOnInvalidSequence = true) }
            check(digest(*fields.toTypedArray()) == parts.last())
            check(fields.all { it.isNotBlank() })
            return Receipt(fields[0].toLong(), fields[1], MpChatModel(fields[2], fields[3], fields[4]))
        }
    }
}

internal class ChatSegment(
    private val messages: MpMessageDao,
    private val settings: DataStore<Preferences>,
    private val threads: MpThreadDao? = null,
) {
    suspend fun reply(
        host: MiniPhoneHost,
        thread: String,
        owner: String,
        target: String,
        retry: Boolean,
        verifyRound: suspend () -> Unit = {},
    ): Flow<MpReplyEvent> {
        val prefix = prefixOf(thread)
        val key = stringPreferencesKey(prefix + "row." + digest(target))
        val head = stringPreferencesKey(prefix + "head." + digest(owner))
        val row = current(thread, owner, target)
        val rows = messages.dialogue(thread, owner, target, row.createdAt)
        check(rows.firstOrNull() == row)
        val receipt = gate.withLock {
            check(current(thread, owner, target) == row)
            val snapshot = settings.data.first()
            if (retry) {
                // 恢复只能使用原行的凭据，旧版最后一次选择不能证明该行曾被授权。
                Receipt.decode(checkNotNull(snapshot[key])).also { check(it.source == row.identity()) }
            } else {
                check(snapshot[key] == null)
                val last = snapshot[head]?.let { name -> Receipt.decode(checkNotNull(snapshot[stringPreferencesKey(name)])) }
                val model = existingBinding(rows, snapshot, prefix, last) ?: checkNotNull(host.selectedChatModel())
                check(model.provider.isNotBlank() && model.model.isNotBlank() && model.identity.isNotBlank())
                val fresh = Receipt(row.createdAt, row.identity(), model)
                settings.edit { prefs ->
                    check(prefs[key] == null && prefs[head] == snapshot[head])
                    prefs[key] = fresh.encode()
                    if (last == null || last.time <= row.createdAt) prefs[head] = key.name
                }
                fresh
            }
        }
        val history = rollingDialogue(rows.asReversed().map { DialogueLine(it.createdAt, MpChatTurn(it.sender, it.content)) })
        val verify: suspend () -> Unit = {
            verifyRound()
            check(settings.data.first()[key] == receipt.encode())
            check(current(thread, owner, target) == row)
            check(messages.dialogue(thread, owner, target, row.createdAt) == rows)
        }
        val consumed = java.util.concurrent.atomic.AtomicBoolean()
        return flow {
            check(consumed.compareAndSet(false, true))
            check(activeRows.add(key.name))
            try {
                verify()
                emitAll(host.respondInSegment(owner, history, receipt.binding, retry, verify))
            } finally {
                activeRows.remove(key.name)
            }
        }
    }

    /** 段头只是定位提示。删除段头后，仍会发出的同段原文必须有唯一、可验证的归属。 */
    private fun existingBinding(
        rows: List<MpMessageEntity>,
        snapshot: Preferences,
        prefix: String,
        last: Receipt?,
    ): MpChatModel? {
        val target = rows.first()
        val bindings = mutableSetOf<MpChatModel>()
        var boundary = target.createdAt
        var hasContext = false
        for (line in rows.drop(1)) {
            if (!sameSegment(line.createdAt, boundary)) break
            check(line.threadId == target.threadId && line.characterId == target.characterId)
            boundary = line.createdAt
            if (line.status != MpMessageStatus.SENT) continue
            hasContext = true
            if (line.sender == MpActorType.USER) {
                val key = stringPreferencesKey(prefix + "row." + digest(line.id))
                val receipt = Receipt.decode(checkNotNull(snapshot[key]))
                check(receipt.source == line.identity() && receipt.time == line.createdAt)
                bindings.add(receipt.binding)
            }
        }
        if (last != null && sameSegment(last.time, target.createdAt)) bindings.add(last.binding)
        check(bindings.size <= 1 && (!hasContext || bindings.isNotEmpty()))
        return bindings.singleOrNull()
    }

    private suspend fun current(thread: String, owner: String, target: String): MpMessageEntity {
        threads?.let {
            val current = checkNotNull(it.getThread(thread))
            check(!current.isGroup && current.characterId == owner)
        }
        val row = checkNotNull(messages.getMessage(target))
        check(row.threadId == thread && row.characterId == owner && row.id == target)
        check(row.sender == MpActorType.USER && row.type == MpMessageType.TEXT && row.mediaUri == null)
        check(row.status == MpMessageStatus.SENDING)
        return row
    }

    companion object {
        private const val PREFIX = "chat.route.v2."
        private val gate = Mutex()
        private val activeRows = ConcurrentHashMap.newKeySet<String>()
        private fun prefixOf(thread: String) = PREFIX + digest(thread) + "."

        suspend fun erase(
            settings: DataStore<Preferences>?,
            thread: String? = null,
            target: String? = null,
            delete: suspend () -> Unit,
        ) = gate.withLock {
            // 先撤掉授权再删正文，跨存储中断也不能把旧授权带给同名新行。
            val prefix = thread?.let(::prefixOf) ?: PREFIX
            val legacy = thread?.let { "segment.${it.length}.$it." } ?: "segment."
            val row = target?.let { prefix + "row." + digest(it) }
            settings?.edit { prefs ->
                prefs.asMap().forEach { (key, value) ->
                    if (key.name.startsWith(legacy) || (key.name.startsWith(prefix) &&
                            (row == null || key.name == row || value == row))
                    ) {
                        prefs.remove(key)
                    }
                }
            }
            delete()
        }
    }
}
