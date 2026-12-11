package io.zer0.muse.data

import kotlinx.serialization.Serializable

@Serializable
internal data class HomeSummaryRecord(
    val id: String,
    val assistantId: String,
    val assistantName: String,
    val createdAt: Long,
    val text: String,
)
