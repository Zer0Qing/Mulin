package io.zer0.muse.tools

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ToolReadResolutionTest {
    @get:Rule
    val temp = TemporaryFolder()

    private fun file(root: File, path: String, content: String = path): File =
        File(root, path).apply {
            parentFile?.mkdirs()
            writeText(content)
        }

    @Test
    fun unprefixedReadOnlyUsesWorkspaceAndNeverPrivateRoots() {
        val workspace = temp.newFolder("workspace")
        val files = temp.newFolder("files")
        val cache = temp.newFolder("cache")
        val downloads = temp.newFolder("downloads")
        val note = file(workspace, "notes/plan.txt")
        file(files, "conversation_tree_snapshots/item.json.drafts/root.json")
        file(files, "private.txt")
        file(cache, "cache-only.txt")
        file(downloads, "download-only.txt")

        assertEquals(
            ToolReadResolution.Found(note.canonicalFile),
            resolveToolRead("notes/plan.txt", workspace, files, cache, downloads),
        )
        for (privatePath in listOf(
            "conversation_tree_snapshots/item.json.drafts/root.json",
            "private.txt",
            "cache-only.txt",
            "download-only.txt",
        )) {
            assertEquals(
                ToolReadResolution.Missing,
                resolveToolRead(privatePath, workspace, files, cache, downloads),
            )
        }
    }

    @Test
    fun outputReceiptsStayBoundToTheirExplicitRoot() {
        val workspace = temp.newFolder("workspace")
        val files = temp.newFolder("files")
        val cache = temp.newFolder("cache")
        val downloads = temp.newFolder("downloads")
        val output = file(files, "tool_outputs/sample.txt", "actual")
        val shadow = file(workspace, "tool_outputs/sample.txt", "shadow")

        assertEquals(
            ToolReadResolution.Found(output.canonicalFile),
            resolveToolRead("tool_outputs:/sample.txt", workspace, files, cache, downloads),
        )
        assertEquals(
            ToolReadResolution.Ambiguous,
            resolveToolRead("tool_outputs/sample.txt", workspace, files, cache, downloads),
        )
        assertTrue(shadow.delete())
        assertEquals(
            ToolReadResolution.Found(output.canonicalFile),
            resolveToolRead("tool_outputs/sample.txt", workspace, files, cache, downloads),
        )

        file(workspace, "tool_outputs/sample.txt", "shadow")
        assertEquals(
            ToolReadResolution.Ambiguous,
            resolveToolRead("tool_outputs/sample.txt", workspace, files, cache, downloads),
        )
        assertTrue(output.delete())
        assertEquals(
            ToolReadResolution.Missing,
            resolveToolRead("tool_outputs:/sample.txt", workspace, files, cache, downloads),
        )
        assertEquals(
            ToolReadResolution.Missing,
            resolveToolRead("tool_outputs/sample.txt", workspace, files, cache, downloads),
        )
    }

    @Test
    fun malformedAndUnknownMountsNeverFallBackToWorkspace() {
        val workspace = temp.newFolder("workspace")
        val files = temp.newFolder("files")
        val cache = temp.newFolder("cache")
        val downloads = temp.newFolder("downloads")
        file(workspace, "private.txt")

        for (path in listOf(
            "tool_outputs:/../private.txt",
            "tool_outputs:/..\\private.txt",
            "files:/private.txt",
            "C:/private.txt",
            "/private.txt",
        )) {
            assertEquals(
                ToolReadResolution.Invalid,
                resolveToolRead(path, workspace, files, cache, downloads),
            )
        }
    }
}
