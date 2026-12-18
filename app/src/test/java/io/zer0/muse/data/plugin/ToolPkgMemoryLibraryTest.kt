package io.zer0.muse.data.plugin

import io.zer0.common.AppJson
import io.zer0.muse.tools.DelegationOrigin
import io.zer0.muse.tools.ToolExecutionContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicBoolean

class ToolPkgMemoryLibraryTest {
    @get:Rule val temp = TemporaryFolder()
    private val scope = ToolPkgMemoryScope("toolpkg-test", "example", "signer", "card", "space")
    private val now = Instant.parse("2026-10-01T12:00:59.999Z").toEpochMilli()
    private val library = ToolPkgMemoryLibrary

    private fun args(json: String) = ToolPkgMemoryArgs(AppJson.decodeFromString(JsonObject.serializer(), json))

    private fun create(records: ToolPkgMemoryRecords, title: String, content: String = "fixture", folder: String = "") = library.change(
        ToolPkgMemoryMethod.CREATE,
        records,
        ToolPkgMemoryArgs(
            JsonObject(
                mapOf(
                    "title" to JsonPrimitive(title),
                    "content" to JsonPrimitive(content),
                    "folderPath" to JsonPrimitive(folder),
                ),
            ),
        ),
        now,
    ).records

    @Test fun exactTitlesAndUpdatesDoNotOverwriteDuplicates() {
        val records = create(create(ToolPkgMemoryRecords(), "A", "first"), "A notes", "second")
        assertEquals(JsonPrimitive("first"), library.get(records, args("""{"title":"A","chunkIndex":2}""")))
        assertThrows(IllegalArgumentException::class.java) { library.get(records, args("""{"title":"a"}""")) }
        assertThrows(IllegalStateException::class.java) { create(records, "A", "replacement") }
        assertThrows(IllegalStateException::class.java) {
            library.change(ToolPkgMemoryMethod.UPDATE, records, args("""{"oldTitle":"A","newTitle":"A notes"}"""), now)
        }
        val update = library.change(
            ToolPkgMemoryMethod.UPDATE,
            records,
            args("""{"oldTitle":"A","newTitle":"Renamed","content":"new","credibility":0.8,"tags":"one,two"}"""),
            now,
        )
        assertEquals("first", (update.before as? JsonObject)?.get("content")?.let { (it as? JsonPrimitive)?.content })
        assertEquals(records.byTitle("A").id, update.records.byTitle("Renamed").id)
        assertEquals(listOf("one", "two"), update.records.byTitle("Renamed").tags)
    }

    @Test fun queryUsesTimeFolderWildcardThresholdAndIsolatedSnapshot() {
        val records = create(
            create(
                create(ToolPkgMemoryRecords(), "A", "error while waiting for timeout", "dev/net"),
                "B",
                "other error then timeout",
                "dev",
            ),
            "C",
            "timeout",
            "development",
        )
        val snapshots = ToolPkgMemoryLibrary.ToolPkgMemorySnapshots()
        val options = args(
            """{"query":"error*timeout|timeout","threshold":1,"folderPath":"dev","snapshotId":"fixture",
                "startTime":"2026-10-01 12:00","endTime":"2026-10-01 12:00","limit":1}""",
        )
        fun search(target: ToolPkgMemoryScope = scope) = library.query(records, options, ZoneOffset.UTC, snapshots, target)
        val first = search()
        assertEquals(JsonPrimitive(true), first["snapshotCreated"])
        assertEquals(JsonPrimitive("fixture"), first["snapshotId"])
        assertEquals(JsonPrimitive(0), first["excludedBySnapshotCount"])
        val second = search()
        assertEquals(JsonPrimitive(false), second["snapshotCreated"])
        assertEquals(JsonPrimitive(1), second["excludedBySnapshotCount"])
        assertTrue(first["memories"] != second["memories"])
        assertEquals(JsonArray(emptyList()), search()["memories"])
        assertEquals(first, search(scope.copy(spaceId = "other")))
        val all = library.query(records, args("""{"query":"*","limit":1}"""), ZoneOffset.UTC, snapshots, scope)
        val hit = (all["memories"] as? JsonArray)?.single() as? JsonObject
        assertEquals(JsonPrimitive("error whil..."), hit?.get("content"))
    }

    @Test fun moveSelectsTitleAndFolderIntersection() {
        val records = create(
            create(
                create(ToolPkgMemoryRecords(), "A", folder = "work/team"),
                "B",
                folder = "other",
            ),
            "C",
            folder = "work",
        )
        val moved = library.change(
            ToolPkgMemoryMethod.MOVE,
            records,
            args("""{"titles":["A","B"],"sourceFolderPath":"work","targetFolderPath":""}"""),
            now,
        )
        assertEquals("", moved.records.byTitle("A").folderPath)
        assertEquals("other", moved.records.byTitle("B").folderPath)
        assertEquals("work", moved.records.byTitle("C").folderPath)
    }

    @Test fun linksUseStableNodeIdsAndRejectAmbiguousOrDeletedReferences() {
        val records = create(create(ToolPkgMemoryRecords(), "A"), "B")
        val linked = library.change(
            ToolPkgMemoryMethod.LINK,
            records,
            args("""{"sourceTitle":"A","targetTitle":"B","weight":1.7}"""),
            now,
        ).finalizeLinkId(91)
        val second = library.change(
            ToolPkgMemoryMethod.LINK,
            linked,
            args("""{"sourceTitle":"A","targetTitle":"B","linkType":"explains"}"""),
            now,
        ).finalizeLinkId(92)
        assertEquals(JsonPrimitive(2), library.queryLinks(second, args("{}"))["totalCount"])
        assertThrows(IllegalArgumentException::class.java) {
            library.change(ToolPkgMemoryMethod.DELETE_LINK, second, args("""{"sourceTitle":"A","targetTitle":"B"}"""), now)
        }
        val update = library.change(
            ToolPkgMemoryMethod.UPDATE_LINK,
            second,
            args("""{"linkId":91,"newLinkType":"follows","description":"fixture","weight":-1}"""),
            now,
        )
        assertEquals(JsonPrimitive(0.0), (update.result as? JsonObject)?.get("weight"))
        val rename = library.change(ToolPkgMemoryMethod.UPDATE, update.records, args("""{"oldTitle":"A","newTitle":"C"}"""), now)
        assertEquals(JsonPrimitive(2), library.queryLinks(rename.records, args("""{"sourceTitle":"C"}"""))["totalCount"])
        val delete = library.change(ToolPkgMemoryMethod.DELETE_LINK, rename.records, args("""{"linkId":91}"""), now)
        val removed = library.change(ToolPkgMemoryMethod.DELETE, delete.records, args("""{"title":"B"}"""), now)
        assertTrue(removed.records.links.isEmpty())
        assertThrows(IllegalArgumentException::class.java) {
            library.change(ToolPkgMemoryMethod.UPDATE_LINK, removed.records, args("""{"linkId":92,"weight":1}"""), now)
        }
    }

    @Test fun declaredReadAndWriteGrantsAreDistinctAndBoundToSignedIdentity() {
        val capabilities = ToolPkgMemoryPolicy.capabilitiesIn("Tools.Memory.query('*'); Tools.Memory['updateLink'](options);")
        assertEquals(ToolPkgMemoryPolicy.capabilities, capabilities)
        assertEquals(setOf(ToolPkgMemoryPolicy.READ), ToolPkgMemoryPolicy.capabilitiesIn("Tools.Memory.getByTitle('one');"))
        assertEquals(setOf(ToolPkgMemoryPolicy.WRITE), ToolPkgMemoryPolicy.capabilitiesIn("Tools.Memory.create('one','two');"))
        val grant = PluginCapabilityGrant(allowed = true, packageIdentity = "signature")
        assertTrue(ToolPkgMemoryPolicy.isExplicit(grant, "signature"))
        assertFalse(ToolPkgMemoryPolicy.isExplicit(grant.copy(allowed = false), "signature"))
        assertFalse(ToolPkgMemoryPolicy.isExplicit(grant.copy(decidedBy = "install-auto"), "signature"))
        assertFalse(ToolPkgMemoryPolicy.isExplicit(grant, "new-signature"))
        assertFalse(ToolPkgMemoryPolicy.isExplicit(grant, null))
    }

    @Test fun memoryLedgerRequiresAnExplicitPackageGrantAndPersistsRevocation() {
        val file = temp.root.resolve("permissions.json")
        val id = "toolpkg-fixture"
        val identity = "a".repeat(64)
        val other = "b".repeat(64)
        val read = ToolPkgMemoryPolicy.READ
        val write = ToolPkgMemoryPolicy.WRITE
        val gateway = PluginCapabilityGateway(file)
        gateway.seedFromDeclaration(id, listOf(read))
        gateway.approveDeclaration(id, listOf(read, write))
        assertFalse(ToolPkgMemoryPolicy.isExplicit(gateway.permissionView(id).grants[read], identity))
        assertFalse(ToolPkgMemoryPolicy.isExplicit(gateway.permissionView(id).grants[write], identity))
        assertThrows(IllegalArgumentException::class.java) {
            gateway.grant(id, read, true, listOf(read, write), PluginPermissionTier.SESSION)
        }
        gateway.grantToolPkgMemory(id, read, true, listOf(read, write), identity)
        val persisted = PluginCapabilityGateway(file)
        assertTrue(ToolPkgMemoryPolicy.isExplicit(persisted.permissionView(id).grants[read], identity))
        assertFalse(ToolPkgMemoryPolicy.isExplicit(persisted.permissionView(id).grants[read], other))
        assertFalse(ToolPkgMemoryPolicy.isExplicit(persisted.permissionView(id).grants[write], identity))
        persisted.grantToolPkgMemory(id, read, false, listOf(read, write), identity)
        assertFalse(ToolPkgMemoryPolicy.isExplicit(PluginCapabilityGateway(file).permissionView(id).grants[read], identity))
    }

    @Test fun originCannotBeFakedByAnExplicitCallerOrSubagent() {
        val foreground = AtomicBoolean(true)
        val enabled = AtomicBoolean(true)
        val chat = ToolExecutionContext(
            scope = "card",
            spaceId = "space",
            assistantId = "card",
            sessionId = "origin",
            delegationOrigin = DelegationOrigin(DelegationOrigin.Surface.CHAT, "origin", "card", "turn", "anchor", "run"),
            mayUseMemory = enabled::get,
            isToolPkgMemoryOriginCurrent = foreground::get,
        )
        val origin = ToolPkgMemoryOrigin.require(PluginSessionContext("origin", chat), "card")
        assertTrue(origin.isCurrent())
        assertThrows(IllegalStateException::class.java) {
            ToolPkgMemoryOrigin.require(PluginSessionContext("origin", chat), "another")
        }
        assertThrows(IllegalStateException::class.java) {
            ToolPkgMemoryOrigin.require(PluginSessionContext("origin", chat.copy(isSubagentContext = true)), null)
        }
        foreground.set(false)
        assertFalse(origin.isCurrent())
        foreground.set(true)
        enabled.set(false)
        assertFalse(origin.isCurrent())
    }

    @Test fun revocationCancelsTheWaitingApproval() = runTest {
        val revoked = AtomicBoolean(false)
        val closed = CompletableDeferred<Unit>()
        val result = async {
            runCatching {
                withToolPkgMemoryApproval({ check(!revoked.get()) { "revoked" } }) {
                    try {
                        revoked.set(true)
                        kotlinx.coroutines.awaitCancellation()
                    } finally {
                        closed.complete(Unit)
                    }
                }
            }
        }
        assertEquals("revoked", result.await().exceptionOrNull()?.message)
        result.cancelAndJoin()
        assertTrue(closed.isCompleted)
    }
}
