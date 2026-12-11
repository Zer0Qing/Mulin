package io.zer0.muse.quicktask

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.doc.DocumentParser
import io.zer0.muse.doc.DocumentSourceExcerpt
import io.zer0.muse.doc.DocumentSourceLocation
import io.zer0.muse.doc.OfficePreviewFormat
import io.zer0.muse.ui.artifact.ArtifactRenderMode
import io.zer0.muse.ui.artifact.DocPreviewDialog
import io.zer0.muse.ui.artifact.FullScreenDocumentReader
import io.zer0.muse.ui.artifact.ReaderExtraAction
import io.zer0.muse.ui.artifact.artifactExportFileName
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.navigation.MuseTopBar
import io.zer0.muse.ui.common.surface.MuseDialogWindowEffect
import io.zer0.muse.ui.common.surface.MuseSurface
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject

@Composable
internal fun QuickTaskDocumentSources(
    material: QuickTaskInboxMaterial,
    store: QuickTaskStore,
    platform: QuickTaskPlatform,
    enabled: Boolean,
) {
    val files = material.files.filter(QuickTaskInboxFile::canIndexExcerpts)
    if (files.isEmpty()) return
    val materialUnavailable = stringResource(R.string.quick_task_inbox_material_unavailable)
    val scope = rememberCoroutineScope()
    var indexing by remember(material.id) { mutableStateOf<Job?>(null) }
    var open by rememberSaveable(material.id) { mutableStateOf(false) }
    var activeHash by rememberSaveable(material.id) { mutableStateOf<String?>(null) }
    var activeIndex by rememberSaveable(material.id) { mutableStateOf<Int?>(null) }
    TaskTextButton(R.string.shortcut_source_title, enabled) { open = true }
    if (!open) return
    val closeSourceList = {
        indexing?.cancel()
        open = false
        activeHash = null
    }

    Dialog(
        onDismissRequest = closeSourceList,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        MuseDialogWindowEffect(forceFullScreen = true)
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.navigationBarsPadding()) {
                MuseTopBar(title = stringResource(R.string.shortcut_source_title), onBack = closeSourceList)
                LazyColumn(
                    contentPadding = PaddingValues(MuseSpacing.lg),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                ) {
                    for (file in files) {
                        item(key = "${file.hash}:header") {
                            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                                Text(file.title, style = MaterialTheme.typography.titleMedium)
                                if (file.excerptsTruncated) Text(stringResource(R.string.shortcut_source_partial))
                                if (file.pdfPageCount != null) {
                                    TaskTextButton(R.string.shortcut_source_browse_pdf) {
                                        activeHash = file.hash
                                        activeIndex = null
                                    }
                                } else if (file.excerpts.isEmpty()) {
                                    if (file.excerptsIndexed) {
                                        Text(stringResource(R.string.shortcut_source_no_excerpt))
                                    } else {
                                        TaskTextButton(
                                            if (indexing == null) R.string.shortcut_source_index else R.string.shortcut_source_reading,
                                            enabled && indexing == null,
                                        ) {
                                            val generation = ProcessWriteGate.generation
                                            indexing = scope.launch {
                                                try {
                                                    resultOf {
                                                        val bytes = checkNotNull(store.readableOriginalBytes(material.id, file))
                                                        val indexed = platform.indexOriginal(file, bytes)
                                                        store.saveOriginalIndex(material.id, file, indexed, generation)
                                                    }.onError { _, failure ->
                                                        Logger.w("QuickTask", "Could not index document sources (${failure?.javaClass?.simpleName})")
                                                        MuseToast.show(materialUnavailable)
                                                    }
                                                } finally {
                                                    indexing = null
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        itemsIndexed(file.excerpts, key = { index, _ -> "${file.hash}:$index" }) { index, source ->
                            MuseSurface(
                                onClick = {
                                    activeHash = file.hash
                                    activeIndex = index
                                },
                                shape = MuseShapes.medium,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(Modifier.padding(MusePaddings.cardInner), verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                                    Text(source.location.label(), style = MaterialTheme.typography.titleSmall)
                                    Text(source.text, maxLines = 3, overflow = TextOverflow.Ellipsis)
                                    if (source.fromOcr) Text(
                                        stringResource(R.string.shortcut_source_ocr),
                                        style = MaterialTheme.typography.labelSmall,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    val active = files.firstOrNull { it.hash == activeHash } ?: return
    val excerpt = activeIndex?.let { active.excerpts.getOrNull(it) }
    val close = { activeHash = null }
    val pageCount = active.pdfPageCount
    if (pageCount != null) {
        QuickTaskPdfSource(
            material.id,
            active,
            (excerpt?.location as? DocumentSourceLocation.PdfPage)?.number ?: 1,
            pageCount,
            store,
            close,
        )
    } else if (excerpt != null) {
        QuickTaskOfficeSource(material.id, active, excerpt, store, platform, close)
    }
}

@Composable
private fun DocumentSourceLocation.label(): String = when (this) {
    is DocumentSourceLocation.PdfPage -> stringResource(R.string.shortcut_source_pdf_page, number)
    is DocumentSourceLocation.WordParagraph -> stringResource(R.string.shortcut_source_word_paragraph, number)
    is DocumentSourceLocation.Slide -> stringResource(R.string.shortcut_source_slide, number)
    is DocumentSourceLocation.SheetRow -> {
        val sheetName = name ?: stringResource(R.string.shortcut_source_sheet, sheet)
        val cells = if (firstCell == lastCell) firstCell else "$firstCell:$lastCell"
        stringResource(R.string.shortcut_source_sheet_cells, sheetName, cells)
    }
}

@Composable
private fun QuickTaskOfficeSource(
    materialId: String,
    original: QuickTaskInboxFile,
    excerpt: DocumentSourceExcerpt,
    store: QuickTaskStore,
    platform: QuickTaskPlatform,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val parser = koinInject<DocumentParser>()
    val scope = rememberCoroutineScope()
    val title = excerpt.location.label()
    val unavailable = stringResource(R.string.quick_task_inbox_material_unavailable)
    val body by produceState<String?>(null, materialId, original.hash, excerpt.location) {
        value = withContext(Dispatchers.IO) {
            val operation = currentCoroutineContext()
            resultOf {
                val file = checkNotNull(store.readableOriginal(materialId, original))
                val format = checkNotNull(OfficePreviewFormat.entries.firstOrNull { it.mimeType == original.mime })
                val parsed = parser.parseOfficeSources(Uri.fromFile(file), format, context) { operation.ensureActive() }.getOrThrow()
                parsed.excerpts.firstOrNull { it.location == excerpt.location }?.text ?: unavailable
            }.getOrNull() ?: unavailable
        }
    }
    FullScreenDocumentReader(
        title = original.title,
        subtitle = title,
        mode = ArtifactRenderMode.PlainText,
        content = body ?: stringResource(R.string.shortcut_source_reading),
        onDismiss = onDismiss,
        extraActions = listOf(
            ReaderExtraAction(
                icon = MuseIcons.externalLink,
                label = stringResource(R.string.artifact_open_external),
                onClick = {
                    scope.launch {
                        resultOf {
                            val file = checkNotNull(store.readableOriginal(materialId, original))
                            context.startActivity(platform.openOriginal(original, file))
                        }.onError { _, failure ->
                            Logger.w("QuickTask", "Could not open the original document (${failure?.javaClass?.simpleName})")
                            MuseToast.show(unavailable)
                        }
                    }
                },
            ),
        ),
    )
}

@Composable
private fun QuickTaskPdfSource(
    materialId: String,
    original: QuickTaskInboxFile,
    initialPage: Int,
    pageCount: Int,
    store: QuickTaskStore,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val parser = koinInject<DocumentParser>()
    val scope = rememberCoroutineScope()
    var exportOpen by rememberSaveable(original.hash) { mutableStateOf(false) }
    var firstText by rememberSaveable(original.hash) { mutableStateOf("") }
    var lastText by rememberSaveable(original.hash) { mutableStateOf("") }
    var pendingFile by rememberSaveable(original.hash) { mutableStateOf<String?>(null) }
    var preparing by remember { mutableStateOf<Job?>(null) }
    var failed by remember { mutableStateOf(false) }
    val exportFailed = stringResource(R.string.shortcut_source_export_failed)
    val exported = stringResource(R.string.workspace_export_saved)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        val prepared = pendingFile?.let { pdfExportCache(context, it) }
        pendingFile = null
        if (prepared != null) {
            scope.launch {
                try {
                    if (uri != null) {
                        resultOf {
                            withContext(Dispatchers.IO) {
                                val output = checkNotNull(context.contentResolver.openOutputStream(uri, "wt"))
                                output.use { target -> prepared.inputStream().use { it.copyTo(target) } }
                            }
                        }.onSuccess { MuseToast.show(exported) }
                            .onError { _, failure ->
                                Logger.w("QuickTask", "Could not write selected PDF pages (${failure?.javaClass?.simpleName})")
                                MuseToast.show(exportFailed)
                            }
                    }
                } finally {
                    deletePdfExport(prepared)
                }
            }
        }
    }
    DocPreviewDialog(
        fileName = original.title,
        loadBytes = { store.readableOriginalBytes(materialId, original) },
        onDismiss = onDismiss,
        initialPage = initialPage,
        pageCount = pageCount,
        onExportPages = { page ->
            if (pendingFile == null) {
                firstText = page.toString()
                lastText = page.toString()
                failed = false
                exportOpen = true
            }
        },
    )
    if (exportOpen) {
        val first = firstText.toIntOrNull()
        val last = lastText.toIntOrNull()
        val valid = first != null && last != null && first in 1..pageCount && last in first..pageCount
        val close = {
            preparing?.cancel()
            exportOpen = false
        }
        MuseDialog(
            title = stringResource(R.string.shortcut_source_export_pages),
            onDismissRequest = close,
            onDismiss = close,
            confirmText = stringResource(R.string.common_save),
            confirmEnabled = valid && preparing == null,
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                    PdfPageField(firstText, R.string.shortcut_source_first_page, preparing == null) { firstText = it }
                    PdfPageField(lastText, R.string.shortcut_source_last_page, preparing == null) { lastText = it }
                    if (!valid) Text(stringResource(R.string.shortcut_source_invalid_pages, pageCount))
                    if (preparing != null) Text(stringResource(R.string.shortcut_source_preparing_pages))
                    if (failed) Text(exportFailed, color = MaterialTheme.colorScheme.error)
                }
            },
            onConfirm = {
                if (first != null && last != null && valid && preparing == null) {
                    failed = false
                    preparing = scope.launch {
                        var created: File? = null
                        try {
                            resultOf {
                                withContext(Dispatchers.IO) {
                                    val file = checkNotNull(store.readableOriginal(materialId, original))
                                    val output = File.createTempFile("quick-task-pdf-export-", ".pdf", context.cacheDir)
                                    created = output
                                    val operation = currentCoroutineContext()
                                    parser.writePdfPages(file, output, first, last, context) { operation.ensureActive() }
                                }
                                val ready = checkNotNull(created)
                                pendingFile = ready.name
                                val base = original.title.substringBeforeLast('.')
                                launcher.launch(artifactExportFileName("$base-$first-$last", ".pdf"))
                                created = null
                                exportOpen = false
                            }.onError { _, failure ->
                                pendingFile = null
                                Logger.w("QuickTask", "Could not prepare selected PDF pages (${failure?.javaClass?.simpleName})")
                                failed = true
                            }
                        } finally {
                            created?.let(::deletePdfExport)
                            preparing = null
                        }
                    }
                }
            },
        )
    }
}

@Composable
private fun PdfPageField(value: String, label: Int, enabled: Boolean, onChange: (String) -> Unit) {
    MuseTextField(
        value = value,
        onValueChange = { onChange(it.filter { char -> char in '0'..'9' }.take(7)) },
        label = { Text(stringResource(label)) },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        enabled = enabled,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
    )
}

private fun pdfExportCache(context: Context, name: String): File? =
    name.takeIf { it.matches(Regex("quick-task-pdf-export-[0-9]+\\.pdf")) }?.let { File(context.cacheDir, it) }

private fun deletePdfExport(file: File) {
    if (!file.delete() && file.exists()) Logger.w("QuickTask", "Could not remove the temporary PDF export")
}
