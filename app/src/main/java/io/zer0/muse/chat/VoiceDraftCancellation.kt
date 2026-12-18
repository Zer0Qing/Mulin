package io.zer0.muse.chat

/** Detects a spoken retraction at the tail of a speculative voice draft. */
internal object VoiceDraftCancellation {
    private val cancellationTails = listOf("算了别发", "算了，别发", "别发了", "算了")

    fun isSpeculativeCancellation(text: String): Boolean {
        val tail = text.trimEnd('。', '！', '!', '.', '，', ',', ' ')
        return cancellationTails.any(tail::endsWith)
    }
}
