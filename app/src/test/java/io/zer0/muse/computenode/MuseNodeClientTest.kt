package io.zer0.muse.computenode

import io.zer0.common.AppJson
import io.zer0.muse.data.computenode.RemoteComputeNodeEntity
import io.zer0.muse.quicktask.MaterialPackageSigner
import io.zer0.muse.quicktask.MaterialResultPackage
import io.zer0.muse.quicktask.QuickTaskInboxMaterial
import io.zer0.muse.quicktask.QuickTaskInput
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.security.KeyPairGenerator
import java.security.PublicKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.concurrent.TimeUnit

/**
 * MuseNodeClient 的协议契约测试。
 *
 * 用 MockWebServer 顶替 muse-node：覆盖 Bearer 头、401 映射、apt 审批映射、
 * outbox 拉取与 ack 请求体、配对码解析，以及 /exec 的 WebSocket 流式帧。
 * 所有 Token 都是占位字符串，不包含任何真实凭据。
 */
class MuseNodeClientTest {

    @get:Rule val files = TemporaryFolder()

    private lateinit var server: MockWebServer
    private lateinit var client: MuseNodeClient

    private val token = "test-token-placeholder"

    @Test
    fun materialSyncBindsSignedRequestsToTheRecipientAndVerifiesDownloadsBeforeReplacingFiles() = runBlocking {
        val sender = materialSigner()
        val receiver = materialSigner()
        val recipient = receiver.materialSyncFingerprint()
        val archive = files.newFile()
        val material = requireNotNull(QuickTaskInboxMaterial.capture(QuickTaskInput.Content("Confirmed material"), 10L))
        archive.outputStream().use { output ->
            MaterialResultPackage.write(output, MaterialResultPackage.manifest(material, null), sender) { error("No originals") }
        }
        val content = archive.readBytes()
        val expected = MaterialSyncReceipt.inspect(recipient, sender, archive)
        val route = "/material-sync/$recipient/${expected.sha256}"
        server.enqueue(MockResponse().setBody(AppJson.encodeToString(expected)))
        client.uploadMaterialSync(node(), expected, archive, sender)
        val upload = requireNotNull(server.takeRequest(2, TimeUnit.SECONDS))
        assertEquals("PUT", upload.method)
        assertEquals(route, upload.path)
        assertEquals("Bearer $token", upload.getHeader("Authorization"))
        assertEquals(expected.bytes.toString(), upload.getHeader("X-Muse-Material-Bytes"))
        assertArrayEquals(content, upload.body.readByteArray())
        val public = requireNotNull(upload.getHeader("X-Muse-Material-Key"))
        assertArrayEquals(sender.publicKey.encoded, Base64.getDecoder().decode(public))
        assertMaterialProof(
            sender.publicKey,
            "muse-material-sync-v1\n$recipient\n${expected.sha256}\n${expected.bytes}",
            requireNotNull(upload.getHeader("X-Muse-Material-Signature")),
        )

        val target = files.newFile().apply { writeText("existing") }
        server.enqueue(
            MockResponse().setHeader("content-type", MaterialResultPackage.MIME).setBody(okio.Buffer().write(ByteArray(content.size))),
        )
        val rejected = runCatching { client.downloadMaterialSync(node(), expected, target) }.exceptionOrNull()
        assertEquals(MuseNodeError.INVALID_RESPONSE, (rejected as? MuseNodeException)?.error)
        assertEquals("existing", target.readText())
        assertEquals(route, server.takeRequest(2, TimeUnit.SECONDS)?.path)
        server.enqueue(MockResponse().setHeader("content-type", MaterialResultPackage.MIME).setBody(okio.Buffer().write(content)))
        val mismatched = expected.copy(sender = materialSigner().materialSyncFingerprint())
        val wrongSender = runCatching { client.downloadMaterialSync(node(), mismatched, target) }.exceptionOrNull()
        assertEquals(MuseNodeError.INVALID_RESPONSE, (wrongSender as? MuseNodeException)?.error)
        assertEquals("existing", target.readText())
        assertEquals(route, server.takeRequest(2, TimeUnit.SECONDS)?.path)
        server.enqueue(MockResponse().setHeader("content-type", MaterialResultPackage.MIME).setBody(okio.Buffer().write(content)))
        val reviewed = client.downloadMaterialSync(node(), expected, target)
        assertEquals(expected.sender, reviewed.signerFingerprint)
        assertEquals(material.text, reviewed.material.text)
        assertArrayEquals(content, target.readBytes())
        assertEquals(route, server.takeRequest(2, TimeUnit.SECONDS)?.path)

        assertTrue(runCatching { client.acknowledgeMaterialSync(node(), expected, sender) }.isFailure)
        server.enqueue(MockResponse().setBody(AppJson.encodeToString(MaterialSyncAcknowledgement(recipient, expected.sha256, true))))
        client.acknowledgeMaterialSync(node(), expected, receiver)
        val acknowledgement = requireNotNull(server.takeRequest(2, TimeUnit.SECONDS))
        assertEquals("$route/ack", acknowledgement.path)
        assertMaterialProof(
            receiver.publicKey,
            "muse-material-sync-ack-v1\n$recipient\n${expected.sha256}",
            requireNotNull(acknowledgement.getHeader("X-Muse-Material-Signature")),
        )
    }

    @Test
    fun materialSyncRejectsCrossDevicePagesAndNonAdvancingCursors() = runBlocking {
        val recipient = "1".repeat(64)
        val after = "4".repeat(64)
        val wrong = MaterialSyncPage("2".repeat(64), emptyList(), null)
        val stuck = MaterialSyncPage(recipient, emptyList(), after)
        for (page in listOf(wrong, stuck)) {
            server.enqueue(MockResponse().setBody(AppJson.encodeToString(page)))
            val failure = runCatching { client.materialSyncPage(node(), recipient, after) }.exceptionOrNull()
            assertEquals(MuseNodeError.INVALID_RESPONSE, (failure as? MuseNodeException)?.error)
            assertEquals("/material-sync/$recipient?after=$after", server.takeRequest(2, TimeUnit.SECONDS)?.path)
        }
        val valid = MaterialSyncPage(recipient, listOf(MaterialSyncReceipt(recipient, "2".repeat(64), "5".repeat(64), 12)), null)
        server.enqueue(MockResponse().setBody(AppJson.encodeToString(valid)))
        assertEquals(valid, client.materialSyncPage(node(), recipient, after))
    }

    private fun materialSigner(): MaterialPackageSigner {
        val keys = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        return object : MaterialPackageSigner {
            override val publicKey = keys.public
            override fun sign(payload: ByteArray): ByteArray = Signature.getInstance("SHA256withECDSA").run {
                initSign(keys.private)
                update(payload)
                sign()
            }
        }
    }

    private fun assertMaterialProof(key: PublicKey, message: String, encoded: String) {
        val verified = Signature.getInstance("SHA256withECDSA").run {
            initVerify(key)
            update(message.encodeToByteArray())
            verify(Base64.getDecoder().decode(encoded))
        }
        assertTrue(verified)
    }

    @Test
    fun stopExecAuthenticatesAndChecksTheExactRunReceipt() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"ok":true,"runId":"run-1","status":"fenced"}"""))
        server.enqueue(MockResponse().setBody("""{"ok":true,"runId":"other-run","status":"stopping"}"""))
        client.stopExec(node(), "run-1")
        val request = requireNotNull(server.takeRequest(2, TimeUnit.SECONDS))
        assertEquals("POST", request.method)
        assertEquals("/exec/run-1/cancel", request.path)
        assertEquals("Bearer $token", request.getHeader("Authorization"))
        val failure = runCatching { client.stopExec(node(), "run-1") }.exceptionOrNull()
        assertEquals(MuseNodeError.INVALID_RESPONSE, (failure as? MuseNodeException)?.error)
    }

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        client = MuseNodeClient(
            baseClient = OkHttpClient.Builder()
                .readTimeout(5, TimeUnit.SECONDS)
                .build(),
            endpointOverride = NodeEndpointOverride(
                baseUrl = server.url("/").toString().trimEnd('/'),
                bearerToken = token,
            ),
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun healthRequestCarriesBearerTokenAndParsesPayload() {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {"ok":true,"nodeVersion":"v22.1.0","pythonVersion":"3.12.2","cpuPercent":12.5,
                 "memUsedMb":420,"memTotalMb":2048,"diskFreeMb":12000,
                 "packs":["core","browser"],"runningJobs":1,"outboxCount":2}
                """.trimIndent(),
            ),
        )

        val health = runBlocking { client.health(node()) }

        assertEquals("v22.1.0", health.nodeVersion)
        assertEquals(12.5, health.cpuPercent, 0.001)
        assertEquals(2048L, health.memTotalMb)
        assertEquals(listOf("core", "browser"), health.packs)
        val request = server.takeRequest(2, TimeUnit.SECONDS)
        assertNotNull(request)
        request ?: return
        assertEquals("Bearer " + token, request.getHeader("Authorization"))
        assertEquals("/health", request.path)
    }

    @Test
    fun unauthorizedResponseMapsToAuthError() {
        server.enqueue(
            MockResponse().setResponseCode(401).setBody(
                """{"ok":false,"code":"AUTH_REQUIRED","message":"missing or wrong token"}""",
            ),
        )

        val error = try {
            runBlocking { client.health(node()) }
            null
        } catch (e: MuseNodeException) {
            e
        }

        assertNotNull(error)
        error ?: return
        assertEquals(MuseNodeError.AUTH_REQUIRED, error.error)
        assertEquals("AUTH_REQUIRED", error.serverCode)
        assertEquals(401, error.httpStatus)
    }

    @Test
    fun aptWithoutSystemApprovalMapsToApprovalRequired() {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"ok":false,"code":"APPROVAL_REQUIRED","message":"需要用户审批系统级安装"}""",
            ),
        )

        val result = runBlocking {
            client.envEnsure(
                node(),
                EnvEnsureRequest(
                    ecosystem = EnvEcosystem.APT,
                    packages = listOf("curl"),
                ),
            )
        }

        when (result) {
            is EnvEnsureResult.ApprovalRequired -> assertEquals("需要用户审批系统级安装", result.message)
            is EnvEnsureResult.Installed -> fail("apt without allowSystem must require approval")
            is EnvEnsureResult.Failed -> fail("apt without allowSystem must map to approval, not failure")
        }
        val request = server.takeRequest(2, TimeUnit.SECONDS)
        assertNotNull(request)
        request ?: return
        val body = request.body.readUtf8()
        assertTrue(body.contains("\"ecosystem\":\"apt\""))
        assertTrue(body.contains("\"allowSystem\":false"))
    }

    @Test
    fun outboxListAndAckRoundTrip() {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {"ok":true,"count":2,"serverTime":105,"events":[
                  {"eventId":"evt-1","createdAt":100,"type":"watcher",
                   "watcherId":"w1","status":"changed","output":"value"},
                  {"eventId":"evt-2","createdAt":101,"type":"exec",
                   "runId":"run-1","status":"completed","exitCode":0,"outputTail":"ok"}
                ]}
                """.trimIndent(),
            ),
        )

        val page = runBlocking { client.listOutbox(node(), since = 50L) }

        assertEquals(2, page.events.size)
        assertEquals("evt-1", page.events[0].eventId)
        assertEquals("watcher", page.events[0].type)
        assertEquals("run-1", page.events[1].runId)
        val listRequest = server.takeRequest(2, TimeUnit.SECONDS)
        assertNotNull(listRequest)
        listRequest ?: return
        assertEquals("50", listRequest.requestUrl?.queryParameter("since"))
        assertEquals("Bearer " + token, listRequest.getHeader("Authorization"))

        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"ok":true,"acked":2}"""))
        val acked = runBlocking { client.ackOutbox(node(), listOf("evt-1", "evt-2")) }

        assertEquals(2, acked)
        val ackRequest = server.takeRequest(2, TimeUnit.SECONDS)
        assertNotNull(ackRequest)
        ackRequest ?: return
        assertEquals("/outbox/ack", ackRequest.path)
        val ackBody = ackRequest.body.readUtf8()
        assertTrue(ackBody.contains("\"eventIds\":[\"evt-1\",\"evt-2\"]"))
    }

    @Test
    fun pairingPayloadParsesBase64UrlAndNormalizesFingerprint() {
        val fingerprint = "ab".repeat(32)
        val pairingJson = """
            {"v":1,"host":"example.com","port":18765,
             "token":"0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
             "fp":"SHA256:$fingerprint","name":"my-linux"}
        """.trimIndent()
        val encoded = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(pairingJson.toByteArray(Charsets.UTF_8))

        val result = NodePairingPayload.parse(encoded)

        when (result) {
            is NodePairingResult.Success -> {
                val payload = result.payload
                assertEquals(1, payload.v)
                assertEquals("example.com", payload.host)
                assertEquals(18765, payload.port)
                assertEquals(fingerprint, payload.fingerprintHex())
                assertEquals("my-linux", payload.name)
                assertFalse(payload.toString().contains(payload.token))
            }
            is NodePairingResult.Failure -> fail("expected success: " + result.reason)
        }
    }

    @Test
    fun pairingPayloadRejectsInvalidFingerprint() {
        val pairingJson = """
            {"v":1,"host":"example.com","port":18765,
             "token":"0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
             "fp":"SHA256:not-a-fingerprint","name":"my-linux"}
        """.trimIndent()
        val encoded = Base64.getUrlEncoder().encodeToString(pairingJson.toByteArray(Charsets.UTF_8))

        val result = NodePairingPayload.parse(encoded)

        when (result) {
            is NodePairingResult.Success -> fail("invalid fingerprint must be rejected")
            is NodePairingResult.Failure -> assertTrue(result.reason.contains("fingerprint"))
        }
    }

    @Test
    fun execStreamDeliversStdoutAndExitOverWebSocket() {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"ok":true,"runId":"run-1","status":"running"}""",
            ),
        )
        server.enqueue(
            MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    webSocket.send("""{"type":"stdout","text":"hello","ts":100}""")
                    webSocket.send("""{"type":"exit","text":"","exitCode":0,"ts":101}""")
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(1000, null)
                }
            }),
        )

        val events = runBlocking {
            val session = client.startExec(
                node(),
                ExecRequest(kind = ExecKind.SHELL, command = "echo hello", runId = "run-1"),
            )
            try {
                withTimeout(5_000L) { session.events.take(2).toList() }
            } finally {
                session.close()
            }
        }

        assertEquals(2, events.size)
        val output = events[0]
        assertTrue(output is ExecEvent.Output)
        if (output is ExecEvent.Output) {
            assertEquals(ExecStream.STDOUT, output.stream)
            assertEquals("hello", output.text)
        }
        val exit = events[1]
        assertTrue(exit is ExecEvent.Exit)
        if (exit is ExecEvent.Exit) {
            assertEquals(0, exit.exitCode)
        }
        val startRequest = server.takeRequest(2, TimeUnit.SECONDS)
        assertNotNull(startRequest)
        startRequest ?: return
        assertEquals("/exec", startRequest.path)
        val socketRequest = server.takeRequest(2, TimeUnit.SECONDS)
        assertNotNull(socketRequest)
        socketRequest ?: return
        assertEquals("Bearer " + token, socketRequest.getHeader("Authorization"))
        assertTrue(socketRequest.path?.startsWith("/exec/run-1") == true)
    }

    @Test
    fun execReconnectsFromTheLastConsumedSequenceAndDeliversExitUnderBackpressure() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"ok":true,"runId":"run-resume","status":"running"}"""))
        server.enqueue(
            MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    webSocket.send("""{"type":"stdout","text":"initial","seq":1}""")
                    webSocket.close(1000, "disconnected")
                }
            }),
        )
        server.enqueue(
            MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    for (seq in 2..130) webSocket.send("""{"type":"stdout","text":"$seq","seq":$seq}""")
                    webSocket.send("""{"type":"exit","exitCode":7,"seq":131}""")
                }
            }),
        )
        val session = client.startExec(node(), ExecRequest(ExecKind.SHELL, command = "echo hello", runId = "run-resume"))

        val events = session.use {
            withTimeout(7_000) { it.events.onEach { delay(2) }.toList() }
        }

        assertEquals(131, events.size)
        assertEquals(7, (events.last() as? ExecEvent.Exit)?.exitCode)
        assertEquals("/exec", server.takeRequest(2, TimeUnit.SECONDS)?.path)
        assertEquals("/exec/run-resume?after=0", server.takeRequest(2, TimeUnit.SECONDS)?.path)
        assertEquals("/exec/run-resume?after=1", server.takeRequest(2, TimeUnit.SECONDS)?.path)
    }

    @Test
    fun lostExecSubmissionResponseChecksTheSameRunWithoutPostingAgain() = runBlocking {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        server.enqueue(MockResponse().setBody("""{"ok":true,"runId":"run-admitted","status":"running"}"""))

        client.startExec(node(), ExecRequest(ExecKind.SHELL, command = "echo hello", runId = "run-admitted")).use {
            assertEquals("run-admitted", it.runId)
        }

        val submitted = server.takeRequest(2, TimeUnit.SECONDS)
        val checked = server.takeRequest(2, TimeUnit.SECONDS)
        assertEquals("POST", submitted?.method)
        assertEquals("/exec", submitted?.path)
        assertEquals("GET", checked?.method)
        assertEquals("/exec/run-admitted", checked?.path)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun remoteRuntimeRecordsOwnerBeforeStartingExecWithRequestRunId() {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"ok":true,"runId":"run-owner"}"""))
        server.enqueue(
            MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    webSocket.send("""{"type":"exit","exitCode":0,"ts":1}""")
                    webSocket.close(1000, "done")
                }
            }),
        )
        val paired = node().copy(encryptedNodeToken = "fixture")
        val router = ComputeTargetRouter(
            nodeProvider = { listOf(paired) },
            snapshotProvider = {
                mapOf(
                    paired.nodeId to ComputeNodeSnapshot(
                        paired.nodeId,
                        io.zer0.muse.data.computenode.ComputeNodeStatus.ONLINE,
                        health = NodeHealth(packs = listOf("core")),
                    ),
                )
            },
        )
        val runtime = RemoteComputeRuntime(router, client)
        var recorded: Pair<String, String>? = null

        val outcome = runBlocking {
            runtime.execute(
                target = ComputeTarget.RemoteNode("node-test"),
                request = ExecRequest(kind = ExecKind.SHELL, command = "echo done", runId = "run-owner"),
                onRemoteExecStarted = { nodeId, runId ->
                    assertEquals(0, server.requestCount)
                    recorded = nodeId to runId
                },
            )
        }

        assertEquals(0, outcome.exitCode)
        assertEquals("node-test" to "run-owner", recorded)
        assertEquals("/exec", server.takeRequest(2, TimeUnit.SECONDS)?.path)
    }

    private fun node(): RemoteComputeNodeEntity = RemoteComputeNodeEntity(
        nodeId = "node-test",
        name = "test-node",
        connectionMode = "DIRECT_TLS",
        host = "127.0.0.1",
        daemonPort = server.port,
        authType = "PAIR_TOKEN",
        tlsFingerprint = "SHA256:" + "a".repeat(64),
    )
}
