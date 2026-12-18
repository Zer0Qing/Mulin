package io.zer0.muse.diagnostic

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.BuildConfig
import io.zer0.muse.R
import io.zer0.muse.schedule.BackgroundWakeDiagnostics
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.util.ShareIntentHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

object DiagnosticExporter {
    suspend fun exportZip(context: Context): Uri? = exportZip(context, captureEntries(context))

    private suspend fun exportZip(context: Context, entries: Map<String, String>): Uri? {
        val file = buildDiagnosticZip(context, entries) ?: return null
        return resultOf {
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        }.onError { _, _ ->
            Logger.w("DiagnosticExporter", "Could not create a diagnostic sharing URI")
            file.delete()
        }.getOrNull()
    }

    internal suspend fun captureEntries(context: Context): Map<String, String> = withContext(Dispatchers.IO) {
        val background = resultOf {
            BackgroundWakeDiagnostics.collectWithSettings(context)
        }.onError { _, _ ->
            Logger.w("DiagnosticExporter", "Could not collect background work state")
        }.getOrNull()
        buildMap {
            val traces = SharedGenerationTrace.recent()
            if (traces.isNotEmpty()) {
                put(
                    "generation-trace.jsonl",
                    traces.joinToString("\n", postfix = "\n") {
                        AppJson.encodeToString(SharedGenerationTrace.serializer(), it)
                    },
                )
            }
            put("device-info.txt", buildDeviceInfo())
            put("background-work.txt", BackgroundWakeDiagnostics.formatSnapshot(background))
        }
    }

    internal suspend fun buildDiagnosticZip(context: Context): File? = buildDiagnosticZip(context, captureEntries(context))

    private suspend fun buildDiagnosticZip(context: Context, entries: Map<String, String>): File? = withContext(Dispatchers.IO) {
        resultOf {
            val file = File.createTempFile("muse-diagnostics-", ".zip", context.cacheDir)
            var complete = false
            try {
                ZipOutputStream(file.outputStream().buffered()).use { zip ->
                    entries.forEach { (name, content) -> zip.writeTextEntry(name, content) }
                }
                complete = true
                file
            } finally {
                if (!complete) file.delete()
            }
        }.onError { _, _ ->
            Logger.w("DiagnosticExporter", "Could not write diagnostic archive")
        }.getOrNull()
    }

    suspend fun share(context: Context) = share(context, captureEntries(context))

    internal suspend fun share(context: Context, entries: Map<String, String>) {
        val uri = exportZip(context, entries)
        if (uri == null) {
            MuseToast.show(context.getString(R.string.settings_diagnostics_export_failed))
            return
        }
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "application/zip"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, context.getString(R.string.diagnostic_export_subject))
        }
        ShareIntentHelper.startChooserSafely(
            context = context,
            shareIntent = intent,
            chooserTitle = context.getString(R.string.diagnostic_export_title),
        )
    }

    private fun ZipOutputStream.writeTextEntry(name: String, text: String) {
        putNextEntry(ZipEntry(name))
        write(text.encodeToByteArray())
        closeEntry()
    }

    private fun buildDeviceInfo(): String = buildString {
        appendLine("app: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
        appendLine("android_api: ${Build.VERSION.SDK_INT}")
        appendLine("abi: ${Build.SUPPORTED_ABIS.joinToString()}")
    }
}
