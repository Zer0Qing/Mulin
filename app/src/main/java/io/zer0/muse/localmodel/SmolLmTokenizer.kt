package io.zer0.muse.localmodel

import io.zer0.common.AppJson
import java.io.ByteArrayOutputStream
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

internal class SmolLmTokenizer private constructor(
    private val vocab: Map<String, Int>,
    private val mergeRanks: Map<Pair<String, String>, Int>,
    private val specialTokens: Map<String, Int>,
) {
    private val wordsById = vocab.entries.associate { (word, id) -> id to word }
    private val specialIds = specialTokens.values.toSet()
    private val start = specialTokens.getValue("<|im_start|>")
    private val end = specialTokens.getValue("<|im_end|>")

    fun encodePrompt(prompt: String): IntArray = buildList {
        add(start)
        addAll(encodeText("system\nYou are a helpful AI assistant named SmolLM, trained by Hugging Face").asList())
        add(end)
        addAll(encodeText("\n").asList())
        add(start)
        addAll(encodeText("user\n$prompt").asList())
        add(end)
        addAll(encodeText("\n").asList())
        add(start)
        addAll(encodeText("assistant\n").asList())
    }.toIntArray()

    fun encodeText(text: String): IntArray = buildList {
        for (part in digitChunks.findAll(text)) {
            for (match in preToken.findAll(part.value)) {
                val bytes = match.value.encodeToByteArray()
                val word = bytes.map { encodeBytes[it.toInt() and 0xFF].toString() }
                for (merged in merge(word)) add(vocab.getValue(merged))
            }
        }
    }.toIntArray()

    fun decode(ids: List<Int>): String {
        val bytes = ByteArrayOutputStream()
        for (id in ids) {
            if (id in specialIds) continue
            for (encoded in wordsById.getValue(id)) bytes.write(decodeBytes.getValue(encoded))
        }
        return bytes.toByteArray().decodeToString().trimEnd('\uFFFD')
    }

    fun isStop(id: Int): Boolean = id == end || id == start || id == specialTokens.getValue("<|endoftext|>")

    private fun merge(initial: List<String>): List<String> {
        var words = initial
        while (words.size > 1) {
            var best = Int.MAX_VALUE
            var first = ""
            var second = ""
            for (index in 0 until words.lastIndex) {
                val left = words[index]
                val right = words[index + 1]
                val rank = mergeRanks[left to right] ?: continue
                if (rank < best) {
                    best = rank
                    first = left
                    second = right
                }
            }
            if (best == Int.MAX_VALUE) break
            words = buildList {
                var index = 0
                while (index < words.size) {
                    if (index < words.lastIndex && words[index] == first && words[index + 1] == second) {
                        add(first + second)
                        index += 2
                    } else {
                        add(words[index])
                        index++
                    }
                }
            }
        }
        return words
    }

    companion object {
        private val digitChunks = Regex("""\p{N}|[^\p{N}]+""")
        private const val WHITESPACE = """\p{Z}\x09-\x0D\u0085"""
        private val preToken = Regex(
            """'s|'t|'re|'ve|'m|'ll|'d| ?\p{L}+| ?\p{N}+| ?[^$WHITESPACE\p{L}\p{N}]+|[$WHITESPACE]+(?![^$WHITESPACE])|[$WHITESPACE]+""",
        )
        private val encodeBytes = run {
            var next = 256
            CharArray(256) { byte ->
                if (byte in 33..126 || byte in 161..172 || byte in 174..255) byte.toChar() else (next++).toChar()
            }
        }
        private val decodeBytes = encodeBytes.withIndex().associate { (byte, encoded) -> encoded to byte }

        fun parse(json: String): SmolLmTokenizer {
            val root = AppJson.parseToJsonElement(json).jsonObject
            val model = root.getValue("model").jsonObject
            require(model.getValue("type").jsonPrimitive.content == "BPE")
            val vocab = model.getValue("vocab").jsonObject.mapValues { (_, id) -> id.jsonPrimitive.int }
            val merges = model.getValue("merges").jsonArray.mapIndexed { rank, item ->
                val (first, second) = item.jsonPrimitive.content.split(' ', limit = 2)
                (first to second) to rank
            }.toMap()
            val special = root.getValue("added_tokens").jsonArray.associate {
                val token = it.jsonObject
                token.getValue("content").jsonPrimitive.content to token.getValue("id").jsonPrimitive.int
            }
            return SmolLmTokenizer(vocab, merges, special)
        }
    }
}
