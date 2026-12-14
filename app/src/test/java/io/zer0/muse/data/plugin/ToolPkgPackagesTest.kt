package io.zer0.muse.data.plugin

import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ToolPkgPackagesTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun signedArchiveBindsDefaultsAliasesAndBothTemplatePayloads() {
        val file = archive("1.2.0")
        val loaded = load(file)
        val keys = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
        val envelope = PluginSignature("fixture", Base64.getEncoder().encodeToString(keys.public.encoded), "", "SHA256withECDSA")
        val pending = loaded.copy(manifest = loaded.manifest.copy(signature = envelope))
        val signature = Signature.getInstance(envelope.algorithm).run {
            initSign(keys.private)
            update(PluginSecurityGate.signaturePayload(pending))
            Base64.getEncoder().encodeToString(sign())
        }
        val signed = pending.copy(manifest = pending.manifest.copy(signature = envelope.copy(signature = signature)))
        val trusted = mapOf("fixture" to envelope.publicKey)
        assertTrue(PluginSecurityGate.review(signed, trusted).isInstallable)
        val bundle = ToolPkgBundle.decode(signed.extraFiles)
        val parts = ToolPkgSubpackages.from(bundle, signed.entryCode, signed.manifest.tools)
        assertEquals("1.2.0", bundle.api)
        assertFalse(signed.manifest.enabled)
        assertFalse(parts.enabled("First", emptyMap()))
        assertTrue(parts.enabled("SECOND", emptyMap()))
        assertEquals("second_ping", parts.resolve("second", "ping")?.alias)
        assertEquals(listOf("second_ping"), parts.available(signed.manifest.tools, emptyMap()).map { it.name })
        assertEquals(listOf("ping"), parts.available(signed.manifest.tools, mapOf("first" to true, "second" to false)).map { it.name })
        assertTrue(ToolPkgSubpackages.guardedCode(signed.entryCode).contains("toolpkg_subpackage"))
        val verified = PluginManager.VerifiedPlugin(
            signed.manifest.id,
            signed.manifest,
            signed.manifest.capabilities,
            signed.manifest.tools,
            signed.entryCode,
            signed.extraFiles,
            PluginSecurityGate.contentSha256(signed),
            file,
        )
        val workflow = ToolPkgTemplateAssets.readWorkflow(verified, bundle.resources.first())
        val copied = workflow.imported("quick_chat", 5)
        assertEquals("false", copied["enabled"].toString())
        assertNotEquals("seed", copied.string("id"))
        assertEquals("send_message_to_ai", ((workflow.nodes[1] as? JsonObject)?.string("actionType")))
        assertEquals(1, workflow.connections.size)
        val stage = temp.newFolder()
        val workspace = ToolPkgTemplateAssets.readProject(verified, bundle.resources.last(), stage)
        assertTrue(workspace.files.any { it.path == ".operit/config.json" })
        assertEquals(2, ToolPkgTemplateAssets.writeProject(verified, bundle.resources.last(), temp.root, stage) {})
        assertEquals("sample\n", File(stage, "README.md").readText())
        assertEquals("template_try", workspace.config.string("projectType"))
        assertFalse(File(stage, "should-not-exist").exists())
        file.appendBytes(byteArrayOf(7))
        assertFalse(PluginSecurityGate.review(signed, trusted).isInstallable)
    }

    @Test fun signedLegacyWrapperPreservesItsToolChoicesAndAllPinnedVersionsConvert() {
        for (api in listOf("1.0.0", "1.0.1", "1.1.0", "1.2.0")) {
            val loaded = load(archive(api))
            val bundle = ToolPkgBundle.decode(loaded.extraFiles)
            val older = ToolPkgSubpackages.from(bundle.copy(subpackages = null), loaded.entryCode, loaded.manifest.tools)
            assertEquals(api, bundle.api)
            assertEquals(2, older.available(loaded.manifest.tools, emptyMap()).size)
            val patched = ToolPkgSubpackages.guardedCode(loaded.entryCode)
            assertEquals(patched, ToolPkgSubpackages.guardedCode(patched))
            assertEquals(1, older.available(loaded.manifest.tools, mapOf("second" to false)).size)
        }
    }

    @Test fun dependencyResolutionDistinguishesMissingAndAmbiguousSubpackages() {
        val left = load(archive("1.0.0", "synthetic.left"))
        val right = load(archive("1.0.0", "synthetic.right"))
        val installations = listOf(left, right).associateBy { it.manifest.id }
        val resolver = ToolPkgSubpackageDependencies(
            installations.values.map {
                PluginManager.InstalledPlugin(
                    id = it.manifest.id, name = it.manifest.name, version = it.manifest.version,
                    author = "", description = "", entry = it.manifest.entry, kind = "tool", trust = it.manifest.trust,
                    enabled = true, installationConfirmed = true, installedAt = 0, toolPkgApi = "1.0.0",
                )
            },
        ) { installed ->
            installations[installed.id]?.let { loaded ->
                val bundle = ToolPkgBundle.decode(loaded.extraFiles)
                bundle to ToolPkgSubpackages.from(bundle, loaded.entryCode, loaded.manifest.tools)
            }
        }
        assertEquals(null, resolver.resolve("missing"))
        assertThrows(IllegalStateException::class.java) { resolver.resolve("second") }
        assertEquals(left.manifest.id, resolver.resolve("synthetic.left:second")?.installation?.id)
        assertEquals(right.manifest.id, resolver.resolve("synthetic.right")?.installation?.id)
    }

    @Test fun workflowValidationRejectsExecutableScriptsInvalidEdgesAndCycles() {
        assertThrows(IllegalArgumentException::class.java) {
            ToolPkgTemplateAssets.workflow(
                WORKFLOW.replace("\"actionType\"", "\"jsCode\":\"arbitrary\",\"actionType\"").encodeToByteArray(),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            ToolPkgTemplateAssets.workflow(
                WORKFLOW.replace("\"targetNodeId\":\"execute\"", "\"targetNodeId\":\"missing\"").encodeToByteArray(),
            )
        }
        assertThrows(IllegalStateException::class.java) {
            ToolPkgTemplateAssets.workflow(
                WORKFLOW.replace("\"targetNodeId\":\"execute\"", "\"targetNodeId\":\"trigger\"").encodeToByteArray(),
            )
        }
    }

    private fun load(file: File): PluginPackageLoader.LoadedPluginPackage =
        (PluginPackageLoader.loadToolPkgFile(file) as? PluginPackageLoader.Result.Ok)?.package_
            ?: error("Fixture failed validation: ${PluginPackageLoader.loadToolPkgFile(file)}")

    private fun archive(api: String, id: String = "synthetic.templates"): File = temp.newFile().also { file ->
        val manifest = """
            {"toolpkg_id":"$id","version":"1.0.0","api_version":"$api","enabled_by_default":false,
             "main":"main.js","subpackages":[{"id":"first","entry":"first.js"},
              {"id":"second","entry":"second.js","enabled_by_default":true}],
             "workflow_templates":[{"id":"quick_chat","resource_key":"workflow"}],
             "workspace_templates":[{"id":"quick_start","resource_key":"project","project_type":"template_try"}],
             "resources":[{"key":"workflow","path":"workflow.json"},{"key":"project","path":"project","mime":"inode/directory"}]}
        """.trimIndent()
        val tool = "/* METADATA {\"tools\":[{\"name\":\"ping\"}]} */\nexports.ping = () => ({ok:true});"
        val contents = mapOf(
            "manifest.json" to manifest,
            "main.js" to "exports.registerToolPkg = () => {};",
            "first.js" to tool,
            "second.js" to tool,
            "workflow.json" to WORKFLOW,
            "project/README.md" to "sample\n",
            "project/.operit/config.json" to """{"projectType":"template_try","commands":[{"command":"touch should-not-exist"}]}""",
        )
        ZipOutputStream(file.outputStream()).use { zip ->
            for ((path, value) in contents) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(value.encodeToByteArray())
                zip.closeEntry()
            }
        }
    }

    private companion object {
        const val WORKFLOW = """{"id":"seed","name":"Demo","enabled":true,
            "nodes":[{"id":"trigger","type":"trigger","triggerType":"manual"},
              {"id":"execute","type":"execute","actionType":"send_message_to_ai"}],
            "connections":[{"id":"link","sourceNodeId":"trigger","targetNodeId":"execute"}]}"""
    }
}
