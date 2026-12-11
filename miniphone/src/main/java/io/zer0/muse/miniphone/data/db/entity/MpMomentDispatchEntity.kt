package io.zer0.muse.miniphone.data.db.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 一次角色动态生成事件。
 *
 * [dedupeKey] 是事件身份:手动刷新与定时任务各用各的前缀,重放同一个事件时第二次插入会被忽略。
 * [windowKey] 是防重复发帖的短窗口:不同事件在同一窗口里也只允许落一条动态,
 * 避免手动刷新与后台任务同时醒来时各发一条。
 */
@Entity(
    tableName = "mp_moment_dispatch",
    indices = [
        Index("createdAt"),
        Index(value = ["windowKey"], unique = true),
    ],
)
data class MpMomentDispatchEntity(
    @PrimaryKey val dedupeKey: String,
    val triggerType: String,
    val characterId: String,
    val windowKey: String,
    val createdAt: Long,
)
