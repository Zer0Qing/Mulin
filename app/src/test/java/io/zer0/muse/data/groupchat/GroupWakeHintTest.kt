package io.zer0.muse.data.groupchat

import io.zer0.muse.data.assistant.AssistantEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GroupWakeHintTest {

    private val members = listOf(
        AssistantEntity(id = "a", name = "Alpha"),
        AssistantEntity(id = "b", name = "Beta"),
    )

    @Test
    fun `naming one member only wakes that member`() {
        assertEquals(GroupWakeHint.Named(1), groupWakeHint("@Alpha 看一下", members))
    }

    @Test
    fun `no mention wakes every speaking member`() {
        assertEquals(GroupWakeHint.All(2), groupWakeHint("大家看一下", members))
        assertNull(groupWakeHint("大家看一下", emptyList()))
    }
}
