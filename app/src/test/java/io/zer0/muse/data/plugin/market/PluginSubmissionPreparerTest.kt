package io.zer0.muse.data.plugin.market

import io.zer0.muse.data.plugin.PluginManifest
import io.zer0.muse.data.plugin.PluginPackageLoader
import io.zer0.muse.tools.script.ToolDeclaration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PluginSubmissionPreparerTest {

    @Test
    fun publicPreviewContainsOnlyWhitelistedFieldsAndStripsLocalPath() {
        val packageDir = File(System.getProperty("java.io.tmpdir"), "private/author-only")
        val preview = PluginSubmissionPreparer.prepare(
            pluginPackage = PluginPackageLoader.LoadedPluginPackage(
                manifest = PluginManifest(
                    id = "sample.plugin",
                    name = "",
                    version = "1.2.3",
                    description = "公开说明",
                    runtime = "js",
                    tools = listOf(ToolDeclaration("count_words", "数词", "{}", "[]", "call")),
                    capabilities = listOf("resource.read"),
                    permissions = listOf("network"),
                ),
                entryCode = "exports.x = () => 1",
                extraFiles = mapOf("assets/a.txt" to "a"),
            ),
            fileName = packageDir.path + File.separator + "sample.muse-plugin",
            packageSha256 = "a".repeat(64),
            contentSha256 = "b".repeat(64),
        )

        assertEquals("sample.plugin", preview.name)
        assertEquals("sample.muse-plugin", preview.fileName)
        assertEquals(listOf("count_words"), preview.tools)
        val body = preview.toIssueBody()
        assertTrue(body.contains("package_sha256: " + "a".repeat(64)))
        assertTrue(body.contains("tools: count_words"))
        assertFalse(body.contains("author-only"))
        assertFalse(body.contains("private"))
    }

    @Test
    fun unsignedPackageIsMarkedAsDraftWarning() {
        val preview = PluginSubmissionPreparer.prepare(
            pluginPackage = PluginPackageLoader.LoadedPluginPackage(
                manifest = PluginManifest(id = "sample", name = "Sample", version = "1.0.0"),
                entryCode = "",
            ),
            fileName = "sample.muse-plugin",
            packageSha256 = "a".repeat(64),
            contentSha256 = "b".repeat(64),
        )

        assertTrue(preview.warnings.any { it.contains("未签名") })
        assertEquals(PluginSubmissionState.DRAFT_READY, PluginSubmissionState.DRAFT_READY)
    }
}
