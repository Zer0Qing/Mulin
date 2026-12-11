package io.zer0.muse.ui.qrcode

import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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

internal fun generateQrShareState(content: String, encode: (String) -> Bitmap?): QrShareState =
    if (content.isBlank()) QrShareState.Failed
    else encode(content)?.let { QrShareState.Ready(it) } ?: QrShareState.Failed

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

/**
 * v1.97: 二维码扫描弹窗 — 从相册选图片识别二维码。
 *
 * 调用系统图片选择器,选中后用 ML Kit 识别二维码,
 * 成功且为 Provider 格式时回调 onResult。
 *
 * @param onDismiss 关闭回调
 * @param onResult 扫描成功回调,返回解析后的二维码原始内容
 */
@Composable
fun QrCodeScanDialog(onDismiss: () -> Unit, onResult: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scanFailed = stringResource(R.string.qr_scan_failed)
    var scanning by remember { mutableStateOf(false) }

    val pickImage = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent(),
    ) { uri ->
        if (uri == null) {
            onDismiss()
            return@rememberLauncherForActivityResult
        }
        scanning = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    // v1.114: 用全局 ImageLoader 单例(coil.imageLoader 扩展属性),
                    // 替代每次 new ImageLoader(context),避免绕过内存/磁盘缓存。
                    // 同时加 .size(1024) 约束,防止大图全分辨率解码(扫码只需 1024px 足够)。
                    val bmp = context.imageLoader.execute(
                        ImageRequest.Builder(context).data(uri).size(1024).build(),
                    ).drawable?.toBitmap()
                    if (bmp != null) QrCodeScanner.scanFromBitmap(bmp) else null
                }.getOrNull()
            }
            scanning = false
            if (result != null) {
                onResult(result)
            } else {
                MuseToast.show(scanFailed)
                onDismiss()
            }
        }
    }

    LaunchedEffect(Unit) {
        pickImage.launchSafely("image/*", context)
    }

    MuseDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.qr_scan_title),
        content = {
            Column(
                modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = MuseIcons.photoLibrary,
                    contentDescription = null,
                    modifier = Modifier.size(48.dp),
                    tint = if (scanning) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.outline
                    },
                )
                Text(
                    text = if (scanning) {
                        stringResource(R.string.qr_scan_scanning)
                    } else {
                        stringResource(R.string.qr_scan_pick_image)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        },
        confirmText = stringResource(R.string.qr_scan_pick_button),
        onConfirm = { pickImage.launchSafely("image/*", context) },
        dismissText = stringResource(R.string.common_cancel),
        onDismiss = onDismiss,
    )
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
