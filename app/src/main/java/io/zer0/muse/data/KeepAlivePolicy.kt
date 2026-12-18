package io.zer0.muse.data

internal data class KeepAlivePolicy(
    val enabled: Boolean,
    val wakeLock: Boolean,
    val title: String,
    val text: String,
)
