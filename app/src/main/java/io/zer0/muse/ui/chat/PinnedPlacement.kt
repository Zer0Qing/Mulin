package io.zer0.muse.ui.chat

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

internal class PinnedPlacement(private val holdViewport: () -> Unit) {
    var original: List<String> = emptyList()
        private set
    var preview by mutableStateOf<List<String>?>(null)
        private set
    var dragged by mutableStateOf<String?>(null)
        private set
    private var source = 0
    private var distance = 0f
    private var residual by mutableStateOf(0f)
    private var heights = emptyMap<Int, Int>()
    private var released: String? = null
    var landing by mutableStateOf<Animatable<Float, AnimationVector1D>?>(null)

    fun observe(ids: List<String>) {
        if (ids == original) return
        if (ids != preview || dragged != null) landing = null
        dragged = null
        preview = null
        original = ids
    }

    fun begin(id: String, ids: List<String>, measured: Map<Int, Int>) {
        if (dragged != null || preview != null) return
        original = ids
        source = ids.indexOf(id)
        if (source !in measured) return
        heights = measured
        residual = if (released == id) landing?.value ?: 0f else 0f
        distance = residual
        landing = null
        dragged = id
    }

    fun move(ids: List<String>, from: Int, to: Int, save: (List<String>) -> Unit): Boolean {
        if (dragged != null || preview != null || from == to || from !in ids.indices || to !in ids.indices) return false
        original = ids
        val order = ids.movingPin(from, to)
        holdViewport()
        preview = order
        save(order)
        return true
    }

    fun resize(id: String, height: Int) {
        if (dragged == null) return
        val index = original.indexOf(id)
        if (index in heights && height > 0 && heights[index] != height) {
            heights = heights + (index to height)
        }
    }

    fun drag(id: String, dy: Float) {
        if (id != dragged) return
        distance += dy
        val drop = pinnedDrop(source, distance, heights)
        residual = distance - drop.shift
        if ((preview ?: original)[drop.index] != id) {
            // Keep the viewport fixed even when the first visible key moves.
            holdViewport()
            preview = original.movingPin(source, drop.index)
        }
    }

    fun finish(id: String, cancelled: Boolean, save: (List<String>) -> Unit) {
        if (dragged != id) return
        released = id
        landing = Animatable(if (cancelled) distance else residual)
        dragged = null
        val order = preview
        if (cancelled || order == null || order == original) {
            if (order != null && order != original) holdViewport()
            preview = null
        } else {
            save(order)
        }
    }

    fun reject(order: List<String>) {
        if (preview == order) {
            holdViewport()
            preview = null
        }
    }

    fun raised(id: String) = dragged == id || (landing != null && released == id)

    fun offset(id: String): Float = when (id) {
        dragged -> residual
        released -> landing?.value ?: 0f
        else -> 0f
    }
}
