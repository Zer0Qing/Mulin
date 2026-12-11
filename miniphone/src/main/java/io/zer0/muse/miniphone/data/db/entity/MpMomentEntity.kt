package io.zer0.muse.miniphone.data.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import io.zer0.muse.miniphone.data.db.MpMomentSource

/**
 * 一条动态。
 *
 * [imagesJson] 是图片 uri 数组的 JSON 文本(空图为 `[]`),解码放到仓库层做,数据库层不解析。
 *
 * [visibleToJson] 是可见范围:逗号分隔的可见对象 id,空串 = 所有人可见。
 * 读取时按读者过滤由 [io.zer0.muse.miniphone.data.db.dao.MpMomentDao.pageTimelineForViewer] 完成;
 * 本机用户自己的完整时间线不过滤,「仅自己可见」的动态在自己这边照常显示。
 */
@Entity(
    tableName = "mp_moment",
    indices = [Index("createdAt"), Index("authorId")],
)
data class MpMomentEntity(
    @PrimaryKey val id: String,
    val authorId: String,
    val authorName: String,
    val content: String,
    val imagesJson: String = "[]",
    @ColumnInfo(defaultValue = "") val visibleToJson: String = "",
    val createdAt: Long,
    val source: MpMomentSource,
)
