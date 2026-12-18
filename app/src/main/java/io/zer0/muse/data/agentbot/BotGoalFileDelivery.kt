package io.zer0.muse.data.agentbot

import android.content.Context
import io.zer0.common.Hashing
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.R
import io.zer0.muse.tools.ToolDataPrivacy
import io.zer0.muse.workspace.WorkspaceManager
import io.zer0.muse.workspace.WorkspacePathParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.util.Base64

internal class BotGoalFileDelivery(
    private val workspaceManager: WorkspaceManager?,
    private val staging: StagedArtifactStore? = null,
) {
    sealed interface Preparation {
        data object NotRequested : Preparation
        data object Blocked : Preparation
        data class Ready(val file: Prepared) : Preparation
    }

    @Serializable
    data class Prepared(
        val path: String,
        val sha256: String,
        val stagedId: String,
        val taskId: String,
        val runId: String,
        val taskRevision: Int,
        val botId: String,
        val sessionId: String,
    ) {
        fun matches(task: BotTaskEntity, run: TaskRunEntity): Boolean =
            taskId == task.taskId && runId == run.runId && taskRevision == run.taskRevision &&
                botId == task.botId && sessionId == task.originSessionId
    }

    /**
     * The caller supplies only the target from the stored user acceptance and the final reviewed
     * Markdown. The staged candidate binds the byte digest to the exact target and run.
     */
    suspend fun prepare(
        task: BotTaskEntity,
        run: TaskRunEntity,
        originPlanText: String,
        markdown: String,
    ): Preparation = withContext(Dispatchers.IO) {
        if (originPlanText.isEmpty()) return@withContext Preparation.NotRequested
        if (!isWorkspaceMarkdownPath(originPlanText) || !validOrigin(task, run)) {
            return@withContext Preparation.Blocked
        }
        val generation = ProcessWriteGate.generation
        val manager = workspaceManager ?: return@withContext Preparation.Blocked
        val store = staging ?: return@withContext Preparation.Blocked
        val bytes = reviewedBytes(markdown) ?: return@withContext Preparation.Blocked
        val digest = Hashing.sha256Hex(bytes)
        val baseline = manager.generatedFileState(originPlanText, task.originSessionId)
        if (baseline != WorkspaceManager.GeneratedFileState.Missing(originPlanText) ||
            ProcessWriteGate.restoring || ProcessWriteGate.generation != generation
        ) {
            return@withContext Preparation.Blocked
        }
        val candidate = StagedArtifactStore.Candidate(
            targetRef = originPlanText,
            content = "",
            baseHash = StagedArtifactStore.MISSING_TARGET_HASH,
            taskRevision = run.taskRevision,
            sourceRunId = run.runId,
            contentHash = digest,
            hasBaseSnapshot = true,
            generatedFile = StagedArtifactStore.GeneratedFile(
                title = originPlanText.substringAfterLast('/'),
                bytesBase64 = Base64.getEncoder().encodeToString(bytes),
            ),
        )
        val artifact = try {
            store.stageArtifact(candidate)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: IllegalStateException) {
            Logger.w("BotGoalFileDelivery", "Could not stage reviewed Markdown: ${error.javaClass.simpleName}")
            return@withContext Preparation.Blocked
        }
        Preparation.Ready(
            Prepared(
                path = originPlanText,
                sha256 = digest,
                stagedId = artifact.ref,
                taskId = task.taskId,
                runId = run.runId,
                taskRevision = run.taskRevision,
                botId = task.botId,
                sessionId = task.originSessionId,
            ),
        )
    }

    /** Invoke inside the current run's formal review effect. */
    suspend fun writeAndVerify(
        task: BotTaskEntity,
        run: TaskRunEntity,
        prepared: Prepared,
        markdown: String,
        mayWrite: suspend () -> Boolean,
    ): Boolean =
        withContext(Dispatchers.IO) {
            if (!validOrigin(task, run) || !prepared.matches(task, run) || !isWorkspaceMarkdownPath(prepared.path)) {
                return@withContext false
            }
            val generation = ProcessWriteGate.generation
            val bytes = reviewedBytes(markdown) ?: return@withContext false
            if (Hashing.sha256Hex(bytes) != prepared.sha256) return@withContext false
            val manager = workspaceManager ?: return@withContext false
            val store = staging ?: return@withContext false
            BotResultApplier.applyReviewedGoalMarkdown(manager, store, task, run, prepared, generation, mayWrite)
        }

    fun discard(prepared: Prepared) {
        val store = staging ?: return
        val candidate = store.read(prepared.stagedId) ?: return
        if (candidate.sourceRunId == prepared.runId && candidate.taskRevision == prepared.taskRevision &&
            candidate.targetRef == prepared.path && candidate.contentHash == prepared.sha256
        ) {
            store.discard(prepared.stagedId)
        }
    }

    private fun validOrigin(task: BotTaskEntity, run: TaskRunEntity): Boolean =
        !ProcessWriteGate.restoring && task.taskId.isNotBlank() && task.botId.isNotBlank() &&
            task.originSessionId.isNotBlank() && task.requestMessageId.isNotBlank() && run.runId.isNotBlank() &&
            run.taskId == task.taskId && run.taskRevision == task.revision && run.cancelRequestedAt == 0L

    private fun reviewedBytes(markdown: String): ByteArray? {
        if (markdown.length !in 1..MAX_MARKDOWN_CHARS || markdown.isBlank() ||
            markdown.any { it.isISOControl() && it !in "\r\n\t" } ||
            ToolDataPrivacy.redactText(markdown) != markdown
        ) {
            return null
        }
        return markdown.encodeToByteArray().takeIf { it.decodeToString() == markdown }
    }

    companion object {
        private const val MAX_MARKDOWN_CHARS = 100_000
        private const val MAX_PATH_CHARS = 240

        private val markdownOutput = Regex("""(?i)(?<![a-z0-9_])markdown(?![a-z0-9_])|\.md(?![a-z0-9_])""")
        private val workspaceOutput = Regex(
            """(?i)工作[区區]|保存|存放|写入|寫入|落盘|落盤|ワークスペース|保存先|작업\s*공간|저장|""" +
                """workspace|save|write.{0,20}file|рабоч.{0,20}(област|пространств)|сохран|""" +
                """espacio de trabajo|guardar|área de trabalho|espaço de trabalho|salvar|pasta de trabalho""",
        )

        // A text match can ask for clarification only. It never authorizes a target.
        internal fun isWorkspaceMarkdownRequested(brief: String): Boolean {
            val request = brief.take(MAX_MARKDOWN_CHARS)
            return markdownOutput.containsMatchIn(request) && workspaceOutput.containsMatchIn(request)
        }

        internal fun isWorkspaceMarkdownPath(path: String): Boolean =
            path.length in 1..MAX_PATH_CHARS && path.endsWith(".md", ignoreCase = true) &&
                path.substringAfterLast('/').length > ".md".length &&
                path.split('/').all { WorkspacePathParser.entryName(it) == it } &&
                path.none { it.category == CharCategory.FORMAT } &&
                ToolDataPrivacy.redactText(path) == path

        internal fun blockedSummary(context: Context?, markdown: String): String {
            val notice = context?.getString(R.string.bot98_goalfile_blocked)
                ?: "I couldn't save the report. Check workspace access and confirm an available .md path."
            val retained = ToolDataPrivacy.redactText(markdown).take(MAX_MARKDOWN_CHARS).trim()
            if (retained.isEmpty()) return notice
            val action = context?.getString(R.string.bot98_goalfile_manual_save)
                ?: "You can copy the report below and save it in the workspace."
            return "$notice $action\n\n$retained"
        }

        internal fun savedSummary(context: Context?, path: String): String =
            context?.getString(R.string.bot98_goalfile_saved, path) ?: "I saved and checked the report at $path."
    }
}
