package io.zer0.muse.ui.qrcode

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import coil.imageLoader
import coil.request.ImageRequest
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseSwitch
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseLoadingState
import io.zer0.muse.ui.theme.MuseDialogSizes
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.readableTextColor
import io.zer0.muse.util.launchSafely
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal sealed interface QrShareState {
    data object Loading : QrShareState
    data class Ready(val bitmap: Bitmap) : QrShareState
    data object Failed : QrShareState
}

internal fun generateQrShareState(content: String, encode: (String) -> Bitmap?): QrShareState = if (content.isBlank()) {
    QrShareState.Failed
} else {
    encode(content)?.let { QrShareState.Ready(it) } ?: QrShareState.Failed
}

@Composable
fun QrCodeShareDialog(
    content: String,
    onDismiss: () -> Unit,
    includesSecret: Boolean,
    onIncludesSecretChange: (Boolean) -> Unit,
    exportConfig: () -> String,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    var state by remember(content) { mutableStateOf<QrShareState>(QrShareState.Loading) }
    var exportError by remember { mutableStateOf(false) }
    var exporting by remember { mutableStateOf(false) }
    LaunchedEffect(content) {
        state = withContext(Dispatchers.Default) {
            generateQrShareState(content) { QrCodeGenerator.generateQrBitmap(it, QrCodeGenerator.DEFAULT_QR_SIZE) }
        }
    }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        exporting = true
        exportError = false
        val json = exportConfig()
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).bufferedWriter(Charsets.UTF_8).use {
                        it.write(json)
                    }
                }
                MuseToast.show(context.getString(R.string.qr_share_export_done))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Logger.w("QrCodeShare", "Could not write provider configuration", failure)
                exportError = true
            } finally {
                exporting = false
            }
        }
    }
    val failed = state == QrShareState.Failed
    MuseDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.qr_share_title),
        content = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.md),
            ) {
                val qrModifier = Modifier.widthIn(max = MuseDialogSizes.maxWidth).fillMaxWidth().aspectRatio(1f)
                when (val result = state) {
                    QrShareState.Loading -> Box(qrModifier, contentAlignment = Alignment.Center) {
                        MuseLoadingState(message = stringResource(R.string.qr_share_loading))
                    }
                    is QrShareState.Ready -> Image(
                        bitmap = result.bitmap.asImageBitmap(),
                        contentDescription = stringResource(R.string.qr_share_cd),
                        modifier = qrModifier,
                    )
                    QrShareState.Failed -> {
                        Text(stringResource(R.string.qr_share_failed), style = MaterialTheme.typography.titleSmall)
                        if (includesSecret) {
                            Text(
                                stringResource(R.string.qr_share_failed_hint),
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                ) {
                    Text(
                        text = stringResource(R.string.qr_share_include_key),
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    MuseSwitch(
                        checked = includesSecret,
                        onCheckedChange = onIncludesSecretChange,
                        contentDescription = stringResource(R.string.qr_share_include_key),
                    )
                }
                if (!failed) {
                    Text(
                        text = stringResource(if (includesSecret) R.string.qr_share_warning else R.string.qr_share_warning_no_key),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (includesSecret) readableTextColor(colors.error, colors.surface) else colors.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
                if (exportError) Text(stringResource(R.string.qr_share_export_failed), style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmText = stringResource(if (failed) R.string.qr_share_export else R.string.assistant_detail_done),
        confirmEnabled = !exporting,
        onConfirm = {
            if (failed) {
                try {
                    export.launch("Mulin-provider.json")
                } catch (failure: Exception) {
                    Logger.w("QrCodeShare", "Could not open the configuration file picker", failure)
                    exportError = true
                }
            } else {
                onDismiss()
            }
        },
        dismissText = if (failed) stringResource(R.string.common_close) else null,
        onDismiss = onDismiss,
    )
}

internal enum class QrImageScanStage {
    INITIAL,
    READY,
    PICKING,
    DECODING,
    FAILED,
    REPICKING;

    val pickerOpen: Boolean get() = this == PICKING || this == REPICKING
    val canSelectImage: Boolean get() = canStartQrScan(pickerOpen, this == DECODING)
    val retrying: Boolean get() = this == FAILED || this == REPICKING

    fun beginPicking(): QrImageScanStage =
        if (!canSelectImage) this else if (retrying) REPICKING else PICKING

    fun afterPicker(hasImage: Boolean): QrImageScanStage = when {
        !pickerOpen -> this
        hasImage -> DECODING
        retrying -> FAILED
        else -> READY
    }
}

@Composable
internal fun QrCodeScanDialog(
    onDismiss: () -> Unit,
    onResult: (String) -> Unit,
    decodeImage: suspend (Context, Uri) -> String? = ::decodeQrImage,
) {
    val context = LocalContext.current
    var stage by rememberSaveable { mutableStateOf(QrImageScanStage.INITIAL) }
    var pendingImage by rememberSaveable { mutableStateOf<Uri?>(null) }
    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (stage.pickerOpen) {
            val firstPick = !stage.retrying
            stage = stage.afterPicker(uri != null)
            pendingImage = uri
            if (uri == null && firstPick) onDismiss()
        }
    }

    fun selectImage() {
        if (!stage.canSelectImage) return
        stage = stage.beginPicking()
        if (!pickImage.launchSafely("image/*", context)) stage = stage.afterPicker(hasImage = false)
    }

    LaunchedEffect(Unit) { if (stage == QrImageScanStage.INITIAL) selectImage() }
    LaunchedEffect(pendingImage) {
        val uri = pendingImage ?: return@LaunchedEffect
        val result = try {
            decodeImage(context, uri)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Logger.w("QrCodeScan", "Could not decode the selected image", failure)
            null
        }
        if (pendingImage != uri) return@LaunchedEffect
        pendingImage = null
        stage = if (result == null) QrImageScanStage.FAILED else QrImageScanStage.READY
        if (result != null) onResult(result)
    }

    val scanning = stage == QrImageScanStage.DECODING
    val status = when (stage) {
        QrImageScanStage.DECODING -> R.string.qr_scan_scanning
        QrImageScanStage.FAILED, QrImageScanStage.REPICKING -> R.string.qr_image_scan_not_detected
        QrImageScanStage.INITIAL, QrImageScanStage.READY, QrImageScanStage.PICKING -> null
    }
    MuseDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.qr_image_scan_action),
        content = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = MuseSpacing.md)
                    .semantics { liveRegion = LiveRegionMode.Polite },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            ) {
                Icon(
                    imageVector = MuseIcons.photoLibrary,
                    contentDescription = null,
                    modifier = Modifier.size(MuseIconSizes.touchTarget),
                    tint = if (scanning) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.outline
                    },
                )
                if (status != null) {
                    Text(
                        text = stringResource(status),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        },
        confirmText = stringResource(if (stage.retrying) R.string.qr_image_scan_pick_again else R.string.qr_scan_pick_button),
        confirmEnabled = stage.canSelectImage,
        onConfirm = ::selectImage,
        dismissText = stringResource(R.string.common_cancel),
        onDismiss = onDismiss,
    )
}

private suspend fun decodeQrImage(context: Context, uri: Uri): String? = withContext(Dispatchers.IO) {
    val bitmap = context.imageLoader.execute(
        ImageRequest.Builder(context).data(uri).size(1024).allowHardware(false).build(),
    ).drawable?.toBitmap()
    if (bitmap != null) QrCodeScanner.scanFromBitmap(bitmap) else null
}

/**coil 的 Drawable.toBitmap() 在 coil3 中变更了 API,这里用兼容写法。*/
private fun android.graphics.drawable.Drawable.toBitmap(): Bitmap {
    return if (this is android.graphics.drawable.BitmapDrawable) {
        bitmap
    } else {
        val width = if (intrinsicWidth > 0) intrinsicWidth else 1
        val height = if (intrinsicHeight > 0) intrinsicHeight else 1
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bmp)
        setBounds(0, 0, canvas.width, canvas.height)
        draw(canvas)
        bmp
    }
}

internal fun canStartQrScan(pickerOpen: Boolean, decoding: Boolean): Boolean = !pickerOpen && !decoding
