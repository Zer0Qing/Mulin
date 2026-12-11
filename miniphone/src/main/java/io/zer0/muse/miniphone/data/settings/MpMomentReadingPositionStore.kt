package io.zer0.muse.miniphone.data.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.first

/** 时间线阅读位置:列表首条可见项的下标与像素偏移。 */
data class MpMomentReadingPosition(
    val index: Int,
    val offset: Int,
)

/**
 * 朋友圈阅读位置存储。
 *
 * 按「读者 + 模式」分开存:本机用户看全部动态与看自己的朋友圈各有一份位置;
 * 以后按角色打开时间线时,用角色 id 作 readerId 即可各自恢复,不会互相覆盖。
 */
interface MpMomentReadingPositionStore {
    suspend fun load(readerId: String, onlyMine: Boolean): MpMomentReadingPosition?

    suspend fun save(readerId: String, onlyMine: Boolean, position: MpMomentReadingPosition)

    suspend fun clear(readerId: String, onlyMine: Boolean)

    companion object {
        /** 测试替身与没有存储需求的宿主可以用的空实现。 */
        val None: MpMomentReadingPositionStore = object : MpMomentReadingPositionStore {
            override suspend fun load(readerId: String, onlyMine: Boolean): MpMomentReadingPosition? = null

            override suspend fun save(readerId: String, onlyMine: Boolean, position: MpMomentReadingPosition) = Unit

            override suspend fun clear(readerId: String, onlyMine: Boolean) = Unit
        }
    }
}

/** 取模块内设置里的一份阅读位置存储;与其它小手机设置共用同一个 DataStore 文件。 */
fun miniPhoneReadingPositionStore(context: Context): MpMomentReadingPositionStore =
    DataStoreMpMomentReadingPositionStore(context.applicationContext.miniPhoneSettingsDataStore)

internal class DataStoreMpMomentReadingPositionStore(
    private val dataStore: DataStore<Preferences>,
) : MpMomentReadingPositionStore {

    override suspend fun load(readerId: String, onlyMine: Boolean): MpMomentReadingPosition? =
        dataStore.data.first()[keyOf(readerId, onlyMine)]?.let(::parse)

    /** 存储格式是 "index:offset"；任何一段解析失败都当作"没有记录"，不猜测位置。 */
    @Suppress("ReturnCount")
    private fun parse(raw: String): MpMomentReadingPosition? {
        val separator = raw.indexOf(KEY_SEPARATOR)
        if (separator <= 0 || separator == raw.lastIndex) return null
        val index = raw.substring(0, separator).toIntOrNull() ?: return null
        val offset = raw.substring(separator + 1).toIntOrNull() ?: return null
        if (index < 0 || offset < 0) return null
        return MpMomentReadingPosition(index = index, offset = offset)
    }

    override suspend fun save(readerId: String, onlyMine: Boolean, position: MpMomentReadingPosition) {
        if (position.index < 0 || position.offset < 0) return
        dataStore.edit { prefs ->
            prefs[keyOf(readerId, onlyMine)] = "${position.index}$KEY_SEPARATOR${position.offset}"
        }
    }

    override suspend fun clear(readerId: String, onlyMine: Boolean) {
        dataStore.edit { prefs -> prefs.remove(keyOf(readerId, onlyMine)) }
    }

    private fun keyOf(readerId: String, onlyMine: Boolean): Preferences.Key<String> =
        stringPreferencesKey("moment_reading_${if (onlyMine) "mine" else "all"}_$readerId")

    private companion object {
        const val KEY_SEPARATOR: Char = ':'
    }
}
