package io.zer0.muse.asr.local

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.nio.FloatBuffer
import kotlin.math.sqrt
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal class RecordingSpeakerModel(file: File) : AutoCloseable {
    private val environment = OrtEnvironment.getEnvironment()
    private val session = OrtSession.SessionOptions().use { options ->
        options.setIntraOpNumThreads(2)
        environment.createSession(file.absolutePath, options)
    }
    private val speakers = RecordingSpeakerGroups()

    suspend fun group(pcm: ShortArray): Int? {
        if (pcm.size < SAMPLE_RATE) return null
        val windowCount = (pcm.size + WINDOW_SAMPLES - 1) / WINDOW_SAMPLES
        val windows = (0 until windowCount).map { index ->
            currentCoroutineContext().ensureActive()
            val start = index * pcm.size / windowCount
            val end = (index + 1) * pcm.size / windowCount
            embed(if (windowCount == 1) pcm else pcm.copyOfRange(start, end))
        }
        return speakers.assign(windows)
    }

    private fun embed(pcm: ShortArray): FloatArray? {
        val power = pcm.sumOf { sample -> sample.toLong() * sample }
        if (power < pcm.size * MIN_SIGNAL_POWER) return null
        val features = SenseVoiceFrontend.logMelFbank(pcm, SAMPLE_RATE)
        val dimensions = features.first().size
        val means = DoubleArray(dimensions) { dimension ->
            features.sumOf { it[dimension] } / features.size
        }
        val input = FloatArray(features.size * dimensions) { index ->
            val dimension = index % dimensions
            (features[index / dimensions][dimension] - means[dimension]).toFloat()
        }
        val shape = longArrayOf(1, features.size.toLong(), dimensions.toLong())
        return OnnxTensor.createTensor(environment, FloatBuffer.wrap(input), shape).use { tensor ->
            session.run(mapOf("x" to tensor)).use { result ->
                val output = (result[0].value as? Array<*>)?.singleOrNull() as? FloatArray
                check(output?.size == EMBEDDING_DIMENSIONS) { "Invalid speaker embedding" }
                output
            }
        }
    }

    override fun close() = session.close()

    companion object {
        private const val SAMPLE_RATE = 16_000
        private const val WINDOW_SAMPLES = 5 * SAMPLE_RATE
        private const val MIN_SIGNAL_POWER = 180L * 180
        private const val EMBEDDING_DIMENSIONS = 192
    }
}

internal class RecordingSpeakerGroups {
    private val anchors = mutableListOf<FloatArray>()

    fun assign(windows: List<FloatArray?>): Int? {
        val usable = windows.filterNotNull()
        if (usable.isEmpty() || usable.size != windows.size) return null
        val dimension = usable.first().size
        if (usable.any { it.size != dimension } || anchors.any { it.size != dimension }) return null
        val normalized = usable.map { normalize(it) ?: return null }
        // A transcript line may contain a speaker change. Avoid teaching the tracker a mixed voice.
        if (normalized.indices.any { left -> (0 until left).any { dot(normalized[left], normalized[it]) < SAME_SPEAKER } }) {
            return null
        }
        val scores = anchors.map { anchor -> normalized.minOf { dot(it, anchor) } }
        val best = scores.indices.maxByOrNull { scores[it] }
        if (best != null && scores[best] >= SAME_SPEAKER) {
            val runnerUp = scores.indices.filter { it != best }.maxOfOrNull { scores[it] }
            return (best + 1).takeIf { runnerUp == null || scores[best] - runnerUp >= MIN_MARGIN }
        }
        if (anchors.size >= MAX_SPEAKERS || normalized.any { vector -> anchors.any { dot(vector, it) >= DIFFERENT_SPEAKER } }) {
            return null
        }
        val anchor = normalize(FloatArray(dimension) { index -> normalized.sumOf { it[index].toDouble() }.toFloat() }) ?: return null
        anchors += anchor
        return anchors.size
    }

    private fun normalize(vector: FloatArray): FloatArray? {
        val magnitude = sqrt(vector.sumOf { it.toDouble() * it })
        if (!magnitude.isFinite() || magnitude <= 0.0) return null
        return FloatArray(vector.size) { (vector[it] / magnitude).toFloat() }
    }

    private fun dot(left: FloatArray, right: FloatArray): Double = left.indices.sumOf { left[it].toDouble() * right[it] }

    private companion object {
        const val SAME_SPEAKER = 0.48
        const val DIFFERENT_SPEAKER = 0.36
        const val MIN_MARGIN = 0.12
        const val MAX_SPEAKERS = 16
    }
}
