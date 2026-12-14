package io.zer0.muse.data.agentbot

import java.util.Locale

internal enum class BotLiveWakeGoal {
    REVIEW_RESULT,
    VERIFY_SAVED_FILES,
    EXPLAIN_AND_PLAN,
}

internal enum class BotLiveWakeNext {
    COMPARE_WITH_GOAL,
    REVIEW_VERIFIED_FILES,
    REQUEST_FILE_EVIDENCE,
    INSPECT_FAILED_STEP,
    CONFIRM_NEXT_STEP,
}

/** Only typed, task-owned facts cross the continuation's model boundary. */
internal data class BotLiveWakeWork(
    val goal: BotLiveWakeGoal,
    val fact: BotLiveReceiptFact,
    val exitCode: Int?,
    val verifiedFileCount: Int,
) {
    fun choices(): Set<BotLiveWakeNext> = when (goal) {
        BotLiveWakeGoal.REVIEW_RESULT -> if (fact == BotLiveReceiptFact.NONZERO_EXIT) {
            setOf(BotLiveWakeNext.INSPECT_FAILED_STEP, BotLiveWakeNext.CONFIRM_NEXT_STEP)
        } else {
            setOf(BotLiveWakeNext.COMPARE_WITH_GOAL, BotLiveWakeNext.CONFIRM_NEXT_STEP)
        }
        BotLiveWakeGoal.VERIFY_SAVED_FILES -> if (verifiedFileCount > 0) {
            setOf(BotLiveWakeNext.REVIEW_VERIFIED_FILES, BotLiveWakeNext.COMPARE_WITH_GOAL)
        } else {
            setOf(BotLiveWakeNext.REQUEST_FILE_EVIDENCE)
        }
        BotLiveWakeGoal.EXPLAIN_AND_PLAN -> if (fact == BotLiveReceiptFact.NONZERO_EXIT) {
            setOf(BotLiveWakeNext.INSPECT_FAILED_STEP, BotLiveWakeNext.CONFIRM_NEXT_STEP)
        } else {
            setOf(BotLiveWakeNext.CONFIRM_NEXT_STEP, BotLiveWakeNext.COMPARE_WITH_GOAL)
        }
    }

    fun readChoice(text: String): BotLiveWakeNext? = choices().singleOrNull { it.name == text.trim() }
}

internal object BotLiveWakeGoals {
    fun fromApprovedRequest(body: String): BotLiveWakeGoal? {
        if (body.length > 4_096 || BotLiveActionsPolicy.userTerminalCommand(body) == null) return null
        val fence = commandBlock.findAll(body).take(2).toList().singleOrNull() ?: return null
        if (body.substring(0, fence.range.first).normalized() !in allowedIntroductions) return null
        val continuation = body.substring(fence.range.last + 1).normalized()
        return goals[continuation]
    }

    private fun String.normalized(): String = trim().trimEnd('.', ':', '。', '：').lowercase(Locale.ROOT)

    // The surrounding text selects an operation without forwarding any part of the request.
    private val commandBlock = Regex("(?m)^```(?:sh|bash|shell)[ \\t]*\\r?\\n[^\\r\\n]+\\r?\\n```[ \\t]*$")
    private val allowedIntroductions = setOf(
        "", "运行以下命令", "先运行以下命令", "请运行以下命令", "run this command", "run the following command",
        "新建一个任务：运行以下命令", "新建任务：运行以下命令", "start a new task: run this command",
        "start a new task: run the following command",
        "次のコマンドを実行", "выполни следующую команду", "다음 명령 실행", "ejecuta este comando", "execute este comando",
    )
    private val goals = mapOf(
        "核对任务结果" to BotLiveWakeGoal.REVIEW_RESULT,
        "然后核对任务结果" to BotLiveWakeGoal.REVIEW_RESULT,
        "review the task result" to BotLiveWakeGoal.REVIEW_RESULT,
        "then review the task result" to BotLiveWakeGoal.REVIEW_RESULT,
        "タスクの結果を確認" to BotLiveWakeGoal.REVIEW_RESULT,
        "проверь результат задачи" to BotLiveWakeGoal.REVIEW_RESULT,
        "작업 결과 확인" to BotLiveWakeGoal.REVIEW_RESULT,
        "revisa el resultado de la tarea" to BotLiveWakeGoal.REVIEW_RESULT,
        "confira o resultado da tarefa" to BotLiveWakeGoal.REVIEW_RESULT,
        "核对已保存的文件" to BotLiveWakeGoal.VERIFY_SAVED_FILES,
        "然后核对已保存的文件" to BotLiveWakeGoal.VERIFY_SAVED_FILES,
        "verify the saved files" to BotLiveWakeGoal.VERIFY_SAVED_FILES,
        "then verify the saved files" to BotLiveWakeGoal.VERIFY_SAVED_FILES,
        "保存したファイルを確認" to BotLiveWakeGoal.VERIFY_SAVED_FILES,
        "проверь сохранённые файлы" to BotLiveWakeGoal.VERIFY_SAVED_FILES,
        "저장된 파일 확인" to BotLiveWakeGoal.VERIFY_SAVED_FILES,
        "verifica los archivos guardados" to BotLiveWakeGoal.VERIFY_SAVED_FILES,
        "verifique os arquivos salvos" to BotLiveWakeGoal.VERIFY_SAVED_FILES,
        "整理原因和下一步" to BotLiveWakeGoal.EXPLAIN_AND_PLAN,
        "然后整理原因和下一步" to BotLiveWakeGoal.EXPLAIN_AND_PLAN,
        "summarize the cause and next steps" to BotLiveWakeGoal.EXPLAIN_AND_PLAN,
        "then summarize the cause and next steps" to BotLiveWakeGoal.EXPLAIN_AND_PLAN,
        "原因と次の手順を整理" to BotLiveWakeGoal.EXPLAIN_AND_PLAN,
        "обобщи причину и дальнейшие шаги" to BotLiveWakeGoal.EXPLAIN_AND_PLAN,
        "원인과 다음 단계 정리" to BotLiveWakeGoal.EXPLAIN_AND_PLAN,
        "resume la causa y los pasos siguientes" to BotLiveWakeGoal.EXPLAIN_AND_PLAN,
        "resuma a causa e os próximos passos" to BotLiveWakeGoal.EXPLAIN_AND_PLAN,
    )
}
