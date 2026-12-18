package io.zer0.muse.ui.settings

import io.zer0.muse.data.proactive.ProactivePace
import io.zer0.muse.data.proactive.ProactiveTimingEngine
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 「主动程度」档位的接线。
 *
 * 档位以前写出的 `aiPaced` 字段全仓无人读取，等于一个只在界面上活着的开关；
 * 现在档位只写「间隔 + 概率」两个真正被判定层读的字段。
 * 这里做源码级断言而不是渲染测试：要盯的是「界面写的是不是调度会读的」，
 * 渲染出来长什么样并不影响这个结论。
 */
class ProactivePaceWiringTest {

    @Test
    fun `已废弃的 aiPaced 不再出现在设置页`() {
        assertFalse(
            "设置页不该再读写 aiPaced（该字段已废弃且无实现）",
            source().contains("aiPaced"),
        )
    }

    @Test
    fun `选档写出的间隔与概率是判定层真正读的字段`() {
        val text = source()
        assertTrue(text.contains("intervalMinutes = pace.intervalMinutes"))
        assertTrue(text.contains("sendProbability = pace.sendProbability"))
    }

    @Test
    fun `四个档位的间隔都落在判定允许的区间内`() {
        ProactivePace.values().forEach { pace ->
            assertTrue(
                "${pace.name}=${pace.intervalMinutes} 分钟超出判定区间",
                pace.intervalMinutes in
                    ProactiveTimingEngine.MIN_INTERVAL_MINUTES..ProactiveTimingEngine.MAX_INTERVAL_MINUTES,
            )
            assertTrue("${pace.name} 的概率应在 0..100", pace.sendProbability in 0..100)
        }
    }

    @Test
    fun intervalAndProbabilityAreCommittedTogetherOnlyOnConfirmation() {
        val editor = source().substringAfter("if (showIntervalPicker) {").substringBefore("if (showProbabilityPicker) {")
        assertFalse(editor.substringBefore("onConfirm =").contains("settings.saveProactiveMessageConfig"))
        assertTrue(editor.substringAfter("onConfirm =").contains("intervalMinutes = minutes, sendProbability = probability"))
        assertFalse(editor.substringAfter("onDismiss =").contains("settings.saveProactiveMessageConfig"))
    }

    @Test
    fun summaryControlsAreOutsideTheConditionalAdvancedSettings() {
        val page = source()
        val summary = page.indexOf("item(key = \"proactive_content_group\")")
        val advanced = page.indexOf("item(key = \"proactive_advanced_group\")")
        val gate = page.lastIndexOf("if (proactiveConfig.enabled) {", advanced)
        assertTrue(summary >= 0 && summary < gate && gate < advanced)
        val independent = page.substring(summary, gate)
        assertTrue(independent.contains("daily_summary_toggle"))
        assertTrue(independent.contains("daily_summary_slots"))
    }

    @Test
    fun schedulerEditorAndChannelSheetRejectInvalidDraftsBeforeSaving() {
        val ui = listOf(File("src/main/java/io/zer0/muse/ui"), File("app/src/main/java/io/zer0/muse/ui"))
            .first { it.isDirectory }
        val editor = File(ui, "schedule/ScheduledTasksScreen.kt").readText()
        val failure = editor.substringAfter("dao.observeAll().collect").substringBefore("val assistants by")
        assertTrue(failure.contains("value = null"))
        assertTrue(failure.contains("tasksLoadError ="))
        val save = editor.substringAfter("if (saving) return@MuseDialog").substringBefore("val task = ScheduledTaskEntity(")
        assertTrue(save.contains("ScheduleInput.hour(conditionStartHour)"))
        assertTrue(save.contains("ScheduleInput.hour(conditionEndHour)"))
        assertTrue(save.contains("Condition.CONTAINS && conditionKeyword.isBlank()"))
        assertTrue(File(ui, "settings/ProactiveLedgerSheet.kt").readText().contains("confirmEnabled = seed.isNotBlank()"))
        val sheet = File(ui, "channel/ChannelConfigSheet.kt").readText()
        assertTrue(sheet.contains("val canSave = validHours && validKeywords"))
        assertTrue(sheet.contains("!quietHoursEnabled || validChannelHours(quietHoursStart, quietHoursEnd)"))
        assertTrue(sheet.contains("ScheduleInput.hour(value) != null"))
        assertTrue(sheet.contains("confirmEnabled = canSave"))
    }

    private fun source(): String {
        val candidates = listOf(
            File("src/main/java/io/zer0/muse/ui/settings/AgentSettingsPage.kt"),
            File("app/src/main/java/io/zer0/muse/ui/settings/AgentSettingsPage.kt"),
        )
        val file = candidates.firstOrNull { it.exists() } ?: error("找不到设置页源码")
        return file.readText()
    }
}
