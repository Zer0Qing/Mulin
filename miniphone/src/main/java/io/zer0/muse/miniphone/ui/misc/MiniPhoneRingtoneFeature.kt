package io.zer0.muse.miniphone.ui.misc

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.core.net.toUri
import io.zer0.common.Logger
import io.zer0.muse.miniphone.api.MpCharacter
import io.zer0.muse.miniphone.data.db.MiniPhoneDb
import io.zer0.muse.miniphone.data.misc.MpRingtoneStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject

@Composable
internal fun MiniPhoneRingtoneFeature(characters: List<MpCharacter>, onBack: () -> Unit) {
    val db = koinInject<MiniPhoneDb>()
    val context = LocalContext.current.applicationContext
    val store = remember(db) { MpRingtoneStore(db) }
    val grants = remember(store, context) { RingtoneGrants(context, store) }
    MiniPhoneRingtoneScreen(
        ringtonesFor = store::observeFor,
        characters = characters,
        onAdd = grants::save,
        onDelete = grants::delete,
        onBack = onBack,
    )
}

/** 只在确认添加时持久授权，已有的应用级授权不归铃声页释放。 */
internal class RingtoneGrants(context: Context, private val store: MpRingtoneStore) {
    private val resolver = context.contentResolver
    private val owned = context.getSharedPreferences("mp_ringtone_grants", Context.MODE_PRIVATE)

    suspend fun save(characterId: String, name: String, uri: String, kind: String) {
        val key = uri.trim()
        val source = key.toUri()
        withContext(Dispatchers.IO) {
            lock.withLock {
                if (source.scheme == "content" && resolver.persistedUriPermissions.none { it.uri == source && it.isReadPermission }) {
                    resolver.takePersistableUriPermission(source, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    owned.edit().putBoolean(key, true).apply()
                }
                try {
                    checkNotNull(store.add(characterId = characterId, name = name, uri = key, kind = kind))
                } finally {
                    withContext(NonCancellable) { releaseUnused(key) }
                }
            }
        }
    }

    suspend fun delete(id: String) {
        withContext(Dispatchers.IO) {
            lock.withLock {
                val key = store.observeAll().first().firstOrNull { it.id == id }?.uri ?: return@withLock
                store.delete(id)
                withContext(NonCancellable) { releaseUnused(key) }
            }
        }
    }

    private suspend fun releaseUnused(key: String) {
        if (!owned.getBoolean(key, false) || store.observeAll().first().any { it.uri == key }) return
        try {
            resolver.releasePersistableUriPermission(key.toUri(), Intent.FLAG_GRANT_READ_URI_PERMISSION)
            owned.edit().remove(key).apply()
        } catch (error: SecurityException) {
            Logger.w("MiniPhoneRingtone", "铃声授权已不可用", error)
        }
    }

    private companion object {
        val lock = Mutex()
    }
}
