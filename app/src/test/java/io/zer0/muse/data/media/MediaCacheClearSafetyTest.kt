package io.zer0.muse.data.media

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * H69：清缓存只删缓存根目录内的临时副本；成品原件、编辑副本、在用草稿与仍被引用的缓存不动。
 */
class MediaCacheClearSafetyTest {

    @get:Rule
    val temporary = TemporaryFolder()

    @Test
    fun `cache clear never deletes originals edit copies retained drafts or referenced cache`() {
        val cacheRoot = File(temporary.root, "cache/creation-previews").apply { mkdirs() }
        val draftRoot = File(temporary.root, "cache/media-reference-drafts").apply { mkdirs() }
        val free = File(cacheRoot, "free.preview").apply { writeText("preview") }
        val draft = File(draftRoot, "draft.jpg").apply { writeText("draft") }
        val referenced = File(cacheRoot, "referenced.preview").apply { writeText("referenced") }
        val original = File(temporary.root, "files/media_studio/images/original.png").apply {
            parentFile?.mkdirs()
            writeText("original")
        }
        val editCopy = File(temporary.root, "files/media_studio/edits/edit.png").apply {
            parentFile?.mkdirs()
            writeText("edit")
        }
        val roots = listOf(cacheRoot, draftRoot)

        assertTrue(canDeleteMediaCacheFile(roots, free, emptySet()))
        assertFalse(
            "在用草稿不能按清缓存删除",
            canDeleteMediaCacheFile(roots, draft, setOf(draft.toURI().toString())),
        )
        assertFalse(
            "绝对路径草稿同样不能删除",
            canDeleteMediaCacheFile(roots, draft, setOf(draft.absolutePath)),
        )
        assertFalse(
            "仍被引用的缓存不删除",
            canDeleteMediaCacheFile(roots, referenced, emptySet(), setOf(referenced.absolutePath)),
        )
        assertFalse("成品原件不在缓存根里，不能被清掉", canDeleteMediaCacheFile(roots, original, emptySet()))
        assertFalse("编辑副本不在缓存根里，不能被清掉", canDeleteMediaCacheFile(roots, editCopy, emptySet()))
        assertFalse("目录本身不是可删缓存文件", canDeleteMediaCacheFile(roots, cacheRoot, emptySet()))
        assertTrue("只检查同目录直接子文件", canDeleteMediaCacheFile(roots, free, emptySet()))
        assertEquals(free.canonicalPath, canonicalMediaPath(free.toURI().toString()))
        assertTrue(free.exists() && draft.exists() && referenced.exists() && original.exists() && editCopy.exists())
    }

    @Test
    fun `cache descriptors keep protected entries out of removable plan`() {
        val cacheRoot = File(temporary.root, "cache/creation-previews").apply { mkdirs() }
        val protectedFile = File(cacheRoot, "draft.jpg").apply { writeText("draft") }
        val removableFile = File(cacheRoot, "free.preview").apply { writeText("preview") }
        val roots = listOf(cacheRoot)
        val retainedPaths = setOf(protectedFile.absolutePath)
        val descriptors = listOf(protectedFile, removableFile).map { file ->
            MediaArtifactDescriptor(
                artifactId = file.canonicalPath,
                kind = MediaArtifactKind.TEMP_CACHE,
                mediaKind = GeneratedMediaKind.VIDEO,
                storageRoot = MediaStorageRoot.CACHE,
                storagePath = file.canonicalPath,
                sizeBytes = file.length(),
                isCurrentSelection = !canDeleteMediaCacheFile(roots, file, retainedPaths),
            )
        }

        val plan = planMediaCacheClear(descriptors)

        assertEquals(listOf(removableFile.canonicalPath), plan.removableArtifactIds)
        assertEquals(listOf(protectedFile.canonicalPath), plan.keptReferencedCache)
    }
}
