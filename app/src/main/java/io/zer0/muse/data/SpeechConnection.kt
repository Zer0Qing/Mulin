package io.zer0.muse.data

import kotlinx.serialization.Serializable

/** 仅随引擎恢复，避免把手填连接与另一种协议的默认地址配对。 */
@Serializable
data class SpeechConnection(
    val key: String = "",
    val url: String = "",
    val model: String = "",
    val follow: Boolean = false,
    val providerId: String = "",
    val modelId: String = "",
    val voice: String = "",
    val socket: String = "",
)
