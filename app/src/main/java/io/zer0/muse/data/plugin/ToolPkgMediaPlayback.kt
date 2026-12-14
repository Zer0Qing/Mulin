package io.zer0.muse.data.plugin

import android.content.Context
import android.net.Uri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import io.zer0.common.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal class ToolPkgMediaPlayback(private val context: Context) {
    private class Playback(val access: ToolPkgDeviceAccess, val queue: ToolPkgMediaQueue, val player: ExoPlayer) {
        val ready = CompletableDeferred<Boolean>()
        var monitor: Job? = null
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var playing: Playback? = null
    private var last: Pair<ToolPkgDeviceOwner, JsonObject>? = null

    suspend fun abort(invocationId: String) = withContext(NonCancellable + Dispatchers.Main.immediate) {
        playing?.takeIf { it.access.invocationId == invocationId }?.let { release(it, null) }
    }

    suspend fun handle(access: ToolPkgDeviceAccess, files: ToolPkgFiles, params: JsonObject): JsonObject {
        val op = params.deviceString("op")
        val queue = if (op == "play" || op == "playQueue") {
            params.onlyDeviceFields("op", "options")
            ToolPkgMediaQueue.parse(requireNotNull(params["options"] as? JsonObject), files, op == "playQueue")
        } else {
            null
        }
        return withContext(Dispatchers.Main.immediate) {
            access.recheck()
            playing?.let { if (!it.access.isCurrent()) release(it, null) }
            access.recheck()
            val active = playing
            check(active == null || active.access.owner == access.owner) { "Another source owns playback" }
            if (queue != null) play(access, queue) else control(access, active, op, params)
        }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private suspend fun play(access: ToolPkgDeviceAccess, queue: ToolPkgMediaQueue): JsonObject {
        playing?.let { release(it, null) }
        val player = ExoPlayer.Builder(context).build()
        val playback = Playback(access, queue, player)
        playing = playback
        last = null
        var retained = false
        try {
            player.setAudioAttributes(AudioAttributes.DEFAULT, true)
            player.setHandleAudioBecomingNoisy(true)
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true).build()
            player.repeatMode = if (queue.loop) Player.REPEAT_MODE_ALL else Player.REPEAT_MODE_OFF
            player.volume = queue.volume
            player.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(state: Int) {
                    if (playing !== playback) return
                    if (state == Player.STATE_READY) playback.ready.complete(player.currentTracks.isTypeSelected(C.TRACK_TYPE_AUDIO))
                    if (state == Player.STATE_ENDED) finishFromCallback(playback, "ended")
                }

                override fun onPlayerError(error: PlaybackException) {
                    if (playing !== playback) return
                    Logger.w("ToolPkgMedia", "Audio playback failed (${error.errorCodeName})")
                    playback.ready.complete(false)
                    finishFromCallback(playback, "error")
                }
            })
            player.setMediaItems(queue.items.map { MediaItem.fromUri(Uri.fromFile(it.file)) }, queue.index, queue.position)
            playback.monitor = scope.launch {
                try {
                    while (playing === playback && access.isCurrent()) delay(250)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    Logger.w("ToolPkgMedia", "Playback stopped because authorization could not be verified", failure)
                } finally {
                    if (playing === playback) release(playback, null, cancelMonitor = false)
                }
            }
            player.prepare()
            check(withTimeoutOrNull(8_000) { playback.ready.await() } == true) { "Audio could not be prepared" }
            access.recheck()
            check(playing === playback) { "Playback was closed" }
            player.play()
            return snapshot(playback).also { retained = true }
        } finally {
            if (!retained) release(playback, null)
        }
    }

    private fun finishFromCallback(playback: Playback, state: String) {
        scope.launch {
            if (playing === playback) release(playback, snapshot(playback, state))
        }
    }

    private fun control(access: ToolPkgDeviceAccess, active: Playback?, op: String?, params: JsonObject): JsonObject {
        when (op) {
            "status" -> {
                params.onlyDeviceFields("op")
                return active?.let(::snapshot) ?: last?.takeIf { it.first == access.owner }?.second ?: empty("idle")
            }
            "stop", "close" -> {
                params.onlyDeviceFields("op")
                val stopped = active?.let { snapshot(it, "stopped") } ?: empty("stopped")
                active?.let { release(it, stopped) }
                return stopped
            }
        }
        val playback = requireNotNull(active) { "No active playback" }
        val player = playback.player
        when (op) {
            "pause" -> {
                params.onlyDeviceFields("op")
                player.pause()
            }
            "resume" -> {
                params.onlyDeviceFields("op")
                player.play()
            }
            "seek" -> {
                params.onlyDeviceFields("op", "positionMs")
                require("positionMs" in params) { "Playback position required" }
                player.seekTo(params.milliseconds("positionMs").let { if (player.duration >= 0) it.coerceAtMost(player.duration) else it })
            }
            "setVolume" -> {
                params.onlyDeviceFields("op", "volume")
                require("volume" in params) { "Playback volume required" }
                player.volume = params.mediaVolume()
            }
            else -> error("Unknown playback operation")
        }
        return snapshot(playback)
    }

    private fun release(playback: Playback, receipt: JsonObject?, cancelMonitor: Boolean = true) {
        if (playing !== playback) return
        playing = null
        last = receipt?.let { playback.access.owner to it }
        if (cancelMonitor) playback.monitor?.cancel()
        playback.ready.complete(false)
        playback.player.release()
    }

    private fun snapshot(playback: Playback, override: String? = null): JsonObject {
        val player = playback.player
        val index = player.currentMediaItemIndex
        val item = playback.queue.items.getOrNull(index)
        val state = override ?: when {
            player.playbackState == Player.STATE_ENDED -> "ended"
            player.playbackState == Player.STATE_BUFFERING -> "preparing"
            player.isPlaying -> "playing"
            else -> "paused"
        }
        return buildJsonObject {
            put("state", state)
            put("message", state)
            item?.let {
                put("source", it.source)
                put("sourceType", "path")
                it.title?.let { title -> put("title", title) }
                it.artist?.let { artist -> put("artist", artist) }
            }
            if (player.duration >= 0) put("durationMs", player.duration)
            put("positionMs", player.currentPosition)
            put("bufferedPositionMs", player.bufferedPosition)
            put("volume", player.volume)
            put("loop", playback.queue.loop)
            put("queueIndex", index)
            put("queueSize", playback.queue.items.size)
        }
    }

    private fun empty(state: String) = buildJsonObject {
        put("state", state)
        put("message", state)
        put("positionMs", 0)
        put("bufferedPositionMs", 0)
        put("volume", 1)
        put("loop", false)
    }
}
