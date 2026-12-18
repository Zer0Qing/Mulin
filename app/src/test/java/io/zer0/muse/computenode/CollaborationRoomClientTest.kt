package io.zer0.muse.computenode

import io.zer0.common.AppJson
import io.zer0.common.Hashing
import io.zer0.muse.data.computenode.RemoteComputeNodeEntity
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.KeyPairGenerator
import java.security.PublicKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.concurrent.TimeUnit

/**
 * 协作任务板客户端契约测试。
 *
 * 覆盖 envelope 签名、after 版本游标、错误码映射，以及控制器在断网时保留 opId、
 * 重连后原样重放并按上次 revision 续接的行为。token 与密钥都是测试内即时生成。
 */
class CollaborationRoomClientTest {

    @get:Rule val files = TemporaryFolder()

    private val node = RemoteComputeNodeEntity(nodeId = "node-collab-test")
    private val roomId = "11111111-2222-4333-8444-555555555555"
    private val taskId = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee"

    @Test
    fun pendingCreateIsBoundToTheOriginalComputerAndPairing() {
        val request = CollaborationRoomCreateRequest(opId = taskId, issuedAt = 1000L, title = "Board")
        CollaborationRoomCache.forNode(files.root, node).savePendingCreate(request)
        assertEquals(request, CollaborationRoomCache.forNode(files.root, node).pendingCreate())
        assertEquals(null, CollaborationRoomCache.forNode(files.root, node.copy(nodeId = "other")).pendingCreate())
        assertEquals(null, CollaborationRoomCache.forNode(files.root, node.copy(encryptedNodeToken = "rotated")).pendingCreate())
    }

    @Test
    fun roomRequestsAreSignedAndResumeFromTheLastRevision() = runBlocking {
        val device = TestDevice()
        MockWebServer().use { server ->
            val client = client(server)

            server.enqueue(MockResponse().setBody("""{"ok":true,"rooms":[{"roomId":"$roomId","title":"Board","revision":2,"taskCount":1,"openCount":1,"doneCount":0,"memberCount":1}]}"""))
            val rooms = client.collaborationRooms(node)
            assertEquals(1, rooms.size)
            assertEquals("/collaboration/rooms", server.takeRequest(2, TimeUnit.SECONDS)?.path)

            val create = CollaborationRoomCreateRequest(opId = "00000000-0000-4000-8000-000000000001", issuedAt = 1000L, title = "整理素材", deviceName = "TestPhone")
            server.enqueue(MockResponse().setBody(roomReply(1, "open", null)))
            client.collaborationCreateRoom(node, create, device::sign)
            val created = requireNotNull(server.takeRequest(2, TimeUnit.SECONDS))
            assertEquals("/collaboration/rooms", created.path)
            val createdEnvelope = AppJson.decodeFromString(CollaborationRoomEnvelope.serializer(), created.body.readUtf8())
            assertEnvelope(device, createdEnvelope, CollaborationRoomCreateRequest.serializer(), create)

            val op = CollaborationRoomOpRequest(
                opId = "00000000-0000-4000-8000-000000000002",
                issuedAt = 1001L,
                type = "claim",
                taskId = taskId,
                baseRevision = 1,
                deviceName = "TestPhone",
            )
            server.enqueue(MockResponse().setBody(roomReply(2, "claimed", device.fingerprint())))
            client.collaborationRoomOp(node, roomId, op, device::sign)
            val operated = requireNotNull(server.takeRequest(2, TimeUnit.SECONDS))
            assertEquals("/collaboration/rooms/$roomId/ops", operated.path)
            val opEnvelope = AppJson.decodeFromString(CollaborationRoomEnvelope.serializer(), operated.body.readUtf8())
            assertEnvelope(device, opEnvelope, CollaborationRoomOpRequest.serializer(), op)

            server.enqueue(MockResponse().setBody(roomReply(2, "claimed", device.fingerprint())))
            val resumed = client.collaborationRoom(node, roomId, after = 1)
            assertEquals(2, resumed.revision)
            assertEquals("/collaboration/rooms/$roomId?after=1", server.takeRequest(2, TimeUnit.SECONDS)?.path)

            server.enqueue(MockResponse().setResponseCode(409).setBody("""{"ok":false,"code":"COLLAB_STALE","message":"任务已被其他成员更新"}"""))
            val failure = runCatching { client.collaborationRoomOp(node, roomId, op.copy(opId = "00000000-0000-4000-8000-000000000003"), device::sign) }.exceptionOrNull()
            assertEquals(MuseNodeError.CONFLICT, (failure as? MuseNodeException)?.error)
            assertEquals("COLLAB_STALE", (failure as? MuseNodeException)?.serverCode)
        }
    }

    @Test
    fun controllerReplaysPendingOpWithTheSameOpIdAfterReconnect() = runBlocking {
        MockWebServer().use { server ->
            val device = TestDevice()
            val client = client(server)
            var sequence = 0
            val controller = CollaborationRoomController(
                node = node,
                client = client,
                deviceName = "TestPhone",
                cache = CollaborationRoomCache(File(files.newFolder("collab-cache"), "rooms")),
                sign = device::sign,
                fingerprint = device::fingerprint,
                now = { 2000L },
                newId = { "00000000-0000-4000-8000-00000000000${++sequence}" },
            )
            val claimed = CollaborationRoomTask(taskId = taskId, title = "复核", status = "claimed", owner = device.fingerprint(), revision = 2)
            val progressed = claimed.copy(status = "in_progress", progress = "已开始", revision = 3)

            server.enqueue(MockResponse().setBody(roomReply(2, listOf(claimed))))
            controller.openRoom(roomId)
            assertNotNull(controller.state.value.room)
            assertEquals("/collaboration/rooms/$roomId", server.takeRequest(2, TimeUnit.SECONDS)?.path)

            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
            controller.submit(type = "progress", task = claimed, draft = CollaborationRoomDraft(progress = "已开始"))
            assertEquals("network", controller.state.value.issue)
            assertEquals(1, controller.state.value.pendingCount)
            val failed = requireNotNull(server.takeRequest(2, TimeUnit.SECONDS))
            val failedOp = requireNotNull(decodeOp(failed.body.readUtf8()))
            assertEquals("progress", failedOp.type)

            server.enqueue(MockResponse().setBody(roomReply(3, listOf(progressed))))
            server.enqueue(MockResponse().setBody(roomReply(3, listOf(progressed))))
            controller.reconnect()
            val replayed = requireNotNull(server.takeRequest(2, TimeUnit.SECONDS))
            val replayedOp = requireNotNull(decodeOp(replayed.body.readUtf8()))
            assertEquals("/collaboration/rooms/$roomId/ops", replayed.path)
            assertEquals("pending op must reuse the same opId on retry", failedOp.opId, replayedOp.opId)
            assertEquals("/collaboration/rooms/$roomId?after=2", server.takeRequest(2, TimeUnit.SECONDS)?.path)
            assertEquals(0, controller.state.value.pendingCount)
            assertEquals(3, controller.state.value.room?.revision)
            assertEquals("in_progress", controller.state.value.room?.tasks?.firstOrNull()?.status)
        }
    }

    @Test
    fun lockedDeviceHoldsPendingOpsWithoutSending() = runBlocking {
        MockWebServer().use { server ->
            val device = TestDevice()
            var unlocked = false
            val controller = CollaborationRoomController(
                node = node,
                client = client(server),
                deviceName = "TestPhone",
                cache = CollaborationRoomCache(File(files.newFolder("collab-locked"), "rooms")),
                sign = device::sign,
                fingerprint = device::fingerprint,
                now = { 2000L },
                canSend = { unlocked },
            )
            server.enqueue(MockResponse().setBody(roomReply(1, emptyList())))
            controller.openRoom(roomId)
            assertEquals("locked", controller.state.value.issue)
            assertEquals(0, server.requestCount)

            unlocked = true
            server.enqueue(MockResponse().setBody(roomReply(1, emptyList())))
            controller.openRoom(roomId)
            assertNotNull(controller.state.value.room)
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun revokedRoomCancelsPendingOpsAndClosesRoom() = runBlocking {
        MockWebServer().use { server ->
            val device = TestDevice()
            val cache = CollaborationRoomCache(File(files.newFolder("collab-revoked"), "rooms"))
            var sequence = 0
            val controller = CollaborationRoomController(
                node = node,
                client = client(server),
                deviceName = "TestPhone",
                cache = cache,
                sign = device::sign,
                fingerprint = device::fingerprint,
                now = { 2000L },
                newId = { "00000000-0000-4000-8000-00000000001${++sequence}" },
            )
            server.enqueue(MockResponse().setBody(roomReply(1, emptyList())))
            controller.openRoom(roomId)
            val task = CollaborationRoomTask(taskId = taskId, title = "复核", status = "open", revision = 1)
            server.enqueue(MockResponse().setResponseCode(404).setBody("""{"ok":false,"code":"COLLAB_ROOM_IDENTITY","message":"room gone"}"""))
            controller.submit(type = "claim", task = task)

            assertEquals("revoked", controller.state.value.issue)
            assertEquals(null, controller.state.value.room)
            assertEquals(0, cache.pendingOps().size)
            assertEquals(null, cache.loadRoom(roomId))
        }
    }

    private fun client(server: MockWebServer) = MuseNodeClient(
        OkHttpClient(),
        NodeEndpointOverride(server.url("/").toString().trimEnd('/'), "synthetic-pair"),
    )

    private fun roomReply(revision: Int, tasks: List<CollaborationRoomTask>): String =
        AppJson.encodeToString(
            CollaborationRoomReply.serializer(),
            CollaborationRoomReply(
                ok = true,
                room = CollaborationRoom(roomId = roomId, title = "Board", revision = revision, tasks = tasks),
                revision = revision,
            ),
        )

    private fun roomReply(revision: Int, status: String, owner: String?): String =
        roomReply(revision, listOf(CollaborationRoomTask(taskId = taskId, title = "复核", status = status, owner = owner, revision = revision)))

    private fun decodeOp(body: String): CollaborationRoomOpRequest? {
        val envelope = AppJson.decodeFromString(CollaborationRoomEnvelope.serializer(), body)
        return AppJson.decodeFromString(CollaborationRoomOpRequest.serializer(), envelope.payload)
    }

    private fun <T> assertEnvelope(device: TestDevice, envelope: CollaborationRoomEnvelope, serializer: kotlinx.serialization.KSerializer<T>, expected: T) {
        assertEquals(Base64.getEncoder().encodeToString(device.publicKey.encoded), envelope.key)
        val verifier = Signature.getInstance("SHA256withECDSA").apply {
            initVerify(device.publicKey)
            update((COLLABORATION_ROOM_SIGNATURE_PREFIX + envelope.payload).toByteArray(Charsets.UTF_8))
        }
        assertTrue("envelope signature must verify with the device key", verifier.verify(Base64.getDecoder().decode(envelope.signature)))
        assertEquals(AppJson.encodeToString(serializer, expected), envelope.payload)
    }

    /** 测试设备密钥；生产路径的签名由 BotLiveNodeIdentity 提供，这里只模拟同一 envelope 格式。 */
    private class TestDevice {
        private val pair = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair()

        val publicKey: PublicKey = pair.public

        fun fingerprint(): String = Hashing.sha256Hex(publicKey.encoded)

        fun sign(payload: String): CollaborationRoomEnvelope = CollaborationRoomEnvelope(
            payload = payload,
            key = Base64.getEncoder().encodeToString(publicKey.encoded),
            signature = Base64.getEncoder().encodeToString(
                Signature.getInstance("SHA256withECDSA").run {
                    initSign(pair.private)
                    update((COLLABORATION_ROOM_SIGNATURE_PREFIX + payload).toByteArray(Charsets.UTF_8))
                    sign()
                },
            ),
        )
    }
}
