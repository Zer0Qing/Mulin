package io.zer0.muse.quicktask

import android.app.NotificationManager
import android.appwidget.AppWidgetManager
import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.CalendarContract
import android.provider.OpenableColumns
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.content.FileProvider
import androidx.core.graphics.createBitmap
import androidx.glance.appwidget.updateAll
import io.zer0.common.Logger
import io.zer0.muse.doc.DocumentParser
import io.zer0.muse.doc.DocumentSourceExcerpt
import io.zer0.muse.doc.DocumentSourceLocation
import io.zer0.muse.doc.DocumentSourceSelection
import io.zer0.muse.doc.OcrManager
import io.zer0.muse.doc.OfficePreviewFormat
import io.zer0.muse.intent.hasExternalShareGrant
import io.zer0.muse.intent.sharedStreamUris
import io.zer0.muse.notification.ReminderNotificationAccess
import io.zer0.muse.notification.reminderNotificationAccess
import io.zer0.muse.tools.reminder.ReminderAlarmReceiver
import io.zer0.muse.tools.reminder.ReminderAlarmScheduler
import io.zer0.muse.tools.reminder.ReminderStore
import io.zer0.muse.widget.MuseQuickWidget
import io.zer0.muse.widget.MuseQuickWidgetReceiver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream

internal sealed interface QuickTaskInput {
    data class Content(
        val text: String,
        val missing: Int = 0,
        val fromFile: Boolean = false,
        val originals: List<IncomingInboxFile> = emptyList(),
    ) : QuickTaskInput
    data class Template(val template: SharedTaskTemplate) : QuickTaskInput
}

internal class QuickTaskPlatform(private val context: Context) {
    private val resolver = context.contentResolver
    private val ocr by lazy(::OcrManager)
    private val documents by lazy { DocumentParser() }
    private data class AttachmentRead(val text: String, val original: IncomingInboxFile?)

    suspend fun receive(intent: Intent): QuickTaskInput = withContext(Dispatchers.IO) {
        val startedAt = SystemClock.elapsedRealtime()
        if (intent.type == QuickTaskTemplateFile.MIME) {
            val uri = if (intent.action == Intent.ACTION_VIEW) intent.data else intent.sharedStreamUris().singleOrNull()
            requireNotNull(uri)
            require(context.hasExternalShareGrant(uri))
            return@withContext QuickTaskInput.Template(readTemplate(uri))
        }
        require(intent.action == Intent.ACTION_SEND || intent.action == Intent.ACTION_SEND_MULTIPLE)
        val sharedText = (intent.getCharSequenceExtra(Intent.EXTRA_TEXT) ?: intent.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text)
            ?.take(QuickTaskDrafts.SOURCE_LIMIT)?.toString().orEmpty()
        val files = intent.sharedStreamUris()
        var missing = (files.size - QuickTaskInboxFile.MAX_FILES_PER_MATERIAL).coerceAtLeast(0)
        val loaded = mutableListOf(sharedText).filterTo(mutableListOf(), String::isNotBlank)
        val originals = mutableListOf<IncomingInboxFile>()
        var remaining = QuickTaskInboxFile.STORAGE_BYTES
        for (uri in files.take(QuickTaskInboxFile.MAX_FILES_PER_MATERIAL)) {
            if (!context.hasExternalShareGrant(uri)) {
                missing++
                continue
            }
            val original = try {
                readOriginal(uri, remaining)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Logger.w("QuickTask", "读取文件原件失败 (${error.javaClass.simpleName})")
                null
            }
            val read = try {
                readAttachment(uri, original)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Logger.w("QuickTask", "一份分享材料读取失败 (${error.javaClass.simpleName})")
                AttachmentRead("", original)
            }
            read.original?.let { retained ->
                if (originals.none { it.metadata.hash == retained.metadata.hash }) {
                    originals += retained
                    remaining -= retained.metadata.size
                }
            }
            if (read.text.isBlank()) missing++ else loaded += read.text
        }
        Logger.d(
            "QuickTask",
            "Share read in ${SystemClock.elapsedRealtime() - startedAt} ms (files=${files.size}, unread=$missing, originals=${originals.size})",
        )
        QuickTaskInput.Content(loaded.joinToString("\n").take(QuickTaskDrafts.SOURCE_LIMIT), missing, files.isNotEmpty(), originals)
    }

    private fun readOriginal(uri: Uri, remaining: Long): IncomingInboxFile? {
        val mime = resolver.getType(uri)?.lowercase()?.takeIf { it in QuickTaskInboxFile.TYPES } ?: return null
        val limit = minOf(remaining, QuickTaskInboxFile.FILE_BYTES.toLong()).toInt()
        if (limit <= 0) return null
        val bytes = resolver.openInputStream(uri)?.use { it.readPrefix(limit + 1) } ?: return null
        if (bytes.size !in 1..limit) return null
        val title = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
        val safeTitle = title.orEmpty().filterNot(Char::isISOControl).trim().take(160).ifEmpty { mime.substringAfter('/') }
        return IncomingInboxFile(QuickTaskInboxFile(quickTaskDigest(bytes), safeTitle, mime, bytes.size), bytes)
    }

    fun openOriginal(original: QuickTaskInboxFile, file: File): Intent {
        val uri = originalUri(original, file)
        return Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, original.mime)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    fun shareMaterial(material: QuickTaskInboxMaterial, originals: List<Pair<QuickTaskInboxFile, File>>): Intent {
        val uris = originals.map { (metadata, file) -> originalUri(metadata, file) }
        val mime = originals.map { it.first.mime }.distinct().singleOrNull() ?: "*/*"
        return when (uris.size) {
            0 -> Intent(Intent.ACTION_SEND).setType("text/plain")
            1 -> Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uris.first())
            else -> Intent(Intent.ACTION_SEND_MULTIPLE).setType(mime).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
        }.apply {
            if (material.text.isNotBlank()) putExtra(Intent.EXTRA_TEXT, material.text)
            if (uris.isNotEmpty()) {
                clipData = ClipData.newUri(resolver, material.label, uris.first()).apply {
                    uris.drop(1).forEach { addItem(ClipData.Item(it)) }
                }
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
    }

    private fun originalUri(original: QuickTaskInboxFile, file: File): Uri =
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file, original.title)

    suspend fun readTemplate(uri: Uri): SharedTaskTemplate = withContext(Dispatchers.IO) {
        QuickTaskTemplateFile.decode(readPrefix(uri, QuickTaskTemplateFile.MAX_BYTES + 1))
    }

    suspend fun pickContent(uri: Uri): QuickTaskInput.Content = withContext(Dispatchers.IO) {
        val original = readOriginal(uri, QuickTaskInboxFile.FILE_BYTES.toLong())
        val read = readAttachment(uri, original)
        val text = read.text.take(QuickTaskDrafts.SOURCE_LIMIT)
        QuickTaskInput.Content(text, if (text.isBlank()) 1 else 0, fromFile = true, originals = listOfNotNull(read.original))
    }

    suspend fun indexOriginal(original: QuickTaskInboxFile, bytes: ByteArray): QuickTaskInboxFile = withContext(Dispatchers.IO) {
        require(original.canIndexExcerpts && bytes.size == original.size && quickTaskDigest(bytes) == original.hash)
        val indexed = checkNotNull(readAttachment(Uri.EMPTY, IncomingInboxFile(original, bytes)).original?.metadata)
        check(indexed.excerptsIndexed)
        indexed
    }

    private suspend fun readAttachment(uri: Uri, original: IncomingInboxFile?): AttachmentRead {
        val selected = when (val mime = original?.metadata?.mime ?: resolver.getType(uri)?.lowercase()) {
            "application/pdf" -> pdfText(uri, original?.bytes)
            else -> readOfficeSources(uri, mime, original?.bytes)
        }
        if (selected == null) return AttachmentRead(readContent(uri), original)
        val retained = original?.let {
            it.copy(
                metadata = it.metadata.copy(
                    excerpts = selected.excerpts,
                    excerptsTruncated = selected.truncated,
                    pdfPageCount = selected.pdfPageCount,
                    excerptsIndexed = it.metadata.mime != "application/pdf" || selected.pdfPageCount != null,
                ),
            )
        }
        return AttachmentRead(selected.text, retained)
    }

    private suspend fun readOfficeSources(uri: Uri, mime: String?, original: ByteArray?): DocumentSourceSelection? {
        val format = OfficePreviewFormat.entries.firstOrNull { it.mimeType == mime } ?: return null
        if (original == null) return DocumentSourceSelection(readOffice(uri, format.mimeType), emptyList())
        val file = File.createTempFile("quick-task-office-", ".${format.extension}", context.cacheDir)
        try {
            file.writeBytes(original)
            val operation = kotlinx.coroutines.currentCoroutineContext()
            return documents.parseOfficeSources(Uri.fromFile(file), format, context) { operation.ensureActive() }.getOrThrow()
        } finally {
            if (!file.delete() && file.exists()) Logger.w("QuickTask", "Could not remove the temporary Office document")
        }
    }

    private suspend fun readContent(uri: Uri): String {
        if (uri.scheme != "content") return ""
        return when (val mime = resolver.getType(uri)?.lowercase()) {
            "application/pdf" -> pdfText(uri, null).text
            null, "application/octet-stream" -> ""
            else -> when {
                OfficePreviewFormat.entries.any { it.mimeType == mime } -> readOffice(uri, mime)
                mime.startsWith("image/") -> ocr.recognize(uri, context)
                mime.startsWith("text/") -> readPrefix(uri, QuickTaskDrafts.SOURCE_LIMIT * 4)
                    .takeUnless { '\u0000' in it }.orEmpty()
                else -> ""
            }
        }
    }

    private suspend fun readOffice(uri: Uri, mime: String): String {
        val format = OfficePreviewFormat.entries.first { it.mimeType == mime }
        val coroutine = kotlinx.coroutines.currentCoroutineContext()
        return documents.parseOfficePreview(uri, format, context) { coroutine.ensureActive() }
            .getOrNull().orEmpty().take(QuickTaskDrafts.SOURCE_LIMIT)
    }

    private suspend fun pdfText(uri: Uri, original: ByteArray?): DocumentSourceSelection = withContext(Dispatchers.IO) {
        val file = File.createTempFile("quick-task-", ".pdf", context.cacheDir)
        try {
            if (original != null) {
                file.writeBytes(original)
            } else {
                val input = resolver.openInputStream(uri) ?: return@withContext DocumentSourceSelection("", emptyList())
                input.use { source ->
                    file.outputStream().use { sink ->
                        var remaining = DocumentParser.PDF_EXCERPT_MAX_SOURCE_BYTES
                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                        while (remaining > 0) {
                            ensureActive()
                            val count = source.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                            if (count < 0) break
                            sink.write(buffer, 0, count)
                            remaining -= count
                        }
                        if (source.read() != -1) return@withContext DocumentSourceSelection("", emptyList(), truncated = true)
                    }
                }
            }
            val native = documents.parsePdfExcerpt(file, context, QuickTaskDrafts.SOURCE_LIMIT) { ensureActive() }.getOrNull()
            val text = native?.text.orEmpty().take(QuickTaskDrafts.SOURCE_LIMIT)
            val pages = native?.pages.orEmpty()
            val numbers = pages.mapNotNull { (it.location as? DocumentSourceLocation.PdfPage)?.number }.toSet()
            val remaining = QuickTaskDrafts.SOURCE_LIMIT - text.length
            val expected = native?.pageCount?.coerceAtMost(DocumentParser.PDF_EXCERPT_MAX_PAGES)
            val scanned = if (remaining > 0 && (expected == null || expected > numbers.size)) {
                scanPdf(file, numbers, remaining)
            } else {
                null
            }
            val combined = (pages + scanned?.excerpts.orEmpty())
                .sortedBy { (it.location as? DocumentSourceLocation.PdfPage)?.number }
            val joined = if (scanned?.excerpts.isNullOrEmpty()) text else combined.joinToString("\n") { it.text }
            var budget = DocumentSourceExcerpt.MAX_SOURCE_CHARS
            val bounded = combined.mapNotNull { page ->
                val excerpt = page.text.take(budget).trimEnd()
                budget -= excerpt.length
                if (excerpt.isEmpty()) null else page.copy(text = excerpt)
            }
            DocumentSourceSelection(
                text = joined.take(QuickTaskDrafts.SOURCE_LIMIT),
                excerpts = bounded,
                truncated = native?.truncated == true || scanned?.truncated == true || joined.length > QuickTaskDrafts.SOURCE_LIMIT,
                pdfPageCount = (native?.pageCount ?: scanned?.pdfPageCount)?.takeIf { it > 0 },
            )
        } finally {
            if (!file.delete() && file.exists()) Logger.w("QuickTask", "Could not remove the temporary PDF")
        }
    }

    private suspend fun scanPdf(file: File, existingPages: Set<Int>, maxChars: Int): DocumentSourceSelection? {
        val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        val renderer = try {
            PdfRenderer(descriptor)
        } catch (failure: Exception) {
            descriptor.close()
            Logger.w("QuickTask", "Could not open a scanned PDF (${failure.javaClass.simpleName})")
            return null
        }
        return renderer.use { pdf ->
            val candidates = (1..minOf(pdf.pageCount, DocumentParser.PDF_EXCERPT_MAX_PAGES)).filterNot(existingPages::contains)
            var budget = maxChars
            var truncated = candidates.size > 3 || pdf.pageCount > DocumentParser.PDF_EXCERPT_MAX_PAGES
            val excerpts = mutableListOf<DocumentSourceExcerpt>()
            for (number in candidates.take(3)) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                val bitmap = pdf.openPage(number - 1).use { page ->
                    val scale = 1_600f / maxOf(page.width, page.height, 1)
                    createBitmap((page.width * scale).toInt().coerceAtLeast(1), (page.height * scale).toInt().coerceAtLeast(1)).also {
                        it.eraseColor(Color.WHITE)
                        page.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    }
                }
                val recognized = ocr.recognize(bitmap).trim()
                val pageText = recognized.take(budget)
                if (pageText.isNotBlank()) {
                    excerpts += DocumentSourceExcerpt(DocumentSourceLocation.PdfPage(number), pageText, fromOcr = true)
                    budget -= pageText.length
                }
                if (recognized.length > pageText.length || budget == 0) {
                    truncated = true
                    break
                }
            }
            DocumentSourceSelection("", excerpts, truncated, pdf.pageCount)
        }
    }

    private fun readPrefix(uri: Uri, limit: Int): String {
        val bytes = resolver.openInputStream(uri)?.use { stream -> stream.readPrefix(limit) }
        return bytes?.decodeToString().orEmpty()
    }

    private fun InputStream.readPrefix(limit: Int): ByteArray {
        val bytes = ByteArray(limit)
        var position = 0
        while (position < bytes.size) {
            val count = read(bytes, position, bytes.size - position)
            if (count <= 0) break
            position += count
        }
        return bytes.copyOf(position)
    }

    suspend fun shareTemplate(template: QuickTaskTemplate): Intent = withContext(Dispatchers.IO) {
        val folder = File(context.cacheDir, "quick-task-share").apply { mkdirs() }
        val file = File.createTempFile("muse-${template.action.name.lowercase()}-", QuickTaskTemplateFile.EXTENSION, folder)
        io.zer0.muse.data.AtomicFileStore.writeText(file, QuickTaskTemplateFile.encode(template))
        shareFile(file, QuickTaskTemplateFile.MIME)
    }

    suspend fun shareResultCard(title: String, body: String, fullTextNotice: String): Intent = withContext(Dispatchers.IO) {
        val folder = File(context.cacheDir, "quick-task-share").apply { mkdirs() }
        val file = File.createTempFile("muse-result-", ".png", folder)
        val width = 1_080
        val padding = 68f
        val textWidth = width - 2 * padding.toInt()
        val titlePaint = TextPaint(TextPaint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(25, 30, 28)
            textSize = 56f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        val bodyPaint = TextPaint(TextPaint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(48, 58, 53)
            textSize = 35f
        }
        fun layout(text: String, paint: TextPaint) = StaticLayout.Builder.obtain(text, 0, text.length, paint, textWidth)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL).setLineSpacing(8f, 1f).build()
        val heading = layout(title, titlePaint)
        val full = layout(body.take(4_000), bodyPaint)
        val truncated = full.lineCount > 18 || body.length > 4_000
        val display = if (truncated) {
            val end = if (full.lineCount > 17) full.getLineEnd(16) else minOf(body.length, 4_000)
            layout(body.take(end).trimEnd() + "\n\n" + fullTextNotice, bodyPaint)
        } else {
            full
        }
        val height = (3 * padding).toInt() + heading.height + display.height
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.rgb(240, 246, 241))
            canvas.translate(padding, padding)
            heading.draw(canvas)
            canvas.translate(0f, heading.height + padding / 2)
            display.draw(canvas)
            file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            bitmap.recycle()
        }
        shareFile(file, "image/png").putExtra(Intent.EXTRA_TEXT, body)
    }

    private fun shareFile(file: File, mime: String): Intent {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        return Intent(Intent.ACTION_SEND).setType(mime).apply {
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newUri(resolver, file.name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    fun calendarEditor(draft: QuickTaskDraft, begin: Long, end: Long?): Intent =
        Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI)
            .putExtra(CalendarContract.Events.TITLE, draft.title.trim())
            .putExtra(CalendarContract.Events.EVENT_LOCATION, draft.location.trim())
            .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, begin)
            .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, end ?: (begin + 3_600_000L))

    suspend fun scheduleReminder(receipt: QuickTaskReceipt, at: Long): Boolean = withContext(Dispatchers.IO) {
        reminderLock.withLock {
            if (reminderNotificationAccess(context) != ReminderNotificationAccess.AVAILABLE) {
                return@withLock false
            }
            ReminderStore(context).armQuickTask(receipt.id, receipt.draft.title, receipt.draft.location, at)
        }
    }

    suspend fun cancelReminder(id: String) = withContext(Dispatchers.IO) {
        reminderLock.withLock {
            val reminderId = reminderKey(id)
            ReminderStore(context).remove(reminderId)
            ReminderAlarmScheduler.cancel(context, reminderId)
            context.getSystemService(NotificationManager::class.java)?.cancel(reminderId.hashCode())
        }
    }

    fun observeReminder(id: String) = ReminderStore(context).observe(reminderKey(id))

    suspend fun retryReminder(id: String, at: Long): Boolean = withContext(Dispatchers.IO) {
        reminderLock.withLock { ReminderStore(context).deliverScheduled(reminderKey(id), at, retryFailedOnly = true) }
    }

    private val widgetProvider get() = ComponentName(context, MuseQuickWidgetReceiver::class.java)

    fun hasQuickWidget(): Boolean = AppWidgetManager.getInstance(context).getAppWidgetIds(widgetProvider).isNotEmpty()

    fun requestQuickWidget(): Boolean {
        val manager = AppWidgetManager.getInstance(context)
        return manager.isRequestPinAppWidgetSupported && manager.requestPinAppWidget(widgetProvider, null, null)
    }

    suspend fun updateWidget() = MuseQuickWidget().updateAll(context)

    private companion object {
        val reminderLock = Mutex()
        fun reminderKey(id: String) = ReminderAlarmReceiver.QUICK_TASK_PREFIX + id
    }
}
