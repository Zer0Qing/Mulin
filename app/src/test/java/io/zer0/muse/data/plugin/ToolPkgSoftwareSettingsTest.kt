package io.zer0.muse.data.plugin

import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.provider.ProviderProbeFailure
import io.zer0.muse.data.provider.ProviderProbeResult
import io.zer0.muse.data.routing.UtilityModelBinding
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolPkgSoftwareSettingsTest {
    private val store = CardStore()
    private val cards = ToolPkgSoftwareSettingsCards(store)
    private val packageOwner = ToolPkgSettingsOwner("fixture", "signed-a", "space")

    @Test fun approvedCardLifecycleUsesTheSameRepositoryRows() = runBlocking {
        val approvals = mutableListOf<ToolPkgSettingsMethod>()
        suspend fun invoke(method: ToolPkgSettingsMethod, args: JsonObject = buildJsonObject {}) =
            cards.call(method, args, packageOwner, { approvals.add(it.method) }, {})
        val created = invoke(
            ToolPkgSettingsMethod.createCharacterCard,
            options {
                put("name", "  Sample  ")
                put("character_setting", "Synthetic profile")
                put("attached_tag_ids", """["demo"," demo ",""]""")
            },
        )
        val card = created.getValue("card").jsonObject
        val id = requireNotNull(card.string("id"))
        assertEquals("Sample", card.string("name"))
        assertEquals(JsonArray(listOf(JsonPrimitive("demo"))), card["attachedTagIds"])
        assertEquals(JsonNull, created["activeCharacterCardId"])
        assertEquals(card, invoke(ToolPkgSettingsMethod.getCharacterCard, id(id))["card"])
        val updated = invoke(
            ToolPkgSettingsMethod.updateCharacterCard,
            options(id) {
                put("description", "Local fixture")
                put("opening_statement", "Welcome")
            },
        )
        assertEquals("Local fixture", store.rows[id]?.summary)
        assertEquals(JsonArray(listOf(JsonPrimitive("description"), JsonPrimitive("opening_statement"))), updated["changedFields"])
        assertEquals(JsonPrimitive(id), invoke(ToolPkgSettingsMethod.setActiveCharacterCard, id(id))["activeCharacterCardId"])
        assertEquals(id, store.active)
        assertEquals(JsonNull, invoke(ToolPkgSettingsMethod.clearActiveCharacterCard)["activeCharacterCardId"])
        assertEquals("default", store.active)
        val exported = invoke(ToolPkgSettingsMethod.exportCharacterCardToTavernJson, id(id)).string("tavernJson")
        val imported = invoke(
            ToolPkgSettingsMethod.importCharacterCardFromTavernJson,
            buildJsonObject {
                put("tavernJson", exported)
            },
        )
        assertTrue(imported.bool("imported"))
        assertTrue(imported.getValue("card").jsonObject.string("id") != id)
        assertEquals(2, invoke(ToolPkgSettingsMethod.listCharacterCards).int("totalCount"))
        assertTrue(invoke(ToolPkgSettingsMethod.deleteCharacterCard, id(id)).bool("deleted"))
        assertFalse(id in store.rows)
        assertEquals(
            listOf(
                ToolPkgSettingsMethod.createCharacterCard,
                ToolPkgSettingsMethod.updateCharacterCard,
                ToolPkgSettingsMethod.setActiveCharacterCard,
                ToolPkgSettingsMethod.clearActiveCharacterCard,
                ToolPkgSettingsMethod.importCharacterCardFromTavernJson,
                ToolPkgSettingsMethod.deleteCharacterCard,
            ),
            approvals,
        )
    }

    @Test fun cancelledDeclinedAndRevokedWritesLeaveNoCard() = runBlocking {
        val args = options { put("name", "Fixture") }
        var approved = false
        for (failure in listOf(IllegalStateException("Declined"), CancellationException("Cancelled"))) {
            val rejected = runCatching {
                cards.call(ToolPkgSettingsMethod.createCharacterCard, args, packageOwner, { throw failure }, {})
            }
            assertEquals(failure, rejected.exceptionOrNull())
            assertEquals(setOf("default"), store.rows.keys)
        }
        val revoked = runCatching {
            cards.call(ToolPkgSettingsMethod.createCharacterCard, args, packageOwner, { approved = true }, {
                check(!approved) { "Permission revoked" }
            })
        }
        assertTrue(revoked.isFailure)
        assertEquals(setOf("default"), store.rows.keys)
    }

    @Test fun invalidAndForeignTargetsFailBeforeNativeApproval() = runBlocking {
        val foreignOwners = listOf(
            ToolPkgSettingsOwner("elsewhere", "signed-a", "space"),
            ToolPkgSettingsOwner("fixture", "signed-b", "space"),
            ToolPkgSettingsOwner("fixture", "signed-a", "other-space"),
        )
        val attempts = foreignOwners.map { id(it.newId()) } + id("default")
        for (parameters in attempts) {
            assertTrue(
                runCatching {
                    cards.call(ToolPkgSettingsMethod.getCharacterCard, parameters, packageOwner, { throw AssertionError() }, {})
                }.exceptionOrNull() is IllegalArgumentException,
            )
        }
        val malformed = listOf(
            options { put("name", " ") },
            options {
                put("name", "Fixture")
                put("attached_tag_ids", "[17]")
            },
            options {
                put("name", "Fixture")
                put("allowed_packages", "[\"foreign\"]")
            },
        )
        for (parameters in malformed) {
            assertTrue(
                runCatching {
                    cards.call(ToolPkgSettingsMethod.createCharacterCard, parameters, packageOwner, { throw AssertionError() }, {})
                }.exceptionOrNull() is IllegalArgumentException,
            )
        }
        assertEquals(setOf("default"), store.rows.keys)
    }

    @Test fun changeAfterReviewPreviewDoesNotReplaceFreshNativeData() = runBlocking {
        val id = packageOwner.newId()
        store.rows[id] = AssistantEntity(id, "Before")
        val result = runCatching {
            cards.call(ToolPkgSettingsMethod.updateCharacterCard, options(id) { put("name", "Plugin edit") }, packageOwner, {
                store.rows[id] = requireNotNull(store.rows[id]).copy(name = "Native edit")
            }, {})
        }
        assertTrue(result.isFailure)
        assertEquals("Native edit", store.rows[id]?.name)
    }

    @Test fun methodsDeclareIndependentPrivilegesAtEachVersion() {
        val source = """
            const s = Tools["SoftwareSettings"];
            s.getCharacterCard(id); s.createCharacterCard(options); s.testModelConfigConnection(id);
            s.executeSandboxScriptDirect();
        """.trimIndent()
        for (version in listOf("1.0.0", "1.0.1", "1.1.0", "1.2.0")) {
            assertEquals(
                setOf(SETTINGS_READ, SETTINGS_WRITE, SETTINGS_TEST, PluginCapabilityGateway.RUNTIME_LONG),
                ToolPkgFeatures(listOf(source), version, false).capabilities,
            )
        }
    }

    @Test fun modelReceiptsExposeOwnDraftsAndDoNotLeakProviderCredentials() = runBlocking {
        val models = ModelStore()
        val handler = ToolPkgSoftwareSettingsModels(models) { _, _ -> throw AssertionError("Unexpected probe") }
        val foreign = ProviderConfig("foreign", "Unrelated")
        models.rows[foreign.id] = foreign
        suspend fun call(method: ToolPkgSettingsMethod, args: JsonObject = buildJsonObject {}) =
            handler.call(method, args, packageOwner, {}, {})

        val created = call(
            ToolPkgSettingsMethod.createModelConfig,
            options {
                put("name", "Draft")
                put("model_name", "fixture-model")
            },
        )
        assertTrue(created.bool("created"))
        val model = created.getValue("config").jsonObject
        val id = requireNotNull(model.string("id"))
        assertFalse(requireNotNull(models.rows[id]).enabled)
        val own = requireNotNull(models.rows[id]).copy(apiKey = "fixture-private-value", baseUrl = "https://fixture.invalid")
        models.rows[id] = own
        val listed = call(ToolPkgSettingsMethod.listModelConfigs)
        assertEquals(1, listed.int("totalConfigCount"))
        assertFalse(listed.toString().contains(own.apiKey))
        assertFalse(listed.toString().contains(own.baseUrl))
        assertFalse(listed.toString().contains(foreign.displayName))
        assertTrue(
            runCatching {
                call(ToolPkgSettingsMethod.deleteModelConfig, buildJsonObject { put("configId", id) })
            }.isFailure,
        )
        assertEquals(own, models.rows[id])
    }

    @Test fun modelProbeIsCalledOnlyAfterApprovalAndLeaseRecheck() = runBlocking {
        val models = ModelStore()
        val id = packageOwner.newId()
        models.rows[id] = ProviderConfig(
            id, "Synthetic provider", baseUrl = "https://fixture.invalid",
            apiKey = "fixture-private-value", models = listOf(Model(id = "synthetic", providerId = id)),
        )
        var probeCount = 0
        var passed = false
        val handler = ToolPkgSoftwareSettingsModels(models) { _, model ->
            probeCount++
            if (passed) {
                ProviderProbeResult.Replied(model.id)
            } else {
                ProviderProbeResult.Failed(ProviderProbeFailure.NO_VISIBLE_REPLY)
            }
        }
        val args = buildJsonObject {
            put("configId", id)
            put("modelIndex", "3")
        }
        val method = ToolPkgSettingsMethod.testModelConfigConnection
        assertTrue(runCatching { handler.call(method, args, packageOwner, { error("Declined") }, {}) }.isFailure)
        assertTrue(runCatching { handler.call(method, args, packageOwner, {}, { error("Revoked") }) }.isFailure)
        assertEquals(0, probeCount)
        val failed = handler.call(method, args, packageOwner, {}, {})
        assertFalse(failed.bool("success"))
        assertFalse(failed.bool("verified"))
        assertEquals(1, failed.int("failedTests"))
        assertEquals(0, failed.int("actualModelIndex"))
        assertEquals(3, failed.int("requestedModelIndex"))
        passed = true
        val verified = handler.call(method, args, packageOwner, {}, {})
        assertTrue(verified.bool("success"))
        assertTrue(verified.bool("verified"))
        assertEquals(2, probeCount)
    }

    @Test fun subpackageReceiptsUseLiveStateAndHoldTheirOwnScope() = runBlocking {
        val row = ToolPkgSettingsSubpackage("child", false, false, 2)
        var current = row
        var writes = 0
        var approvals = 0
        val store = object : ToolPkgSettingsSubpackageStore {
            override fun entries() = listOf(current)
            override suspend fun setEnabled(before: ToolPkgSettingsSubpackage, enabled: Boolean) {
                check(current == before)
                writes++
                current = before.copy(enabled = enabled)
            }
        }
        val adapter = ToolPkgSoftwareSettingsPackages(store)
        suspend fun toggle(name: String, enabled: Boolean, recheck: suspend () -> Unit = {}) = adapter.setEnabled(
            buildJsonObject {
                put("packageName", name)
                put("enabled", enabled)
            },
            {
                approvals++
                assertEquals(enabled, it.enableSubpackage)
            },
            recheck,
        )
        assertEquals(1, adapter.list().int("totalCount"))
        assertTrue(runCatching { toggle("foreign:child", true) }.isFailure)
        assertEquals(0, approvals)
        assertTrue(runCatching { toggle("child", true) { error("Revoked") } }.isFailure)
        assertEquals(0, writes)
        val enabled = toggle("child", true)
        assertEquals(false, enabled.bool("previousEnabled"))
        assertEquals(true, enabled.bool("currentEnabled"))
        toggle("child", true)
        assertEquals(1, writes)
        toggle("child", false)
        assertFalse(current.enabled)
        assertEquals(3, approvals)
    }

    @Test fun mcpRestartsOnlyTheNativeSelectedTargetAndRedactsTheReceipt() = runBlocking {
        val called = mutableListOf<String>()
        var result = ToolPkgMcpStatus.READY
        val adapter = ToolPkgSoftwareSettingsMcp(
            targets = {
                listOf(
                    ToolPkgMcpTarget("Fixture A") { _, _ ->
                        called += "a"
                        ToolPkgMcpStatus.READY
                    },
                    ToolPkgMcpTarget("Fixture B") { timeout, recheck ->
                        assertEquals(45_000L, timeout)
                        recheck()
                        called += "b"
                        result
                    },
                )
            },
            now = { 0L },
        )
        val args = buildJsonObject { put("timeoutMs", "900000") }
        assertTrue(runCatching { adapter.call(args, { null }, {}) }.isFailure)
        assertTrue(runCatching { adapter.call(args, { 1 }, { error("Revoked") }) }.isFailure)
        assertTrue(called.isEmpty())
        val ok = adapter.call(args, { review ->
            assertEquals(listOf("Fixture A", "Fixture B"), review.choices)
            1
        }, {})
        assertEquals(1, ok.int("successCount"))
        assertFalse(ok.toString().contains("Fixture"))
        assertEquals(listOf("b"), called)
        result = ToolPkgMcpStatus.TIMED_OUT
        val timeout = adapter.call(args, { 1 }, {})
        assertTrue(timeout.bool("timedOut"))
        assertEquals(0, timeout.int("successCount"))
        val empty = ToolPkgSoftwareSettingsMcp({ emptyList() }, { 0L })
        assertTrue(
            runCatching {
                empty.call(args, { review ->
                    assertEquals(emptyList<String>(), review.choices)
                    null
                }, {})
            }.isFailure,
        )
        assertEquals(listOf("b", "b"), called)
    }

    @Test fun commitGateRejectsStaleSpaceAndRequestsCancelledWhileWaitingForLocks() = runBlocking {
        var checks = 0
        val request = Job()
        val lease = ToolPkgSettingsCommit(request, "space" to 5L) { checks++ }
        assertTrue(runCatching { lease.checkStore("space", 6L, enabled = true) }.isFailure)
        assertTrue(runCatching { lease.checkStore("space", 5L, enabled = false) }.isFailure)
        assertEquals(0, checks)
        lease.checkStore("space", 5L, enabled = true)
        assertEquals(1, checks)
        request.cancel()
        withContext(NonCancellable) {
            assertTrue(runCatching { lease.checkStore("space", 5L, enabled = true) }.exceptionOrNull() is CancellationException)
        }
        assertEquals(1, checks)
    }

    private fun id(id: String) = buildJsonObject { put("characterCardId", id) }
    private fun options(id: String? = null, values: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit) = buildJsonObject {
        id?.let { put("characterCardId", it) }
        put("options", buildJsonObject(values))
    }

    private class CardStore : ToolPkgSettingsCardStore {
        val default = AssistantEntity("default", "Default")
        val rows = mutableMapOf("default" to default)
        var active = "default"
        override suspend fun find(id: String) = rows[id]
        override suspend fun defaultCard() = default
        override suspend fun list() = rows.values.toList()
        override suspend fun activeId() = active
        override suspend fun insert(card: AssistantEntity, authorize: suspend () -> Unit) {
            authorize()
            check(rows.putIfAbsent(card.id, card) == null)
        }
        override suspend fun replace(before: AssistantEntity, after: AssistantEntity, authorize: suspend () -> Unit) {
            authorize()
            check(rows.replace(before.id, before, after))
        }
        override suspend fun delete(card: AssistantEntity, authorize: suspend () -> Unit) {
            authorize()
            check(active != card.id)
            check(rows.remove(card.id, card))
        }
        override suspend fun select(expected: String, target: AssistantEntity, authorize: suspend () -> Unit) {
            authorize()
            check(active == expected && target == rows[target.id])
            active = target.id
        }
    }

    private class ModelStore : ToolPkgSettingsModelStore {
        val rows = mutableMapOf<String, ProviderConfig>()
        val purposes = mutableMapOf<ToolPkgModelPurpose, UtilityModelBinding>()
        override suspend fun configs() = rows.values.toList()
        override suspend fun bindings() = purposes.toMap()
        override suspend fun insert(draft: ProviderConfig) = rows.putIfAbsent(draft.id, draft) == null
        override suspend fun update(before: ProviderConfig, after: ProviderConfig) {
            check(rows.replace(before.id, before, after))
        }
        override suspend fun delete(draft: ProviderConfig) {
            check(rows.remove(draft.id, draft))
        }
        override suspend fun select(
            purpose: ToolPkgModelPurpose,
            config: ProviderConfig,
            modelId: String,
            previous: UtilityModelBinding?,
        ) {
            check(rows[config.id] == config && purposes[purpose] == previous)
            purposes[purpose] = UtilityModelBinding(config.id, modelId)
        }
    }
}
