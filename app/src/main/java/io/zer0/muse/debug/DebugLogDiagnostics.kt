package io.zer0.muse.debug

import io.zer0.common.Logger

class DebugLogDiagnostics private constructor(
    internal val errors: List<String>,
    internal val sites: List<String>,
) {
    internal companion object {
        private const val MAX_ERRORS = 2
        private const val MAX_SITES = 2
        private const val MAX_FRAMES_TO_INSPECT = 32
        private const val MAX_LINE_NUMBER = 99_999

        private val errorNames = mapOf(
            "io.zer0.muse.runtime.RuntimeDownloader\$ArchiveVerificationException" to "ArchiveVerificationException",
            "io.zer0.muse.runtime.RuntimeDownloader\$RestartFromZeroException" to "RestartFromZeroException",
            "io.zer0.muse.runtime.RuntimeInstaller\$RuntimeInstallException" to "RuntimeInstallException",
            "io.zer0.muse.runtime.RuntimeMissing\$RequiresInstallException" to "RequiresRuntimeInstall",
            "io.zer0.muse.runtime.GuardedHttpConnector\$RejectedUrlException" to "RejectedDownloadUrl",
            "android.database.sqlite.SQLiteFullException" to "SQLiteFullException",
            "android.database.sqlite.SQLiteConstraintException" to "SQLiteConstraintException",
            "android.database.sqlite.SQLiteDiskIOException" to "SQLiteDiskIOException",
            "android.database.sqlite.SQLiteDatabaseCorruptException" to "SQLiteDatabaseCorruptException",
            "java.io.IOException" to "IOException",
            "java.io.FileNotFoundException" to "FileNotFoundException",
            "java.io.EOFException" to "EOFException",
            "java.net.SocketTimeoutException" to "SocketTimeoutException",
            "java.net.UnknownHostException" to "UnknownHostException",
            "java.net.ConnectException" to "ConnectException",
            "javax.net.ssl.SSLException" to "SSLException",
            "javax.net.ssl.SSLHandshakeException" to "SSLHandshakeException",
            "java.lang.IllegalStateException" to "IllegalStateException",
            "java.lang.IllegalArgumentException" to "IllegalArgumentException",
            "java.lang.SecurityException" to "SecurityException",
            "java.util.zip.ZipException" to "ZipException",
        )

        private val locations = mapOf(
            "io.zer0.muse.runtime.RuntimeDownloader" to Location(
                "RuntimeDownloader", setOf("checkArchive", "fetchBlocking", "validateContentRange", "readPartMetadata"),
            ),
            "io.zer0.muse.runtime.RuntimeInstaller" to Location(
                "RuntimeInstaller", setOf("install", "installVerifiedArchive", "storageFailure"),
            ),
            "io.zer0.muse.runtime.TarGzExtractor" to Location(
                "TarGzExtractor", setOf("extract", "validateChecksum", "processRegularMember", "resolveInside"),
            ),
            "io.zer0.muse.ui.chat.ChatStreamCoordinator" to Location(
                "ChatStreamCoordinator", setOf("persistCurrentAssistant", "persistInterruptedAssistant", "applyTransformers"),
            ),
        )

        fun capture(throwable: Throwable): DebugLogDiagnostics {
            val errors = Logger.diagnosticExceptionTypes(throwable).mapNotNull(errorNames::get).distinct().take(MAX_ERRORS)
            // Exception text can contain line breaks that resemble frames. Use the JVM frame data only.
            val sites = throwable.stackTrace.asSequence().take(MAX_FRAMES_TO_INSPECT)
                .mapNotNull(::siteFor).distinct().take(MAX_SITES).toList()
            return DebugLogDiagnostics(errors, sites)
        }

        private fun siteFor(frame: StackTraceElement): String? {
            val location = locations[frame.className] ?: return null
            val approved = location.methods.firstOrNull { it == frame.methodName } ?: return null
            val code = "${location.label}.$approved"
            val line = frame.lineNumber
            return if (line in 1..MAX_LINE_NUMBER) "$code:$line" else code
        }

        private data class Location(val label: String, val methods: Set<String>)
    }
}
