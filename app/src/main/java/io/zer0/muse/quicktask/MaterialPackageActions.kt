package io.zer0.muse.quicktask

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import io.zer0.common.Hashing
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.R
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.util.copyZipEntryWithLimit
import io.zer0.muse.util.writeCreatedDocument
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
internal fun MaterialPackageExportAction(
    material: QuickTaskInboxMaterial,
    receipt: QuickTaskReceipt?,
    store: QuickTaskStore,
    enabled: Boolean,
) {
    if (receipt?.sample == true) return
    val context = LocalContext.current
    val localizedResources by rememberUpdatedState(LocalResources.current)
    val exportFailedNotice = stringResource(R.string.material_package_export_failed)
    val scope = rememberCoroutineScope()
    var preparing by remember { mutableStateOf(false) }
    var stagedName by rememberSaveable { mutableStateOf<String?>(null) }
    var exportedFingerprint by rememberSaveable { mutableStateOf<String?>(null) }
    val chooseDestination = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(MaterialResultPackage.MIME)) { uri ->
        val staged = stagedName?.let { File(context.cacheDir, it) }
        stagedName = null
        preparing = true
        scope.launch {
            try {
                if (uri != null) {
                    val error = writeCreatedDocument(context, uri, R.string.material_package_export_failed) { output ->
                        requireNotNull(staged).inputStream().use { it.copyTo(output) }
                    }
                    if (error == null) {
                        exportedFingerprint = Hashing.sha256Hex(DeviceMaterialPackageSigner.publicKey.encoded)
                    } else {
                        MuseToast.show(localizedResources.getString(error))
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Logger.w("MaterialPackage", "Could not save material package: ${failure.javaClass.simpleName}")
                MuseToast.show(exportFailedNotice)
            } finally {
                staged?.delete()
                preparing = false
            }
        }
    }
    TaskTextButton(R.string.material_package_export, enabled && !preparing && stagedName == null) {
        preparing = true
        scope.launch {
            var pending: File? = null
            try {
                val archive = withContext(Dispatchers.IO) {
                    val manifest = MaterialResultPackage.manifest(material, receipt)
                    val file = File.createTempFile("muse-material-export-", ".zip", context.cacheDir)
                    pending = file
                    file.outputStream().use { output ->
                        MaterialResultPackage.write(output, manifest, DeviceMaterialPackageSigner) { meta ->
                            val original = material.files.first { it.hash == meta.hash }
                            checkNotNull(store.readableOriginalBytes(material.id, original))
                        }
                    }
                    file
                }
                stagedName = archive.name
                chooseDestination.launch("Mulin-${material.id.take(12)}${MaterialResultPackage.EXTENSION}")
                pending = null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                stagedName = null
                Logger.w("MaterialPackage", "Could not prepare material package: ${failure.javaClass.simpleName}")
                MuseToast.show(exportFailedNotice)
            } finally {
                pending?.delete()
                preparing = false
            }
        }
    }
    exportedFingerprint?.let { fingerprint ->
        MuseDialog(
            title = stringResource(R.string.material_package_exported),
            dismissText = null,
            onDismissRequest = { exportedFingerprint = null },
            onConfirm = { exportedFingerprint = null },
            content = {
                SelectionContainer { Text(stringResource(R.string.material_package_fingerprint, fingerprint)) }
            },
        )
    }
}

@Composable
internal fun MaterialPackageImportAction(
    library: QuickTaskLibrary,
    store: QuickTaskStore,
    enabled: Boolean,
    onImported: (MaterialPackageImport) -> Unit,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    var working by remember { mutableStateOf(false) }
    var review by remember { mutableStateOf<ReviewedMaterialPackage?>(null) }
    var reviewGeneration by remember { mutableLongStateOf(0L) }
    val chooser = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val generation = ProcessWriteGate.generation
        working = true
        scope.launch {
            try {
                val parsed = withContext(Dispatchers.IO) {
                    val staged = File.createTempFile("muse-material-review-", ".zip", context.cacheDir)
                    try {
                        checkNotNull(context.contentResolver.openInputStream(uri)).use { input ->
                            staged.outputStream().use { output ->
                                copyZipEntryWithLimit(input, output, MaterialResultPackage.MAX_ARCHIVE_BYTES)
                            }
                        }
                        MaterialResultPackage.read(staged)
                    } finally {
                        staged.delete()
                    }
                }
                reviewGeneration = generation
                review = parsed
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Logger.w("MaterialPackage", "Could not read material package: ${failure.javaClass.simpleName}")
                MuseToast.show(resources.getString(R.string.material_package_invalid))
            } finally {
                working = false
            }
        }
    }
    TaskTextButton(R.string.material_package_import, enabled && !working) {
        chooser.launch(arrayOf(MaterialResultPackage.MIME, "application/zip", "application/octet-stream"))
    }
    val candidate = review ?: return
    MuseDialog(
        title = stringResource(R.string.material_package_import),
        confirmText = stringResource(R.string.material_package_import),
        confirmEnabled = !working,
        onDismissRequest = { if (!working) review = null },
        onConfirm = {
            if (!working) {
                working = true
                scope.launch {
                    try {
                        val result = store.importMaterialPackage(candidate, reviewGeneration)
                        review = null
                        onImported(result)
                        if (result.keptLocalVersion) MuseToast.show(resources.getString(R.string.material_package_conflict))
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        Logger.w("MaterialPackage", "Could not import material package: ${failure.javaClass.simpleName}")
                        val message = if (failure is QuickTaskInboxFull) R.string.quick_task_inbox_full else R.string.material_package_import_failed
                        MuseToast.show(resources.getString(message))
                    } finally {
                        working = false
                    }
                }
            }
        },
        content = { MaterialPackageReviewContent(candidate, library) },
    )
}

@Composable
internal fun MaterialPackageReviewContent(candidate: ReviewedMaterialPackage, library: QuickTaskLibrary) {
    val material = candidate.material
    val task = candidate.manifest.task
    val existing = task?.let { item ->
        val id = MaterialResultPackage.receiptId(candidate.signerFingerprint, item.id)
        library.receipts.firstOrNull { it.id == id }
    }
    val conflict = task != null && existing != null && (existing.materialId != material.id || !task.matches(existing))
    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
        Text(material.label, style = MaterialTheme.typography.titleSmall)
        task?.draft?.title?.takeIf { it.isNotBlank() }?.let { Text(it) }
        material.files.forEach { Text(it.title, style = MaterialTheme.typography.bodySmall) }
        SelectionContainer {
            Text(stringResource(R.string.material_package_fingerprint, candidate.signerFingerprint))
        }
        Text(stringResource(R.string.material_package_verify_sender), style = MaterialTheme.typography.bodySmall)
        if (conflict) Text(stringResource(R.string.material_package_conflict))
    }
}
