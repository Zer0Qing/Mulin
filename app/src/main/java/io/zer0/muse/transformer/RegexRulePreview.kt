package io.zer0.muse.transformer

import io.zer0.common.Logger
import io.zer0.muse.data.assistant.AssistantRegex
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.FutureTask
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.regex.PatternSyntaxException
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

internal enum class RegexRuleError { EMPTY_PATTERN, INVALID_PATTERN, INVALID_REPLACEMENT }

internal sealed interface RegexPreview {
    data class Replaced(val text: String, val matches: Int) : RegexPreview
    data class Invalid(val error: RegexRuleError) : RegexPreview
    data object LimitReached : RegexPreview
}

internal fun validateRegexRule(pattern: String, replacement: String): RegexRuleError? {
    if (pattern.isEmpty()) return RegexRuleError.EMPTY_PATTERN
    val compiled = try {
        RegexTransformer.compile(pattern)
    } catch (_: PatternSyntaxException) {
        return RegexRuleError.INVALID_PATTERN
    } catch (_: StackOverflowError) {
        return RegexRuleError.INVALID_PATTERN
    }
    val groups = compiled.toPattern().matcher("").groupCount()
    return if (validReplacement(replacement, groups)) null else RegexRuleError.INVALID_REPLACEMENT
}

private fun validReplacement(replacement: String, groups: Int): Boolean {
    var index = 0
    while (index < replacement.length) {
        when (replacement[index++]) {
            '\\' -> if (index++ == replacement.length) return false
            '$' -> {
                val next = replacement.getOrNull(index) ?: return false
                if (next == '{') {
                    val end = replacement.indexOf('}', startIndex = index + 1)
                    if (end == -1 || !groupName.matches(replacement.substring(index + 1, end))) return false
                    index = end + 1
                } else {
                    if (next !in '0'..'9' || next - '0' > groups) return false
                    index++
                }
            }
            else -> Unit
        }
    }
    return true
}

private val groupName = Regex("[A-Za-z][A-Za-z0-9]*")

internal object RegexRulePreview {
    const val MAX_SAMPLE_CHARS = 4_000
    const val MAX_DISPLAY_CHARS = 128_000
    private const val MAX_OUTPUT_CHARS = 256_000
    private const val MAX_REPLACEMENT_CHARS = 4_096
    private const val WORK_TIMEOUT_MS = 700L

    // Keep a stalled native matcher away from the UI and the general coroutine pools.
    private val worker = ThreadPoolExecutor(1, 1, 30L, TimeUnit.SECONDS, ArrayBlockingQueue(4)) { job ->
        Thread(job, "Muse regex display").apply { isDaemon = true }
    }.apply { allowCoreThreadTimeOut(true) }

    suspend fun sample(rule: AssistantRegex, text: String): RegexPreview {
        if (text.length > MAX_SAMPLE_CHARS) return RegexPreview.LimitReached
        return withinBudget { replace(rule, text) } ?: RegexPreview.LimitReached
    }

    suspend fun display(rules: List<AssistantRegex>, text: String, scope: String): String {
        if (text.isEmpty() || text.length > MAX_DISPLAY_CHARS) return text
        val applicable = rules.filter { it.enabled && it.visualOnly && (it.affectingScope == "both" || it.affectingScope == scope) }
        if (applicable.isEmpty()) return text
        return withinBudget {
            applicable.fold(text) { current, rule ->
                when (val result = replace(rule, current)) {
                    is RegexPreview.Replaced -> result.text
                    is RegexPreview.Invalid, RegexPreview.LimitReached -> current
                }
            }
        } ?: text
    }

    private fun replace(rule: AssistantRegex, text: String): RegexPreview {
        validateRegexRule(rule.findRegex, rule.replaceString)?.let { return RegexPreview.Invalid(it) }
        if (rule.replaceString.length > MAX_REPLACEMENT_CHARS) return RegexPreview.LimitReached
        val matcher = RegexTransformer.compile(rule.findRegex).toPattern().matcher(text)
        val output = StringBuffer(text.length)
        var matches = 0
        try {
            while (!Thread.currentThread().isInterrupted && matcher.find()) {
                matcher.appendReplacement(output, rule.replaceString)
                if (output.length > MAX_OUTPUT_CHARS) return RegexPreview.LimitReached
                matches++
            }
            if (Thread.currentThread().isInterrupted) return RegexPreview.LimitReached
            matcher.appendTail(output)
        } catch (_: IllegalArgumentException) {
            return RegexPreview.Invalid(RegexRuleError.INVALID_REPLACEMENT)
        } catch (_: IndexOutOfBoundsException) {
            return RegexPreview.Invalid(RegexRuleError.INVALID_REPLACEMENT)
        }
        if (output.length > MAX_OUTPUT_CHARS) return RegexPreview.LimitReached
        return RegexPreview.Replaced(output.toString(), matches)
    }

    private suspend fun <T> withinBudget(block: () -> T): T? = withTimeoutOrNull(WORK_TIMEOUT_MS) {
        suspendCancellableCoroutine { continuation ->
            val task = FutureTask {
                try {
                    continuation.resume(block())
                } catch (error: Exception) {
                    Logger.w("RegexRulePreview", "Could not complete bounded replacement", error)
                    continuation.resume(null)
                } catch (_: StackOverflowError) {
                    continuation.resume(null)
                }
            }
            continuation.invokeOnCancellation {
                task.cancel(true)
                worker.remove(task)
            }
            try {
                worker.execute(task)
            } catch (_: RejectedExecutionException) {
                continuation.resume(null)
            }
        }
    }
}
