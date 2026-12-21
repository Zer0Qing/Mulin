package io.zer0.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 日志脱敏（`:common` 体检第三处）。
 *
 * `Logger` 的注释承诺"避免敏感信息输出到 Logcat 或日志文件"，但本轮之前它只做了一半：
 * `msg` 过 `sanitizePii`，**`Throwable` 原样交出去** —— 而 `muse.log` 是要从真机回捞、
 * 导出到设备之外的。本仓库异常消息里常见完整 URL（含 `?key=…`）与上游错误体。
 *
 * 另外，`sanitizePii` 以前是 `private`，同模块测试也读不到 —— 这就是这组正则
 * 一直没被钉住的原因。现在放开为 `internal`（不是 public，不扩大对外面）。
 */
class LoggerSanitizeTest {

    @Test
    fun `个人标识被替换成类别标记`() {
        // (原句, 期望出现的类别标记, 必须消失的那段内容)
        // 第三项必须写死：以前我用"取原文里的数字"当判据，邮箱样本一个数字都没有，
        // contains("") 恒真 —— 那条断言等于没断。
        val samples = listOf(
            Triple("联系 13812345678 处理", "[手机号]", "13812345678"),
            Triple("发到 user@example.com 了", "[邮箱]", "user@example.com"),
            Triple("身份证 110101199003074571", "[身份证]", "110101199003074571"),
            Triple("卡号 6222021234567890123", "[银行卡]", "6222021234567890123"),
            Triple("回源 192.168.100.200 失败", "[IP]", "192.168.100.200"),
        )

        samples.forEach { (input, marker, secret) ->
            val out = Logger.sanitizePii(input)
            assertTrue("「$input」应被脱敏为 $marker，实际：$out", out.contains(marker))
            assertFalse("原文仍可在日志里读到：$out", out.contains(secret))
        }
    }

    @Test
    fun `凭据三种写法都要盖住`() {
        // 这三组形状来自 v1.114 那次修复的注释：以前只有 token|password|apikey 且要求紧跟 = 或 :
        val header = Logger.sanitizePii("Authorization: Bearer sk-proj-abcdef123456")
        assertFalse("Bearer 后的密钥漏了：$header", header.contains("sk-proj-abcdef123456"))

        val kv = Logger.sanitizePii("""{"access_token":"zzz-secret-9999","refresh_token":"yyy-8888"}""")
        assertFalse("JSON 里的 access_token 漏了：$kv", kv.contains("zzz-secret-9999"))
        assertFalse("JSON 里的 refresh_token 漏了：$kv", kv.contains("yyy-8888"))

        val url = Logger.sanitizePii("https://api.example/v1/chat?key=SECRET123&model=x")
        assertFalse("URL query 的 key 漏了：$url", url.contains("SECRET123"))

        val bareKey = Logger.sanitizePii("请求参数 key=PLAINSECRET value=1")
        assertFalse("纯文本 key=… 没被脱敏：$bareKey", bareKey.contains("PLAINSECRET"))

        val wordKey = Logger.sanitizePii("cache monkey=keepme sort=ok")
        assertTrue("普通词不该被吃掉（monkey）：$wordKey", wordKey.contains("keepme"))
    }

    @Test
    fun `裸密钥形状与PEM私钥块整段吃掉`() {
        // 这两类以前只有 PiiEngine 认得，而 Logger 谁都能调：
        // Logger.e("chat", "请求失败 sk-proj-…") 会原样进 muse.log 并被导出到设备之外。
        val bare = Logger.sanitizePii("请求失败 sk-proj-AbCdEfGhIjKlMnOpQrStUvWx 已重试 3 次")
        assertFalse("裸 sk- 密钥没被抹掉：$bare", bare.contains("AbCdEfGhIjKlMnOpQrStUvWx"))
        assertTrue("要留下类别标记，好让人知道这里曾经有密钥", bare.contains("[密钥]"))

        val aws = Logger.sanitizePii("AWS AKIAIOSFODNN7EXAMPLE 被拒绝")
        assertFalse("AKIA 形状漏了：$aws", aws.contains("AKIAIOSFODNN7EXAMPLE"))

        val pem = Logger.sanitizePii(
            "启动加载失败 " +
                "-----BEGIN OPENSSH PRIVATE KEY----- b3BlbnNzaC1rZXktdjEAAAAA " +
                "-----END OPENSSH PRIVATE KEY----- 已跳过",
        )
        assertFalse("PEM 正文漏了：$pem", pem.contains("b3BlbnNzaC1rZXk"))
        assertTrue("要留下块标记：$pem", pem.contains("[私钥块]"))
    }

    @Test
    fun `短一点的sk前缀词不该被误当密钥`() {
        // 反向钉住：形状规则必须够长才算密钥，否则 sk-foo 这种正常写法在日志里会变成标记
        val benign = "模型别名 sk-foo 与配置项 sk_short 保持不变"

        assertEquals(benign, Logger.sanitizePii(benign))
    }

    @Test
    fun `十五位老身份证也盖住`() {
        // PiiEngine 一直覆盖 15 位与 18 位，Logger 以前只有 18 位（对表见 docs/common）
        val out = Logger.sanitizePii("老证件 110101900307457 已归档")

        assertTrue("15 位漏了：$out", out.contains("[身份证]"))
        assertFalse(out.contains("110101900307457"))
    }

    @Test
    fun `正常内容不被误改`() {
        // 误伤会让日志变成没法读的东西：这条是"别把普通数字都当卡号"的下限守护
        val benign = "模型 gpt-4o-mini 处理 1500 tokens 用时 3.2 秒 (attempt 2/3)"

        assertEquals(benign, Logger.sanitizePii(benign))
    }

    @Test
    fun `throwable 的消息与因果链都脱敏但堆栈保留`() {
        val root = IllegalStateException("上游拒绝: api_key=sk-live-LEAKME")
        val outer = java.io.IOException("请求失败 https://api.example/v1?key=QUERYSECRET", root)

        val safe = Logger.sanitizedThrowable(outer)

        assertFalse("顶层消息漏了：${safe.message}", safe.message!!.contains("sk-live-LEAKME"))
        assertFalse("cause 消息漏了：${safe.message}", safe.message!!.contains("QUERYSECRET"))
        assertTrue("因果链要以文本形式留住，别把排查信息一起丢掉", safe.message!!.contains("Caused by:"))
        assertTrue("调用栈要保住", safe.stackTrace.isNotEmpty())
        assertEquals(
            "栈顶应当还是抛出点这个类",
            outer.stackTrace.first().className,
            safe.stackTrace.first().className,
        )
    }

    @Test
    fun `不挂回原始 cause 以免又被原样打印`() {
        val outer = java.io.IOException("失败 key=AAA", IllegalStateException("内层 key=BBB"))

        val safe = Logger.sanitizedThrowable(outer)

        // Android 打印 throwable 时会连 cause 一起打；挂回去等于让未脱敏那条重新出现
        assertEquals(null, safe.cause)
        assertTrue(safe.message!!.contains("BBB") == false)
    }

    @Test
    fun `超长因果链有上限不至于把日志撑爆`() {
        var t: Throwable = IllegalStateException("最底层 key=DEEP")
        repeat(20) { depth -> t = RuntimeException("层 $depth", t) }

        val safe = Logger.sanitizedThrowable(t)
        val caused = Regex("Caused by: ").findAll(safe.message!!).count()

        // 引用生产常量，不在测试里抄第二份数字
        assertTrue("展开层数应受限，实际 caused=$caused", caused <= Logger.MAX_CAUSE_DEPTH - 1)
        assertFalse(safe.message!!.contains("DEEP"))
    }

    @Test
    fun `带引号的 JSON 键与 camelCase 都要脱敏且保住结构`() {
        val raw = "{\"refreshToken\":\"rt-secret-111\",\"clientSecret\":\"cs-secret-222\"," +
            "\"accessToken\":\"at-secret-333\",\"apiKey\":\"ak-secret-444\"," +
            "\"x-api-key\":\"xak-secret-555\",\"cookie\":\"sid=666; theme=dark\"," +
            "\"normal\":\"keep-me\",\"tokenCount\":12}"

        val out = Logger.sanitizePii(raw)

        listOf("rt-secret-111", "cs-secret-222", "at-secret-333", "ak-secret-444", "xak-secret-555", "sid=666").forEach { secret ->
            assertFalse("JSON 凭据漏了 $secret：$out", out.contains(secret))
        }
        assertTrue("脱敏后应保住 JSON 花括号：$out", out.startsWith("{") && out.endsWith("}"))
        assertTrue("普通字段不该被吃掉：$out", out.contains("\"normal\":\"keep-me\""))
        assertTrue("计数类字段不该被当凭据：$out", out.contains("\"tokenCount\":12"))
        assertTrue("带引号的值要保留引号：$out", out.contains("\"refreshToken\":\"[已脱敏]\""))
    }

    @Test
    fun `cookie 与 X-API-Key 头部和 snake_case 键值都要盖住`() {
        val raw = "Cookie: session=abc123; theme=dark\nX-API-Key: xak-live-999\nrefresh_token=rt-7788\nclient_secret=cs-9900"

        val out = Logger.sanitizePii(raw)

        listOf("abc123", "xak-live-999", "rt-7788", "cs-9900").forEach { secret ->
            assertFalse("凭据漏了 $secret：$out", out.contains(secret))
        }
        assertTrue("Cookie 整段应被掩码（含分号后的第二对）：$out", out.contains("Cookie: [已脱敏]"))
        assertTrue(out.contains("X-API-Key: [已脱敏]"))
        assertTrue(out.contains("refresh_token=[已脱敏]"))
        assertTrue(out.contains("client_secret=[已脱敏]"))
    }

    @Test
    fun `常用命令行 header 与 token 键值要脱敏但保留后续正文`() {
        val raw = """curl -H "Authorization: Bearer tok-header-123456" -H 'X-API-Key: tok-xapi-123456' """ +
            """-b "sid=cookie-123456" --token cli-token-123456 --password=cli-pass-123456 """ +
            """-u alice:alice-pass-123456 https://api.example/v1?key=QUERY123456&model=x"""

        val out = Logger.sanitizePii(raw)

        listOf(
            "tok-header-123456", "tok-xapi-123456", "cookie-123456", "cli-token-123456",
            "cli-pass-123456", "alice-pass-123456", "QUERY123456",
        ).forEach { secret -> assertFalse("命令行凭据漏了 $secret：$out", out.contains(secret)) }
        assertTrue("查询串后续参数被误吞：$out", out.contains("&model=x"))
        assertTrue(out.contains("-H \"[已脱敏]\""))
        assertTrue(out.contains("--token [已脱敏]"))
    }

    @Test
    fun `普通正文不被误吞且重复清洗结果不变`() {
        val benign = listOf(
            "cache monkey=keepme sort=ok",
            "token 过期了，请刷新",
            "authorization 流程说明",
            "cookie 政策已更新，点击查看",
            "Bearer authentication failed",
            "API Key 为空,降级到本地关键词实现",
            """{"tokens":1500,"tokenizer":"cl100k","author":"张伟","keyboard":"us"}""",
        )
        benign.forEach { input -> assertEquals(input, Logger.sanitizePii(input)) }

        val samples = listOf(
            """{"refreshToken":"rt-secret-111","clientSecret":"cs-secret-222"}""",
            "Cookie: session=abc123; theme=dark\nX-API-Key: xak-live-999",
            """curl -H "Authorization: Bearer tok-header-123456" -b "sid=cookie-123456" --token cli-token-123456""",
            "请求参数 key=PLAINSECRET value=1 联系 13812345678 发 user@example.com 了",
            "https://api.example/v1/chat?key=SECRET123&model=x",
        )
        samples.forEach { sample ->
            val once = Logger.sanitizePii(sample)
            val twice = Logger.sanitizePii(once)
            assertEquals("重复清洗应保持幂等：$sample", once, twice)
            assertTrue("清洗结果应留下标记：$once", once.contains("[已脱敏]"))
        }
    }

    @Test
    fun `明确失败描述保留但不放行请求头字段相邻凭据与粘连值`() {
        val header = Logger.sanitizePii("Authorization: Bearer authentication failed")
        assertFalse("Authorization 请求头仍必须脱敏：$header", header.contains("authentication"))
        assertTrue("请求头应保留脱敏标记：$header", header.contains("Authorization: [已脱敏]"))

        val json = Logger.sanitizePii(
            """{"authorization":"Bearer authentication failed","apiKey":"API Key 为空","message":"API Key 为空,降级"}""",
        )
        assertTrue("authorization 字段不能因失败描述而放行：$json", json.contains("\"authorization\":\"[已脱敏]\""))
        assertTrue("apiKey 字段不能因失败描述而放行：$json", json.contains("\"apiKey\":\"[已脱敏]\""))
        assertTrue("普通诊断消息仍应保留：$json", json.contains("\"message\":\"API Key 为空,降级\""))

        val adjacent = Logger.sanitizePii(
            "Bearer authentication failed; API Key 为空,降级; " +
                "Authorization: Bearer live-token-123456; api_key=live-key-123456",
        )
        assertTrue("独立诊断句应原样保留：$adjacent", adjacent.contains("Bearer authentication failed"))
        assertTrue("API Key 为空的诊断句应原样保留：$adjacent", adjacent.contains("API Key 为空,降级"))
        assertFalse("相邻 Bearer token 漏了：$adjacent", adjacent.contains("live-token-123456"))
        assertFalse("相邻 api_key 漏了：$adjacent", adjacent.contains("live-key-123456"))

        val glued = Logger.sanitizePii("API Key 为空example777")
        assertFalse("紧贴凭据字符不能按诊断句放行：$glued", glued.contains("example777"))
        val gluedBearer = Logger.sanitizePii("Bearer authentication failedexample777")
        assertFalse("Bearer 失败句紧贴凭据字符时仍须脱敏：$gluedBearer", gluedBearer.contains("authentication"))

        listOf(
            "Bearer authentication failed" to "authentication",
            "API Key 为空" to "空",
        ).forEach { (input, value) ->
            val strict = VerificationPrivacy.readableDiagnostic(input)
            assertFalse("未显式启用的诊断输出仍必须脱敏：$strict", strict.contains(value))
        }
    }

    @Test(timeout = 10_000)
    fun `超长输入不会被凭据规则拖住且尾部仍脱敏`() {
        val input = "start " + "a".repeat(200_000) + """ {"refreshToken":"tail-secret-123"} """ +
            "b".repeat(100_000) + " token=tail-token-456"

        val out = Logger.sanitizePii(input)

        assertFalse("长文本尾部 JSON 凭据漏了", out.contains("tail-secret-123"))
        assertFalse("长文本尾部键值凭据漏了", out.contains("tail-token-456"))
        assertTrue(out.contains("\"refreshToken\":\"[已脱敏]\""))
        assertTrue(out.contains("token=[已脱敏]"))
    }
}
