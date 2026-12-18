package io.zer0.muse.feedback

import io.zer0.common.Logger
import io.zer0.muse.debug.DebugLogEntry
import io.zer0.muse.debug.DebugLogStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException

class FeedbackDebugLogExporterTest {
    @Test
    fun loggerAndStoreDistinguishArchiveVerificationAndChatSnapshotWrite() = withLogStore {
        val archiveError = archiveException("校验失败：期望 fixture-hash-A，实际 fixture-hash-B").apply {
            stackTrace = arrayOf(
                frame(RUNTIME, "checkArchive", 380),
                frame(RUNTIME, "fetchBlocking", 491),
                frame(RUNTIME, "validateContentRange", 620),
            )
        }
        val chatError = IOException("Échec de l’enregistrement", SocketTimeoutException("接続がタイムアウトした")).apply {
            stackTrace = arrayOf(
                frame("android.database.sqlite.SQLiteConnection", "nativeExecute", 3),
                frame(CHAT, "persistInterruptedAssistant", 553),
            )
        }
        Logger.e("RuntimeInstaller", "运行环境解包或切换失败: fixture-detail", archiveError)
        Logger.e("ChatVM", "persistInterruptedAssistant upsertMessage failed", chatError)

        val recorded = DebugLogStore.getAll()
        assertTrue(recorded.first().throwable.orEmpty().startsWith("java.lang.Throwable: "))
        assertTrue(recorded.last().throwable.orEmpty().contains("Caused by:"))
        val rendered = checkNotNull(FeedbackDebugLogExporter.build(recorded))
        assertTrue(rendered.contains(
            "[RuntimeInstaller] event=runtime_extract_or_activate_failed error=ArchiveVerificationException " +
                "site=RuntimeDownloader.checkArchive:380,RuntimeDownloader.fetchBlocking:491",
        ))
        assertTrue(rendered.contains(
            "[ChatVM] event=chat_interrupted_snapshot_write_failed error=IOException,SocketTimeoutException " +
                "site=ChatStreamCoordinator.persistInterruptedAssistant:553",
        ))
        listOf("fixture-hash", "fixture-detail", "Échec", "接続", "Caused by:", "SQLiteConnection", "validateContentRange")
            .forEach { assertFalse(rendered.contains(it)) }
    }

    @Test
    fun unknownClassesAndForgedStackTextCannotEnterTheExport() = withLogStore {
        val fabricatedFrame = "at $RUNTIME.checkArchive(RuntimeDownloader.kt:8888)"
        val privateText = """北京 李某 user-fixture-95 /fixture/private/body.json {"body":"sensitive-fixture"}
            |https://fixture.invalid/path?token=private-fixture
            |$fabricatedFrame
            |Caused by: java.net.SocketTimeoutException: spoofed-fixture
        """.trimMargin()
        val throwable = UnknownDiagnosticException(privateText).apply {
            stackTrace = arrayOf(
                frame("io.zer0.muse.runtime.fixtureUser", "checkArchive", 101),
                frame(RUNTIME, "privateFixtureToken", 102),
                frame(RUNTIME, "readPartMetadata", 0, "/fixture/private/pretend.kt"),
            )
        }
        Logger.w("synthetic-user-tag", privateText, throwable)
        DebugLogStore.log(
            "SyntheticLevel",
            "ChatVM",
            "persistCurrentAssistant failed",
            UnknownDiagnosticException(privateText),
        )
        DebugLogStore.log("WARN", "ChatVM", "persistCurrentAssistant failed: sensitive-fixture")
        DebugLogStore.log("WARN", "RuntimeDownloader", "下载断点元数据损坏，重新读取响应校验头")
        val rendered = checkNotNull(FeedbackDebugLogExporter.build(DebugLogStore.getAll()))
        assertTrue(rendered.contains("WARN [other] event=- error=unknown site=RuntimeDownloader.readPartMetadata"))
        assertTrue(rendered.contains("OTHER [ChatVM] event=- error=unknown site=-"))
        assertTrue(rendered.contains("WARN [ChatVM] event=- error=none site=-"))
        assertTrue(rendered.contains("[RuntimeDownloader] event=runtime_resume_metadata_invalid"))
        listOf(
            "北京", "李某", "user-fixture", "sensitive-fixture", "fixture.invalid", "private-fixture",
            "privateFixtureToken", "fixtureUser", "8888", "Token", "spoofed-fixture", "SocketTimeoutException",
            "synthetic-user-tag", "/fixture/private", ".kt", "SyntheticLevel",
        ).forEach { assertFalse(rendered.contains(it)) }
    }

    @Test
    fun excessiveStackAndMessageAreReducedToTheBoundedFields() = withLogStore {
        val deep = IOException("synthetic-remote-marker🧪".repeat(80_000)).apply {
            stackTrace = Array(5_000) { index ->
                if (index < 32) frame("fixture.Library", "fixtureMethod", 1)
                else frame(RUNTIME, "checkArchive", 380)
            }
        }
        // Use the store directly for a large synthetic message to avoid retaining it in local JVM log outputs.
        DebugLogStore.log("ERROR", "RuntimeInstaller", "安装失败: " + "synthetic-marker".repeat(80_000), deep)
        val rendered = checkNotNull(FeedbackDebugLogExporter.build(DebugLogStore.getAll()))
        assertTrue(rendered.contains("event=runtime_install_failed error=IOException site=-"))
        assertTrue(rendered.length < 200)
        assertFalse(rendered.contains("synthetic"))
        assertFalse(rendered.contains("fixture"))
    }

    @Test
    fun emptyAndVerySmallLimitsProduceNoReport() {
        val entry = DebugLogEntry(1, 42L, "WARN", "RuntimeDownloader", "fixture")
        assertNull(FeedbackDebugLogExporter.build(emptyList()))
        assertNull(FeedbackDebugLogExporter.build(listOf(entry), 0))
        assertNull(FeedbackDebugLogExporter.build(listOf(entry), 2))
    }

    @Test
    fun oneMiBIsAHardUtf8LimitAndNewestEntriesSurvive() {
        val oldest = DebugLogEntry(1, 0L, "INFO", "oldest-fixture", "قديم")
        val padding = DebugLogEntry(2, 42L, "WARN", "RuntimeInstaller", "安装失败: 例子")
        val newest = DebugLogEntry(3, 43L, "ERROR", "ChatVM", "persistCurrentAssistant failed")
        val max = 1_048_576L
        val rendered = checkNotNull(FeedbackDebugLogExporter.build(listOf(oldest) + List(25_000) { padding } + newest, max + 1))
        val size = rendered.encodeToByteArray().size.toLong()
        assertTrue(size > max - 128)
        assertTrue(size <= max)
        assertEquals(rendered.length.toLong(), size)
        assertFalse(rendered.contains("1970-01-01T00:00:00Z "))
        assertTrue(rendered.lineSequence().last { it.isNotEmpty() }.contains("event=chat_snapshot_write_failed"))
    }

    private fun archiveException(message: String): Throwable {
        val constructor = Class.forName("$RUNTIME\$ArchiveVerificationException")
            .getDeclaredConstructor(String::class.java)
        constructor.isAccessible = true
        return checkNotNull(constructor.newInstance(message) as? Throwable)
    }

    private fun frame(owner: String, method: String, line: Int, source: String = "SourceFile"): StackTraceElement =
        StackTraceElement(owner, method, source, line)

    private fun withLogStore(test: () -> Unit) {
        val previousSink = Logger.sink
        val enabled = Logger.enabled
        DebugLogStore.clear()
        Logger.enabled = true
        Logger.sink = DebugLogStore::log
        try {
            test()
        } finally {
            Logger.sink = previousSink
            Logger.enabled = enabled
            DebugLogStore.clear()
        }
    }

    private class UnknownDiagnosticException(message: String) : RuntimeException(message)

    private companion object {
        const val RUNTIME = "io.zer0.muse.runtime.RuntimeDownloader"
        const val CHAT = "io.zer0.muse.ui.chat.ChatStreamCoordinator"
    }
}
