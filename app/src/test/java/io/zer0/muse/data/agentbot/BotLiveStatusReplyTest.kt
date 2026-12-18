package io.zer0.muse.data.agentbot

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.R
import io.zer0.muse.ui.agentbot.BotLiveStatusItem
import io.zer0.muse.ui.agentbot.formatBotLiveStatus
import io.zer0.muse.ui.theme.MuseDateFormats
import io.zer0.muse.util.withAppLanguage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Date

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class BotLiveStatusReplyTest {
    private val date = Date(1_765_617_900_000L)

    @Test
    fun oneTaskUsesSelectedLanguageAndRealTimeWithoutRestatingTheGoal() {
        val context = ApplicationProvider.getApplicationContext<Context>().withAppLanguage("zh")
        val format = MuseDateFormats.dateTimeShort(context.resources.configuration.locales[0])
        val time = context.getString(R.string.bot98_ack_status_time, format.format(date))
        val status = formatBotLiveStatus(
            context,
            listOf(BotLiveStatusItem("Read the whole original task", R.string.agent_bot_status_queued, date.time)),
        )
        assertEquals("${context.getString(R.string.bot98_ack_status_queued)} $time", status)
        assertFalse("Queued" in status)
        assertFalse("Read" in status)
        assertTrue("月" in status)
    }

    @Test
    fun multipleTasksDistinguishSafeShortNamesAndNumberSensitiveOrDuplicateGoals() {
        val context = ApplicationProvider.getApplicationContext<Context>().withAppLanguage("en")
        val goals = listOf(
            "Find the local example index",
            "Compare the example reports",
            "Read email example@example.invalid",
            "Check password synthetic-example",
            "Duplicate title",
            "duplicate title",
        )
        val reply = formatBotLiveStatus(context, goals.map { BotLiveStatusItem(it, R.string.agent_bot_status_queued, null) })
        val lines = reply.split("\n\n")
        assertEquals(goals.size, lines.size)
        assertEquals("${goals[0]} · Queued", lines[0])
        assertEquals("${goals[1]} · Queued", lines[1])
        assertEquals(listOf("Task 3 · Queued", "Task 4 · Queued", "Task 5 · Queued", "Task 6 · Queued"), lines.drop(2))
    }
}
