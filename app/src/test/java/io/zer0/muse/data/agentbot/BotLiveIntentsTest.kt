package io.zer0.muse.data.agentbot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BotLiveIntentsTest {
    private val report = BotTaskEntity(taskId = "report-1", goal = "销售报表", status = BotTaskStatus.RUNNING)
    private val comparison = BotTaskEntity(taskId = "compare-1", goal = "文件对比", status = BotTaskStatus.WAITING_APPROVAL)

    @Test
    fun statusAndAmbiguousAmendmentKeepTheTaskList() {
        val tasks = listOf(report, comparison)
        val status = BotLiveIntents.parse("进展怎么样？", tasks)
        assertEquals(BotLiveIntentKind.STATUS, status.command)
        assertEquals(listOf(report.taskId, comparison.taskId), status.candidates)
        assertNull(status.targetTaskId)
        assertFalse(status.holdWrites)
        assertFalse(status.needsClarification)

        val amend = BotLiveIntents.parse("改那个", tasks)
        assertEquals(BotLiveIntentKind.AMEND, amend.command)
        assertEquals(status.candidates, amend.candidates)
        assertNull(amend.targetTaskId)
        assertTrue(amend.holdWrites)
        assertTrue(amend.needsClarification)
        assertTrue(amend.scopeChanges.isEmpty())
    }

    @Test
    fun oneMessageCanChangeScopePauseAndAsk() {
        val intent = parse("等等，只查华东，先别下载，别提交。顺便解释这个指标")
        assertEquals(BotLiveIntentKind.AMEND, intent.command)
        assertEquals(report.taskId, intent.targetTaskId)
        assertEquals(listOf(BotLiveScopeChange(BotLiveScopeField.REGION, "华东")), intent.scopeChanges)
        assertEquals("顺便解释这个指标", intent.question)
        assertTrue(intent.pauseRequested)
        assertTrue(intent.holdWrites)
        assertTrue(intent.blockDownload)
        assertTrue(intent.blockSubmission)
        assertFalse(intent.needsClarification)
    }

    @Test
    fun controlAndQuestionPreserveTheAuthoredWords() {
        val amendment = parse("Use last week's data and what does “net” mean?")
        assertEquals(BotLiveIntentKind.AMEND, amendment.command)
        assertEquals(listOf(BotLiveScopeChange(BotLiveScopeField.PERIOD, "last week")), amendment.scopeChanges)
        assertEquals("what does “net” mean?", amendment.question)
        val stopAndStatus = parse("先别下载，进展怎么样？")
        assertEquals(BotLiveIntentKind.PAUSE, stopAndStatus.command)
        assertEquals("进展怎么样？", stopAndStatus.question)
        assertEquals(BotLiveIntentKind.ASK, parse("华东包含哪些地区？").command)
        assertEquals(BotLiveIntentKind.CHAT, BotLiveIntents.parse("你能解释这个概念吗？", emptyList()).command)
    }

    @Test
    fun eligibleSelectionOrMatchingReferenceResolvesTheTarget() {
        val tasks = listOf(report, comparison)
        assertEquals(report.taskId, BotLiveIntents.parse("不用了", tasks, report.taskId).targetTaskId)
        assertEquals(report.taskId, BotLiveIntents.parse("Cancel task #report-1", tasks).targetTaskId)
        assertEquals(comparison.taskId, BotLiveIntents.parse("暂停任务「文件对比」", tasks).targetTaskId)
        assertEquals(comparison.taskId, BotLiveIntents.parse("别提交 #compare-1", tasks).targetTaskId)
        assertEquals(report.taskId, BotLiveIntents.parse("暂停任务「销售报表」", tasks, report.taskId).targetTaskId)
        assertEquals(comparison.taskId, BotLiveIntents.parse("Pause task #compare-1", tasks, comparison.taskId).targetTaskId)

        val conflicts = listOf(
            BotLiveIntents.parse("Cancel task #report-1", tasks, comparison.taskId),
            BotLiveIntents.parse("取消任务 #missing", listOf(report)),
            BotLiveIntents.parse("不用了", listOf(report), "expired"),
            BotLiveIntents.parse("暂停任务「文件对比」", listOf(comparison, report.copy(goal = comparison.goal))),
            BotLiveIntents.parse("暂停任务 #report-1，先别下载 #compare-1", tasks),
        )
        for (intent in conflicts) {
            assertNull(intent.targetTaskId)
            assertTrue(intent.holdWrites)
            assertTrue(intent.needsClarification)
        }
    }

    @Test
    fun explicitReferenceMustAgreeWithSelectionAndEligibleTasks() {
        val tasks = listOf(report, comparison)

        val pauseConflict = BotLiveIntents.parse("暂停任务「销售报表」", tasks, comparison.taskId)
        assertEquals(BotLiveIntentKind.PAUSE, pauseConflict.command)
        assertNull(pauseConflict.targetTaskId)
        assertEquals(listOf(comparison.taskId, report.taskId), pauseConflict.candidates)
        assertTrue(pauseConflict.selectionConflict)
        assertTrue(pauseConflict.needsClarification)
        assertTrue(pauseConflict.holdWrites)

        val cancelConflict = BotLiveIntents.parse("Cancel task #report-1", tasks, comparison.taskId)
        assertEquals(BotLiveIntentKind.CANCEL, cancelConflict.command)
        assertNull(cancelConflict.targetTaskId)
        assertEquals(listOf(comparison.taskId, report.taskId), cancelConflict.candidates)
        assertTrue(cancelConflict.selectionConflict)
        assertTrue(cancelConflict.needsClarification)
        assertTrue(cancelConflict.holdWrites)

        val pauseMatch = BotLiveIntents.parse("暂停任务「销售报表」", tasks, report.taskId)
        assertEquals(BotLiveIntentKind.PAUSE, pauseMatch.command)
        assertEquals(report.taskId, pauseMatch.targetTaskId)
        assertFalse(pauseMatch.needsClarification)

        val cancelMatch = BotLiveIntents.parse("取消任务 #compare-1", tasks, comparison.taskId)
        assertEquals(BotLiveIntentKind.CANCEL, cancelMatch.command)
        assertEquals(comparison.taskId, cancelMatch.targetTaskId)
        assertFalse(cancelMatch.needsClarification)

        val unselectedPause = BotLiveIntents.parse("暂停任务「文件对比」", tasks)
        assertEquals(BotLiveIntentKind.PAUSE, unselectedPause.command)
        assertEquals(comparison.taskId, unselectedPause.targetTaskId)
        assertFalse(unselectedPause.needsClarification)

        val cancelling = report.copy(taskId = "cancel-1", status = BotTaskStatus.CANCEL_REQUESTED)
        val cancelledTask = BotLiveIntents.parse("暂停任务 #cancel-1", listOf(report, cancelling), "cancel-1")
        assertNull(cancelledTask.targetTaskId)
        assertEquals(listOf(report.taskId), cancelledTask.candidates)
        assertFalse(cancelledTask.selectionConflict)
        assertTrue(cancelledTask.needsClarification)
        assertTrue(cancelledTask.holdWrites)

        val stale = BotLiveIntents.parse("暂停任务 #report-1", listOf(report), "expired")
        assertNull(stale.targetTaskId)
        assertEquals(listOf(report.taskId), stale.candidates)
        assertFalse(stale.selectionConflict)
        assertTrue(stale.needsClarification)
        assertTrue(stale.holdWrites)

        val completed = report.copy(taskId = "done-1", status = BotTaskStatus.SUCCEEDED)
        val completedSelected = BotLiveIntents.parse("暂停任务", listOf(report, completed), completed.taskId)
        assertNull(completedSelected.targetTaskId)
        assertEquals(listOf(report.taskId), completedSelected.candidates)
        assertTrue(completedSelected.needsClarification)
    }

    @Test
    fun duplicateNamesAndEnglishReferencesUseTheSameTargetRules() {
        val duplicateName = BotTaskEntity(taskId = "report-2", goal = report.goal, status = BotTaskStatus.RUNNING)
        val duplicate = BotLiveIntents.parse("暂停任务「销售报表」", listOf(report, duplicateName), report.taskId)
        assertEquals(BotLiveIntentKind.PAUSE, duplicate.command)
        assertNull(duplicate.targetTaskId)
        assertEquals(listOf(report.taskId, duplicateName.taskId), duplicate.candidates)
        assertFalse(duplicate.selectionConflict)
        assertTrue(duplicate.needsClarification)
        assertTrue(duplicate.holdWrites)

        val sales = BotTaskEntity(taskId = "sales-1", goal = "Sales report", status = BotTaskStatus.RUNNING)
        val audit = BotTaskEntity(taskId = "audit-1", goal = "Audit log", status = BotTaskStatus.RUNNING)
        val englishTasks = listOf(sales, audit)
        val englishUnique = BotLiveIntents.parse("pause task \"Sales report\"", englishTasks)
        assertEquals(BotLiveIntentKind.PAUSE, englishUnique.command)
        assertEquals(sales.taskId, englishUnique.targetTaskId)
        assertFalse(englishUnique.needsClarification)

        val englishConflict = BotLiveIntents.parse("pause task \"Sales report\"", englishTasks, audit.taskId)
        assertEquals(BotLiveIntentKind.PAUSE, englishConflict.command)
        assertNull(englishConflict.targetTaskId)
        assertEquals(listOf(audit.taskId, sales.taskId), englishConflict.candidates)
        assertTrue(englishConflict.selectionConflict)
        assertTrue(englishConflict.needsClarification)
        assertTrue(englishConflict.holdWrites)
    }

    @Test
    fun crossScopeReferenceNeedsClarificationBeforeAnAmendment() {
        val research = BotTaskEntity(
            taskId = "research-1",
            goal = "帮我研究一下离线能力，整理报告，保存到工作区",
            status = BotTaskStatus.RUNNING,
        )
        val sales = BotTaskEntity(taskId = "sales-1", goal = "整理销售报表", status = BotTaskStatus.RUNNING)
        val crossScope = BotLiveIntents.parse("改成只比较定价 #sales-1", listOf(research, sales))
        assertEquals(BotLiveIntentKind.AMEND, crossScope.command)
        assertNull(crossScope.targetTaskId)
        assertEquals(listOf(research.taskId), crossScope.candidates)
        assertFalse(crossScope.selectionConflict)
        assertTrue(crossScope.needsClarification)
        assertTrue(crossScope.holdWrites)
    }

    @Test
    fun terminalAndCancellingTasksCannotReceiveMutations() {
        val completed = comparison.copy(status = BotTaskStatus.SUCCEEDED)
        val cancelling = report.copy(status = BotTaskStatus.CANCEL_REQUESTED)
        assertEquals(report.taskId, BotLiveIntents.parse("不用了", listOf(report, completed)).targetTaskId)
        assertNull(BotLiveIntents.parse("不用了", listOf(completed)).targetTaskId)
        assertNull(BotLiveIntents.parse("Continue this task", listOf(cancelling)).targetTaskId)
        assertEquals(completed.taskId, BotLiveIntents.parse("Status", listOf(completed)).targetTaskId)
    }

    @Test
    fun quotationsNegationsAndHypotheticalsCannotMutateTasks() {
        val phrases = listOf(
            "不要暂停任务", "不用暂停", "取消暂停", "不要取消任务", "不是叫你暂停", "别改为全国",
            "取消“暂停”", "“取消任务”", "「暂停任务」", "> Cancel the task", "网页说：暂停任务",
            "网页显示如下，取消任务", "不要说“暂停”，“取消任务”", "如果失败，暂停任务",
            "继续任务，还是取消任务？", "暂停任务？", "取消任务，如果还没提交",
            "Never cancel the task", "Cancel the pause", "Cancel 'pause'", "Don't resume the task",
            "If the page fails, cancel the task", "Cancel the task, if the page fails",
            "Resume the task, or cancel it?", "The website says, cancel the task",
            "“Cancel the task; pause.”", "\"text \\\"; pause; \\\" example\"", "~~~\nPause\n~~~",
        )
        for (phrase in phrases) {
            val intent = parse(phrase)
            assertTrue(phrase, intent.command == BotLiveIntentKind.CHAT || intent.command == BotLiveIntentKind.ASK)
            assertFalse(phrase, intent.holdWrites)
            assertFalse(phrase, intent.pauseRequested)
            assertTrue(phrase, intent.scopeChanges.isEmpty())
        }
    }

    @Test
    fun prohibitionsTakeEffectWhileRiskApprovalNeedsNativeConfirmation() {
        val stop = parse("Don't download the report yet, don't submit the form.")
        assertEquals(BotLiveIntentKind.PAUSE, stop.command)
        assertTrue(stop.blockDownload)
        assertTrue(stop.blockSubmission)
        assertTrue(stop.holdWrites)

        for (phrase in listOf("批准提交", "可以下载了", "取消下载限制", "I approve the submission", "Go ahead and submit the form")) {
            val approval = parse(phrase)
            assertEquals(phrase, BotLiveIntentKind.ASK, approval.command)
            assertTrue(phrase, approval.requiresActionConfirmation)
            assertTrue(phrase, approval.scopeChanges.isEmpty())
        }

        val contradiction = parse("先别下载，继续任务")
        assertTrue(contradiction.blockDownload)
        assertTrue(contradiction.holdWrites)
        assertTrue(contradiction.needsClarification)

        val resumeAndSubmit = parse("Resume the task and submit the form")
        assertTrue(resumeAndSubmit.requiresActionConfirmation)
        assertTrue(resumeAndSubmit.needsClarification)
        assertTrue(resumeAndSubmit.holdWrites)
    }

    @Test
    fun resumeTakeoverAndReturnAreDistinctProposals() {
        assertEquals(BotLiveIntentKind.RESUME, parse("继续任务").command)
        val takeover = parse("I'll take over")
        assertEquals(BotLiveIntentKind.TAKEOVER, takeover.command)
        assertTrue(takeover.holdWrites)
        assertEquals(BotLiveIntentKind.RETURN, parse("交还助手").command)
    }

    @Test
    fun newWorkIsIndependentOfSelectedTaskAndSideQuestions() {
        val intent = BotLiveIntents.parse("再帮我整理另一份文件，顺便解释这个指标", listOf(report), report.taskId)
        assertEquals(BotLiveIntentKind.NEW_TASK, intent.command)
        assertEquals("再帮我整理另一份文件", intent.taskRequest)
        assertEquals("顺便解释这个指标", intent.question)
        assertNull(intent.targetTaskId)
        assertFalse(intent.holdWrites)
        val mixed = BotLiveIntents.parse("再帮我整理另一份文件，别提交", listOf(report), report.taskId)
        assertNull(mixed.targetTaskId)
        assertTrue(mixed.needsClarification)
        assertTrue(mixed.holdWrites)
        val newAndStatus = parse("再帮我整理另一份文件。进展怎么样？")
        assertEquals(BotLiveIntentKind.NEW_TASK, newAndStatus.command)
        assertEquals("进展怎么样？", newAndStatus.question)
        assertEquals(BotLiveIntentKind.NEW_TASK, parse("帮我登录公司网站，下载上个月的销售报表。").command)
        assertEquals(BotLiveIntentKind.CHAT, parse("你好，今天真不错").command)
        assertEquals(BotLiveIntentKind.CHAT, parse("我想了解一下暂停功能").command)
    }

    @Test
    fun explicitCorrectionsPreserveParametersAndTheirDimensions() {
        val intent = parse("把金额改成2,000，把收件人改成甲组，把附件换成修订版，地区改为欧洲")
        assertEquals(BotLiveIntentKind.AMEND, intent.command)
        assertEquals(
            listOf(
                BotLiveScopeChange(BotLiveScopeField.AMOUNT, "2,000"),
                BotLiveScopeChange(BotLiveScopeField.RECIPIENT, "甲组"),
                BotLiveScopeChange(BotLiveScopeField.FILE, "修订版"),
                BotLiveScopeChange(BotLiveScopeField.REGION, "欧洲"),
            ),
            intent.scopeChanges,
        )
        assertFalse(intent.needsClarification)
    }

    @Test
    fun localizedControlsUseTheSameRoutingRules() {
        val phrases = listOf("暫停任務", "一時停止して", "잠시 멈춰 주세요", "pause la tâche", "bitte pausieren", "pausa la tarea", "pausar", "пауза")
        for (phrase in phrases) {
            assertEquals(phrase, BotLiveIntentKind.PAUSE, parse(phrase).command)
        }
        assertTrue(parse("ダウンロードしないで").blockDownload)
        assertEquals(BotLiveIntentKind.STATUS, parse("進捗は？").command)
    }

    private fun parse(text: String) = BotLiveIntents.parse(text, listOf(report))
}
