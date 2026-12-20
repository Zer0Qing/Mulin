package io.zer0.muse.tools

import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.ai.core.withoutVerificationValues
import io.zer0.common.PiiEngine
import io.zer0.common.VerificationPrivacy
import io.zer0.muse.data.export.ConversationExporter
import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticPrivacyRegressionTest {
    private val code = "271 049"
    private val ordinary = "中文正文，2026 年订单 270114。"

    @Test
    fun exportedContentDoesNotConfuseTimestampDigitsWithVerificationValues() {
        val input = "前文。\nOTP is $code\n$ordinary"
        val expected = "前文。\n${VerificationPrivacy.HIDDEN}\n$ordinary"
        val original = UIMessage(role = MessageRole.USER, content = input, reasoning = input, createdAt = 1049)
        val raw = ConversationExporter.exportToJson("fixture", listOf(original), ordinary, Locale.US)
        val exported = Json.parseToJsonElement(raw).jsonObject
        val row = exported.getValue("messages").jsonArray.single().jsonObject
        assertEquals(expected, original.withoutVerificationValues().content)
        assertEquals(expected, row.getValue("content").jsonPrimitive.content)
        assertEquals(expected, row.getValue("reasoning").jsonPrimitive.content)
        assertEquals("1049", row.getValue("createdAt").jsonPrimitive.content)
        assertEquals(ordinary, exported.getValue("title").jsonPrimitive.content)
        assertEquals(input, original.content)
        assertEquals(input, original.reasoning)
    }

    @Test
    fun notifyPreflightAndAuditRecognizeSplitValuesInEitherFieldOrder() {
        val pairs = listOf(
            "验证码" to code,
            code to "验证码",
            "OTP" to "$code $ordinary",
            "$code is your OTP" to ordinary,
        )
        for ((title, body) in pairs) {
            val raw = notification(title, body)
            assertTrue(ToolDataPrivacy.rejectsArguments("notify", raw))
            assertTrue(NotifyTool.protectedContent(title, body))
            val stored = Json.parseToJsonElement(ToolDataPrivacy.safeArgumentsForPersistence("notify", raw)).jsonObject
            assertFalse(stored.toString().contains("271"))
            assertFalse(stored.toString().contains("049"))
            assertEquals("normal", stored.getValue("priority").jsonPrimitive.content)
        }
        val escaped = """{"title":"\u9a8c\u8bc1\u7801","body":"271\u0020049","priority":"normal"}"""
        assertTrue(ToolDataPrivacy.rejectsArguments("notify", escaped))

        val normal = notification("订单", ordinary)
        assertFalse(ToolDataPrivacy.rejectsArguments("notify", normal))
        assertEquals(Json.parseToJsonElement(normal),
            Json.parseToJsonElement(ToolDataPrivacy.safeArgumentsForPersistence("notify", normal)))
        assertFalse(NotifyTool.protectedContent("OTP", "2026 年订单"))
    }

    @Test
    fun diagnosticSinksKeepChineseAndYearAroundForwardAndReverseCodes() {
        val inputs = listOf(
            "$ordinary\nOTP is $code\n结束。",
            "$ordinary\n$code is your OTP\n结束。",
            "$ordinary\n密码：TEST-539017结束。",
            "$ordinary\n密钥=TEST-539017结束。",
        )
        for (input in inputs) {
            for (sink in sinks) {
                val output = sink(input)
                assertTrue(output.contains(ordinary))
                assertTrue(output.contains("结束。"))
                for (fragment in listOf("271", "049", "TEST-539017")) {
                    assertFalse(output.contains(fragment))
                }
                assertEquals(output, sink(output))
            }
        }
        for (sink in sinks) assertEquals(ordinary, sink(ordinary))
    }

    @Test
    fun diagnosticSinksRetainNestedRecordsAndDecodeEscapedValues() {
        val raw = """{"year":2026,"中文":"保留","nested":[{"otp":"271 049","msg":"前文\nOTP is 271\t049\n尾文。"}]}"""
        for (sink in sinks) {
            val output = sink(raw)
            assertFalse(output.contains("271"))
            assertFalse(output.contains("049"))
            val result = Json.parseToJsonElement(output).jsonObject
            assertEquals("2026", result.getValue("year").jsonPrimitive.content)
            assertEquals("保留", result.getValue("中文").jsonPrimitive.content)
            val item = result.getValue("nested").jsonArray.single().jsonObject
            assertEquals(VerificationPrivacy.HIDDEN, item.getValue("otp").jsonPrimitive.content)
            assertEquals("前文\n${VerificationPrivacy.HIDDEN}\n尾文。", item.getValue("msg").jsonPrimitive.content)
            assertEquals(output, sink(output))
        }
    }

    private fun notification(title: String, body: String) = buildJsonObject {
        put("title", title)
        put("body", body)
        put("priority", "normal")
    }.toString()

    private val sinks = listOf<(String) -> String>(
        PiiEngine::scrubForLogs,
        { ToolDataPrivacy.safeResultForPersistence("synthetic", it) },
    )
}
