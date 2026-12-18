package io.zer0.muse.live

/** Looks for sustained activity in echo-cancelled microphone audio during playback. */
internal class LiveBargeInDetector {
    private var activePlayback: Long? = null
    private var samples = 0
    private var sum = 0L
    private var squares = 0L
    private var recent = 0
    private var playbackFrames = 0
    private var triggered = false
    private var backgroundPower = MIN_BACKGROUND_POWER

    fun read(pcm: ByteArray, length: Int, playback: Long?): Boolean {
        if (activePlayback != playback) {
            activePlayback = playback
            samples = 0
            sum = 0L
            squares = 0L
            recent = 0
            playbackFrames = 0
            triggered = false
        }
        if (triggered) return false
        for (offset in 0 until length - 1 step 2) {
            val sample = ((pcm[offset].toInt() and 0xff) or (pcm[offset + 1].toInt() shl 8)).toLong()
            sum += sample
            squares += sample * sample
            if (++samples < FRAME_SAMPLES) continue
            val power = (squares - sum * sum / samples) / samples
            samples = 0
            sum = 0L
            squares = 0L
            if (playback == null) {
                val observed = power.coerceIn(MIN_BACKGROUND_POWER, MAX_BACKGROUND_POWER)
                backgroundPower = (7L * backgroundPower + observed) / 8L
                continue
            }
            // Allow output startup transients to pass before interpreting microphone activity.
            if (playbackFrames < STARTUP_FRAMES) {
                playbackFrames++
                continue
            }
            val voiced = power >= maxOf(MIN_VOICE_POWER, backgroundPower * 6)
            recent = ((recent shl 1) or if (voiced) 1 else 0) and WINDOW_MASK
            if (recent.countOneBits() >= REQUIRED_FRAMES) {
                triggered = true
                return true
            }
        }
        return false
    }

    private companion object {
        const val FRAME_SAMPLES = LIVE_SAMPLE_RATE / 50
        const val STARTUP_FRAMES = 2
        const val REQUIRED_FRAMES = 6
        const val WINDOW_MASK = 0xff
        const val MIN_VOICE_POWER = 420L * 420L
        const val MIN_BACKGROUND_POWER = 60L * 60L
        const val MAX_BACKGROUND_POWER = 450L * 450L
    }
}

internal data class LiveCapturedAudio(val frames: List<ByteArray>, val interruptPlayback: Long? = null)

/** Retains the start of local speech while withholding probable speaker echo from server VAD. */
internal class LivePlaybackGate {
    private val detector = LiveBargeInDetector()
    private val pending = ArrayDeque<ByteArray>()
    private var playback: Long? = null
    private var interrupted = false
    private var suppressUntil = 0L

    /** 路由变化时重置回声状态：丢弃未确认的预录帧，并在新路由上重新等待回声尾。 */
    fun resetEcho(now: Long) {
        playback = null
        pending.clear()
        interrupted = false
        suppressUntil = now + ECHO_TAIL_MS
        detector.read(EMPTY, 0, null)
    }

    fun read(pcm: ByteArray, audible: Long?, canSeparateSpeech: Boolean, now: Long): LiveCapturedAudio? {
        if (audible != playback) {
            if (audible == null && !interrupted) suppressUntil = now + ECHO_TAIL_MS
            playback = audible
            pending.clear()
            interrupted = false
            detector.read(EMPTY, 0, null)
        }
        if (audible == null) {
            if (now < suppressUntil) return null
            detector.read(pcm, pcm.size, null)
            return LiveCapturedAudio(listOf(pcm))
        }
        if (interrupted || !canSeparateSpeech) return null
        pending.addLast(pcm)
        var byteCount = pending.sumOf { it.size }
        while (byteCount > PREFIX_BYTES && pending.size > 1) byteCount -= pending.removeFirst().size
        if (!detector.read(pcm, pcm.size, audible)) return null
        interrupted = true
        val captured = LiveCapturedAudio(pending.toList(), audible)
        pending.clear()
        return captured
    }

    private companion object {
        const val PREFIX_BYTES = LIVE_SAMPLE_RATE * 2 * 400 / 1_000
        const val ECHO_TAIL_MS = 100L
        val EMPTY = ByteArray(0)
    }
}
