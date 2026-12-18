package io.zer0.muse.ui

import io.zer0.muse.data.session.FolderEntity
import io.zer0.muse.data.session.SearchResult
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.folderDisplayPath
import io.zer0.muse.ui.screen.filterSearchSessions
import io.zer0.muse.ui.screen.shouldRetrySearchOnReconnect
import io.zer0.muse.ui.screen.uniqueSearchResults
import org.junit.Assert.assertEquals
import org.junit.Test

class SearchScreenSearchDataTest {

    @Test
    fun `session result includes the full folder path and tolerates broken ancestry`() {
        val root = FolderEntity("root", "工作")
        val leaf = FolderEntity("leaf", "项目", parentId = root.id)
        val personal = FolderEntity("personal", "个人")
        val personalProject = FolderEntity("personal-project", "项目", parentId = personal.id)
        val folders = listOf(root, leaf, personal, personalProject).associateBy { it.id }

        assertEquals("工作 / 项目", folderDisplayPath(leaf.id, folders))
        assertEquals("项目", folderDisplayPath(leaf.id, mapOf(leaf.id to leaf)))
        assertEquals("个人 / 项目", folderDisplayPath(personalProject.id, folders))
        assertEquals(null, folderDisplayPath("missing", folders))
        assertEquals("项目", folderDisplayPath(leaf.id, mapOf(leaf.id to leaf.copy(parentId = leaf.id))))
    }

    @Test
    fun `duplicate session ids are collapsed before rendering`() {
        val sessions = listOf(
            SessionEntity("s_same", "第一条", 1L, 3L, lastMessagePreview = "needle"),
            SessionEntity("s_same", "重复条", 2L, 4L, lastMessagePreview = "needle"),
            SessionEntity("s_other", "第二条", 1L, 2L, lastMessagePreview = "needle"),
        )

        val result = filterSearchSessions(sessions, "needle")

        assertEquals(listOf("s_same", "s_other"), result.map { it.id })
    }

    @Test
    fun `duplicate message ids are collapsed before rendering`() {
        val results = listOf(
            SearchResult("m_same", "s1", "会话", "a", "user", 1L),
            SearchResult("m_same", "s1", "会话", "b", "assistant", 2L),
            SearchResult("m_other", "s1", "会话", "c", "assistant", 3L),
        )

        val unique = uniqueSearchResults(results)

        assertEquals(listOf("m_same", "m_other"), unique.map { it.messageId })
    }

    @Test
    fun `only a finished failed search is retried when the network returns`() {
        assertEquals(true, shouldRetrySearchOnReconnect("offline", false))
        assertEquals(false, shouldRetrySearchOnReconnect(null, false))
        assertEquals(false, shouldRetrySearchOnReconnect("offline", true))
    }
}
