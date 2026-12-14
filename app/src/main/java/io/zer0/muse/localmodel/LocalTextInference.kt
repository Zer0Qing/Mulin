package io.zer0.muse.localmodel

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtProvider
import ai.onnxruntime.OrtSession
import ai.onnxruntime.providers.NNAPIFlags
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import java.nio.FloatBuffer
import java.util.EnumSet
import java.util.concurrent.TimeUnit

internal enum class LocalTextBackend { CPU, NNAPI }

internal data class LocalTextTimings(
    val modelLoadMs: Long,
    val firstTokenMs: Long?,
    val generationMs: Long,
    val outputTokens: Int,
    val reachedLimit: Boolean,
) {
    val tokensPerSecond: Double?
        get() = (outputTokens - 1).takeIf { it > 0 && generationMs > 0 }?.let { it * 1000.0 / generationMs }
}

internal sealed interface LocalTextInferenceEvent {
    data class Delta(val text: String) : LocalTextInferenceEvent
    data class Finished(val text: String, val timings: LocalTextTimings) : LocalTextInferenceEvent
}

internal class LocalTextPromptTooLong : IllegalArgumentException("Local prompt exceeds the model input limit")

internal object LocalTextInference {
    const val BENCHMARK_PROMPT = "Reply with the next item: red, green, blue, red, green,"
    const val MAX_PROMPT_CHARS = 1200
    private const val MAX_PROMPT_TOKENS = 384
    private const val MAX_REPLY_TOKENS = 96
    private const val MAX_BENCHMARK_TOKENS = 32
    private val cacheSlots = (0 until 30).flatMap { layer -> listOf("$layer.key", "$layer.value") }

    fun supportsNnapi(): Boolean = OrtEnvironment.getAvailableProviders().contains(OrtProvider.NNAPI)

    fun generate(
        files: LocalTextModelFiles,
        prompt: String,
        backend: LocalTextBackend,
        benchmark: Boolean = false,
    ): Flow<LocalTextInferenceEvent> = flow {
        require(prompt.isNotBlank())
        if (prompt.length > MAX_PROMPT_CHARS) throw LocalTextPromptTooLong()
        val startNs = System.nanoTime()
        val tokenizer = SmolLmTokenizer.parse(files.tokenizer.readText())
        val input = tokenizer.encodePrompt(prompt)
        if (input.size > MAX_PROMPT_TOKENS) throw LocalTextPromptTooLong()
        val env = OrtEnvironment.getEnvironment()
        val loadStart = System.nanoTime()
        val session = OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(2)
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            options.setCPUArenaAllocator(false)
            if (backend == LocalTextBackend.NNAPI) {
                check(supportsNnapi())
                options.addNnapi(EnumSet.of(NNAPIFlags.CPU_DISABLED))
            }
            env.createSession(files.model.absolutePath, options)
        }
        val modelLoadMs = millisSince(loadStart)
        val limit = if (benchmark) MAX_BENCHMARK_TOKENS else MAX_REPLY_TOKENS
        session.use { active ->
            val cached = TextKvSession(env, active)
            cached.use {
                currentCoroutineContext().ensureActive()
                // The initial attention cache must be built from the complete prompt.
                var token = cached.run(input, 0)
                var offset = input.size

                var firstTokenNs: Long? = null
                var lastTokenNs = 0L
                val generated = mutableListOf<Int>()
                var text = ""
                while (!tokenizer.isStop(token) && generated.size < limit) {
                    currentCoroutineContext().ensureActive()
                    lastTokenNs = System.nanoTime()
                    if (firstTokenNs == null) firstTokenNs = lastTokenNs
                    generated.add(token)
                    val next = tokenizer.decode(generated)
                    if (next != text) {
                        text = next
                        emit(LocalTextInferenceEvent.Delta(text))
                    }
                    if (generated.size < limit) token = cached.run(intArrayOf(token), offset++)
                }
                emit(
                    LocalTextInferenceEvent.Finished(
                        text.trim(),
                        LocalTextTimings(
                            modelLoadMs,
                            firstTokenNs?.let { TimeUnit.NANOSECONDS.toMillis(it - startNs) },
                            firstTokenNs?.let { TimeUnit.NANOSECONDS.toMillis(lastTokenNs - it) } ?: 0L,
                            generated.size,
                            generated.size == limit,
                        ),
                    ),
                )
            }
        }
    }.flowOn(Dispatchers.Default)

    private fun millisSince(startNs: Long): Long = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs)

    private class TextKvSession(
        private val env: OrtEnvironment,
        private val session: OrtSession,
    ) : AutoCloseable {
        private var cache: OrtSession.Result? = null
        private val empty = OnnxTensor.createTensor(env, FloatBuffer.allocate(0), longArrayOf(1L, 3L, 0L, 64L))

        fun run(tokens: IntArray, offset: Int): Int {
            val count = tokens.size
            val frames = offset + count
            val previous = cache
            OnnxTensor.createTensor(env, arrayOf(LongArray(count) { tokens[it].toLong() })).use { ids ->
                OnnxTensor.createTensor(env, arrayOf(LongArray(frames) { 1L })).use { mask ->
                    OnnxTensor.createTensor(env, arrayOf(LongArray(count) { (offset + it).toLong() })).use { positions ->
                        val inputs = linkedMapOf("input_ids" to ids, "attention_mask" to mask, "position_ids" to positions)
                        for (slot in cacheSlots) {
                            val tensor = if (previous == null) empty else previous.requiredTensor("present.$slot")
                            inputs["past_key_values.$slot"] = tensor
                        }
                        val next = session.run(inputs)
                        cache = next
                        previous?.close()
                        return greedy(next.requiredTensor("logits").floatBuffer, count)
                    }
                }
            }
        }

        private fun greedy(logits: FloatBuffer, sequenceLength: Int): Int {
            val vocabSize = logits.remaining() / sequenceLength
            check(vocabSize == 49_152)
            val start = logits.position() + (sequenceLength - 1) * vocabSize
            var best = 0
            var score = Float.NEGATIVE_INFINITY
            for (id in 0 until vocabSize) {
                val candidate = logits[start + id]
                if (candidate > score) {
                    best = id
                    score = candidate
                }
            }
            check(score.isFinite()) { "Invalid local model logits" }
            return best
        }

        private fun OrtSession.Result.requiredTensor(name: String): OnnxTensor =
            checkNotNull(get(name).orElse(null) as? OnnxTensor) { "Missing model output $name" }

        override fun close() {
            try {
                cache?.close()
            } finally {
                empty.close()
            }
        }
    }
}
