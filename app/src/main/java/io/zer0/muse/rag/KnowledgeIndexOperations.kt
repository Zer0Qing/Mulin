package io.zer0.muse.rag

import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.common.resultOf
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.knowledge.KnowledgeBaseDao
import io.zer0.muse.knowledge.storage.KnowledgeLibraryUnavailable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal sealed interface KnowledgeIndexTarget {
    data class Document(val id: String, val title: String) : KnowledgeIndexTarget
    data class Library(val id: String, val name: String) : KnowledgeIndexTarget
    data object AllLibraries : KnowledgeIndexTarget
    data object KeywordRepair : KnowledgeIndexTarget
}

internal sealed interface KnowledgeIndexOperation {
    val target: KnowledgeIndexTarget

    data class Running(
        override val target: KnowledgeIndexTarget,
        val done: Int = 0,
        val total: Int = 0,
    ) : KnowledgeIndexOperation

    data class Completed(
        override val target: KnowledgeIndexTarget,
        val report: KnowledgeReindexReport,
    ) : KnowledgeIndexOperation

    data class Failed(
        override val target: KnowledgeIndexTarget,
        val issue: KnowledgeIndexIssue,
    ) : KnowledgeIndexOperation
}

internal class KnowledgeIndexOperations(
    private val scope: CoroutineScope,
    private val rag: RagService,
    private val settings: SettingsRepository,
    private val libraries: KnowledgeBaseDao,
) {
    private val current = MutableStateFlow<KnowledgeIndexOperation?>(null)
    val state = current.asStateFlow()

    @Synchronized
    fun start(target: KnowledgeIndexTarget): Boolean {
        if (current.value is KnowledgeIndexOperation.Running) return false
        val generation = ProcessWriteGate.generation
        current.value = KnowledgeIndexOperation.Running(target)
        scope.launch {
            try {
                current.value = KnowledgeIndexOperation.Completed(target, run(target, generation))
            } catch (cancelled: CancellationException) {
                current.value = null
                throw cancelled
            } catch (error: Exception) {
                Logger.w("KnowledgeIndex", "Could not complete the knowledge index operation", error)
                val issue = if (target == KnowledgeIndexTarget.KeywordRepair && error !is KnowledgeRestoreInProgress) {
                    KnowledgeIndexIssue.KeywordRepair
                } else {
                    KnowledgeIndexIssue.from(error)
                }
                current.value = KnowledgeIndexOperation.Failed(target, issue)
            }
        }
        return true
    }

    fun clear(result: KnowledgeIndexOperation) {
        if (result !is KnowledgeIndexOperation.Running) current.compareAndSet(result, null)
    }

    private suspend fun run(target: KnowledgeIndexTarget, generation: Long): KnowledgeReindexReport {
        if (target == KnowledgeIndexTarget.KeywordRepair) {
            rag.repairKnowledgeKeywordIndex(generation)
            return KnowledgeReindexReport(0)
        }
        val config = settings.getRagConfig()
        if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) throw KnowledgeRestoreInProgress()
        if (target is KnowledgeIndexTarget.Document) {
            check(rag.reindexDocument(target.id, config, restoreGeneration = generation) > 0)
            return KnowledgeReindexReport(1)
        }
        val ids = if (target is KnowledgeIndexTarget.Library) {
            if (libraries.getById(target.id) == null) throw KnowledgeLibraryUnavailable()
            listOf(target.id)
        } else {
            libraries.getAll().map { it.id }
        }
        val report = rag.reindexKnowledgeLibraries(ids, config, restoreGeneration = generation) { done, total ->
            current.value = KnowledgeIndexOperation.Running(target, done, total)
        }
        if (target == KnowledgeIndexTarget.AllLibraries && report.succeeded > 0 &&
            report.failures.isEmpty() && report.internalFailures == 0 && generation == ProcessWriteGate.generation
        ) {
            resultOf { settings.saveLastEmbeddingModelKey(RagConfig.embeddingModelKey(config)) }
                .onError { _, error -> Logger.w("KnowledgeIndex", "Could not record the last embedding model", error) }
        }
        return report
    }
}
