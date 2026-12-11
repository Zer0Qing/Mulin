package io.zer0.muse.data.`import`

import android.util.JsonReader
import android.util.JsonToken
import io.zer0.common.AppJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.FilterReader
import java.io.EOFException
import java.io.Reader

internal class ImportJsonRecords(
    source: Reader,
    private val recordLimit: Int = 4 * 1024 * 1024,
    private val ensureActive: () -> Unit = {},
) : AutoCloseable {
    private val bounded = RecordReader(source)
    private val reader = JsonReader(bounded)

    fun array(key: String): Sequence<JsonElement> = sequence {
        val token = try {
            reader.peek()
        } catch (_: EOFException) {
            return@sequence
        }
        if (token == JsonToken.END_DOCUMENT) return@sequence
        val wrapped = token == JsonToken.BEGIN_OBJECT
        if (wrapped) {
            reader.beginObject()
            while (reader.hasNext()) {
                bounded.resetRecordBudget()
                if (reader.nextName() == key) break
                skipField()
            }
            if (reader.peek() == JsonToken.END_OBJECT) {
                reader.endObject()
                return@sequence
            }
        }
        reader.beginArray()
        while (reader.hasNext()) {
            bounded.resetRecordBudget()
            yield(value(0))
        }
        reader.endArray()
        if (wrapped) {
            while (reader.hasNext()) {
                bounded.resetRecordBudget()
                reader.nextName()
                skipField()
            }
            reader.endObject()
        }
        require(reader.peek() == JsonToken.END_DOCUMENT) { "导入文件包含多余的 JSON 内容" }
    }

    private fun skipField() {
        if (reader.peek() == JsonToken.BEGIN_ARRAY) {
            reader.beginArray()
            while (reader.hasNext()) {
                bounded.resetRecordBudget()
                reader.skipValue()
            }
            reader.endArray()
        } else {
            reader.skipValue()
        }
    }

    private fun value(depth: Int): JsonElement {
        require(depth <= 64) { "导入 JSON 嵌套过深" }
        return when (reader.peek()) {
            JsonToken.BEGIN_OBJECT -> {
                val fields = linkedMapOf<String, JsonElement>()
                reader.beginObject()
                while (reader.hasNext()) fields[reader.nextName()] = value(depth + 1)
                reader.endObject()
                JsonObject(fields)
            }
            JsonToken.BEGIN_ARRAY -> {
                val items = mutableListOf<JsonElement>()
                reader.beginArray()
                while (reader.hasNext()) items.add(value(depth + 1))
                reader.endArray()
                JsonArray(items)
            }
            JsonToken.STRING -> JsonPrimitive(reader.nextString())
            JsonToken.NUMBER -> AppJson.parseToJsonElement(reader.nextString())
            JsonToken.BOOLEAN -> JsonPrimitive(reader.nextBoolean())
            JsonToken.NULL -> {
                reader.nextNull()
                JsonNull
            }
            else -> error("导入记录的 JSON 格式无效")
        }
    }

    override fun close() = reader.close()

    private inner class RecordReader(source: Reader) : FilterReader(source) {
        private var read = 0

        fun resetRecordBudget() {
            ensureActive()
            read = 0
        }

        override fun read(buffer: CharArray, offset: Int, length: Int): Int {
            ensureActive()
            val count = super.read(buffer, offset, length)
            if (count > 0) read += count
            require(read <= recordLimit) { "单条导入记录超过大小限制" }
            return count
        }
    }
}
