package io.zer0.muse.data.plugin

import android.content.Context
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.muse.data.AtomicFileStore
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import java.io.File

internal class PluginScheduleStore(private val file: File) {
    @Serializable
    data class Claim(val atMillis: Long, val source: PluginScheduleSource? = null, val background: Boolean? = null)

    fun load(): Map<String, Long> = synchronized(lock) {
        runCatching { readClaims().mapValues { it.value.atMillis } }
            .onFailure { Logger.w(TAG, "读取定时任务记录失败", it) }
            .getOrDefault(emptyMap())
    }

    fun tryClaim(key: String, intervalMinutes: Int, atMillis: Long, source: PluginScheduleSource, background: Boolean): Boolean =
        synchronized(lock) {
            runCatching {
                val claims = readClaims()
                if (!PluginScheduleDue.isDue(claims[key]?.atMillis, intervalMinutes, atMillis)) return@synchronized false
                save(claims + (key to Claim(atMillis, source, background)))
                true
            }.onFailure { Logger.w(TAG, "定时任务领取未能落盘，跳过执行", it) }
                .getOrDefault(false)
        }

    fun record(key: String, atMillis: Long) = synchronized(lock) {
        save(readClaims() + (key to Claim(atMillis)))
    }

    fun forget(key: String) = synchronized(lock) {
        val claims = readClaims()
        if (key in claims) save(claims - key)
    }

    private fun readClaims(): Map<String, Claim> {
        if (!file.exists()) return emptyMap()
        val entries = AppJson.decodeFromString<JsonObject>(file.readText())
        return entries.mapValues { (_, value) ->
            // 存量时间戳继续参加到期判定，后续领取时才补上来源。
            if (value is JsonPrimitive) Claim(value.content.toLong()) else AppJson.decodeFromJsonElement<Claim>(value)
        }
    }

    private fun save(claims: Map<String, Claim>) {
        AtomicFileStore.writeText(file, AppJson.encodeToString(claims))
    }

    companion object {
        private const val TAG = "PluginScheduleStore"
        const val FILE_NAME = "plugin_schedules.json"
        private val lock = Any()

        fun forContext(context: Context) = PluginScheduleStore(File(context.applicationContext.filesDir, FILE_NAME))
    }
}
