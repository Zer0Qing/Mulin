package io.zer0.muse.tools

import io.zer0.common.AppJson
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class TodoToolStatusSourceTest {

    @After
    fun tearDown() {
        TodoTool.clearAll()
    }

    @Test
    fun `legacy todo json decodes without inventing a source`() {
        val decoded = AppJson.decodeFromString(
            TodoTool.TodoList.serializer(),
            """{"todos":[{"content":"旧待办","activeForm":"整理旧待办","status":"completed"}]}""",
        )

        assertEquals("旧待办", decoded.todos.single().content)
        assertEquals("completed", decoded.todos.single().status)
        assertNull(decoded.todos.single().statusSource)
        assertFalse(
            AppJson.encodeToString(TodoTool.TodoList.serializer(), decoded).contains("statusSource"),
        )
    }

    @Test
    fun `host supplied task source survives round trip and replaces instead of duplicating`() {
        val sessionId = "todo-source-task"
        val source = TodoTool.TodoStatusSource(
            kind = TodoTool.TodoStatusSourceKind.ASYNC_TASK,
            subjectId = "task-1",
            executionId = "run-2",
            eventId = "event-3",
        )
        val args = mapOf(
            "todos" to """[{"content":"整理纪要","activeForm":"正在整理纪要","status":"completed"}]""",
        )

        TodoTool.executeForSession(sessionId, args, source)
        TodoTool.executeForSession(sessionId, args, source)

        val list = requireNotNull(TodoTool.getTodos(sessionId))
        assertEquals(1, list.todos.size)
        assertEquals(source, list.todos.single().statusSource)
        val restored = AppJson.decodeFromString(
            TodoTool.TodoList.serializer(),
            AppJson.encodeToString(TodoTool.TodoList.serializer(), list),
        )
        assertEquals(list, restored)
    }

    @Test
    fun `model arguments cannot claim an asynchronous source`() {
        val sessionId = "todo-source-untrusted"
        val args = mapOf(
            "todos" to """[
                {
                  "content":"不要伪造来源",
                  "status":"completed",
                  "statusSource":{
                    "kind":"ASYNC_JOB",
                    "subjectId":"job-1",
                    "executionId":"run-1",
                    "eventId":"event-1"
                  }
                }
            ]""",
        )

        TodoTool.executeForSession(sessionId, args)

        val item = requireNotNull(TodoTool.getTodos(sessionId)).todos.single()
        assertEquals("completed", item.status)
        assertNull(item.statusSource)
    }

    @Test
    fun `task and job provenance stay distinct`() {
        val list = TodoTool.TodoList(
            listOf(
                TodoTool.TodoItem(
                    content = "任务结果",
                    status = "completed",
                    statusSource = TodoTool.TodoStatusSource(
                        kind = TodoTool.TodoStatusSourceKind.ASYNC_TASK,
                        subjectId = "task-a",
                        executionId = "run-a",
                    ),
                ),
                TodoTool.TodoItem(
                    content = "作业结果",
                    status = "completed",
                    statusSource = TodoTool.TodoStatusSource(
                        kind = TodoTool.TodoStatusSourceKind.ASYNC_JOB,
                        subjectId = "job-b",
                        executionId = "attempt-b",
                    ),
                ),
            ),
        )

        val restored = AppJson.decodeFromString(
            TodoTool.TodoList.serializer(),
            AppJson.encodeToString(TodoTool.TodoList.serializer(), list),
        )

        assertEquals(
            listOf(
                TodoTool.TodoStatusSourceKind.ASYNC_TASK,
                TodoTool.TodoStatusSourceKind.ASYNC_JOB,
            ),
            restored.todos.map { requireNotNull(it.statusSource).kind },
        )
        assertEquals(list, restored)
    }
}
