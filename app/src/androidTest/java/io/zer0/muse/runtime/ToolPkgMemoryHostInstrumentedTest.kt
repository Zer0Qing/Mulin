package io.zer0.muse.runtime

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.common.AppJson
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.plugin.PluginSessionContext
import io.zer0.muse.data.plugin.ToolPkgHost
import io.zer0.muse.data.plugin.ToolPkgMemoryPolicy
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.tools.DelegationOrigin
import io.zer0.muse.tools.ToolApprovalBridge
import io.zer0.muse.tools.ToolApprovalRouter
import io.zer0.muse.tools.ToolApprovalState
import io.zer0.muse.tools.ToolExecutionContext
import io.zer0.muse.tools.script.SkillEngineResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class ToolPkgMemoryHostInstrumentedTest {
    @Test fun signedPackageNeedsItsOwnLiveGrantsAndAnApprovedPreview() = runBlocking(Dispatchers.IO) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        MuseRuntime.ensureData(context).getOrThrow()
        val koin = GlobalContext.get()
        val host = requireNotNull(ToolPkgHost.current())
        val manager = host.manager
        val assistants = koin.get<AssistantRepository>()
        val sessions = koin.get<SessionRepository>()
        val approvals = koin.get<ToolApprovalRouter>()
        val original = approvals.delegate
        val id = UUID.randomUUID().toString()
        val file = fixture(context, id)
        val review = manager.reviewFromFile(file, allowToolPkg = true).getOrThrow()
        val draft = manager.installDraftFromFile(file, review.preview, allowToolPkg = true).getOrThrow()
        val assistantId = "memory-fixture-$id"
        assistants.upsert(AssistantEntity(id = assistantId, name = "Memory fixture"))
        val sessionId = sessions.createSession(assistantId)
        try {
            val signed = manager.signAndEnableDraft(draft.id).getOrThrow()
            val verified = requireNotNull(manager.loadVerifiedPlugin(signed.id))
            val origin = ToolExecutionContext(
                scope = assistantId,
                spaceId = host.settings.currentSpaceIdFlow.first(),
                assistantId = assistantId,
                sessionId = sessionId,
                mayUseMemory = { true },
                isToolPkgMemoryOriginCurrent = { true },
                delegationOrigin = DelegationOrigin(DelegationOrigin.Surface.CHAT, sessionId, assistantId, "turn", "anchor", "run"),
            )
            suspend fun call(json: String, source: ToolExecutionContext = origin): SkillEngineResult =
                withContext(PluginSessionContext(sessionId, source)) {
                    host.execute(verified.manifest, verified.entryCode, verified.tools.single().functionName, "[$json]", 10_000)
                }
            fun grant(capability: String, allowed: Boolean = true) {
                host.ledger.grantToolPkgMemory(signed.id, capability, allowed, verified.capabilities, signed.contentSha256)
            }
            fun result(output: SkillEngineResult): String {
                check(output is SkillEngineResult.Success) { output.toString() }
                return AppJson.parseToJsonElement(output.valueJson).jsonPrimitive.content
            }
            var decision: () -> ToolApprovalState = { ToolApprovalState.Denied() }
            approvals.delegate = object : ToolApprovalBridge {
                override suspend fun requestToolApproval(
                    toolName: String,
                    toolCallId: String,
                    argsPreview: String,
                    args: Map<String, Any?>,
                ): ToolApprovalState {
                    assertEquals(ToolPkgMemoryPolicy.APPROVAL, toolName)
                    assertTrue(args.values.any { "synthetic content" in it.toString() })
                    return decision()
                }
            }

            assertTrue(call("""{"op":"query"}""") is SkillEngineResult.Error)
            grant(ToolPkgMemoryPolicy.READ)
            assertEquals("0", result(call("""{"op":"query"}""")))
            assertTrue(call("""{"op":"create"}""") is SkillEngineResult.Error)
            grant(ToolPkgMemoryPolicy.WRITE)
            assertTrue(call("""{"op":"create"}""") is SkillEngineResult.Error)
            assertEquals("0", result(call("""{"op":"query"}""")))

            decision = {
                grant(ToolPkgMemoryPolicy.WRITE, false)
                ToolApprovalState.Approved()
            }
            assertTrue(call("""{"op":"create"}""") is SkillEngineResult.Error)
            assertEquals("0", result(call("""{"op":"query"}""")))

            grant(ToolPkgMemoryPolicy.WRITE)
            decision = { ToolApprovalState.Approved() }
            assertTrue(result(call("""{"op":"create"}""")).contains("fixture"))
            assertEquals("synthetic content", result(call("""{"op":"get"}""")))
            assertTrue(call("""{"op":"get","caller":"other"}""") is SkillEngineResult.Error)
            assertTrue(call("""{"op":"query"}""", origin.copy(spaceId = "$id-other")) is SkillEngineResult.Error)
            assertTrue(sessions.setSessionIgnoreMemory(sessionId, true))
            assertTrue(call("""{"op":"query"}""") is SkillEngineResult.Error)
            assertTrue(call("""{"op":"create"}""") is SkillEngineResult.Error)
        } finally {
            approvals.delegate = original
            manager.uninstall(draft.id).getOrThrow()
            sessions.deleteSession(sessionId)
            assistants.delete(assistantId)
            file.delete()
        }
    }

    private fun fixture(context: Context, id: String): File =
        File.createTempFile("toolpkg-memory-", ".toolpkg", context.cacheDir).also { file ->
            ZipOutputStream(file.outputStream()).use { zip ->
                val manifest = """
                    {"schema_version":1,"toolpkg_id":"fixture.memory.$id","version":"1.0.0","api_version":"1.2.0",
                    "display_name":{"en":"Memory fixture"},"subpackages":[{"id":"memory","entry":"memory.js","enabled_by_default":true}]}
                """.trimIndent()
                val script = """
                    /* METADATA
                    {"tools":[{"name":"fixture_memory","description":"Memory fixture","parameters":[
                    {"name":"op","type":"string","required":true},{"name":"caller","type":"string","required":false}]}]}
                    */
                    exports.fixture_memory=async ({op,caller})=>{
                      if(op==="query")return String((await Tools.Memory.query("*")).memories.length);
                      if(op==="get")return Tools.Memory.getByTitle({title:"fixture",callerCardId:caller});
                      return Tools.Memory.create("fixture","synthetic content");
                    };
                """.trimIndent()
                for ((name, content) in mapOf("manifest.json" to manifest, "memory.js" to script)) {
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(content.encodeToByteArray())
                    zip.closeEntry()
                }
            }
        }
}
