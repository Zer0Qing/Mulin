package io.zer0.muse.update

import io.zer0.common.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class AppUpdateDownloader(
    client: OkHttpClient,
    private val cacheDir: File,
    private val mirrorUrlBuilder: (String) -> String? = AppUpdateSelector::buildMirrorDownloadUrl,
    private val directUrlResolver: (String) -> String = { it },
    private val sha256Supplementer: suspend (UpdateChecker.ReleaseInfo, UpdateChecker.ApkAsset) -> String? = { _, _ -> null },
    private val signatureVerifier: (File) -> ApkSignatureCheckResult,
) {
    private val mirrorClient: OkHttpClient = client.newBuilder()
        .connectTimeout(MIRROR_CONNECT_TIMEOUT_SEC, TimeUnit.SECONDS)
        .readTimeout(MIRROR_READ_TIMEOUT_SEC, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private val directClient: OkHttpClient = client.newBuilder()
        .connectTimeout(DIRECT_CONNECT_TIMEOUT_SEC, TimeUnit.SECONDS)
        .readTimeout(DIRECT_READ_TIMEOUT_SEC, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private val updatesDir: File
        get() = File(cacheDir, UPDATES_DIR_NAME)

    fun targetApkFile(release: UpdateChecker.ReleaseInfo, arch: String): File {
        val safeTag = sanitizeFileSegment(release.tagName, "latest")
        val safeArch = sanitizeFileSegment(arch, "universal")
        return File(updatesDir, "Muse_${safeTag}_${safeArch}.apk")
    }

    fun findVerifiedCachedApk(
        release: UpdateChecker.ReleaseInfo,
        asset: UpdateChecker.ApkAsset,
        arch: String,
    ): File? {
        val file = targetApkFile(release, arch)
        if (!file.isFile || file.length() <= 0L) return null
        val expectedSha = asset.sha256?.trim()?.lowercase()
        if (expectedSha != null) {
            val actualSha = try {
                AppUpdateVerifier.sha256File(file)
            } catch (error: IOException) {
                Logger.w(TAG, "Failed to hash cached APK: ${error.message}", error)
                return null
            }
            if (actualSha != expectedSha) {
                deleteQuietly(file)
                return null
            }
        }
        return when (val sig = signatureVerifier(file)) {
            ApkSignatureCheckResult.Valid -> file
            is ApkSignatureCheckResult.Invalid -> {
                Logger.w(TAG, "Cached APK rejected (${sig.reason}), deleting")
                deleteQuietly(file)
                null
            }
        }
    }

    suspend fun download(
        release: UpdateChecker.ReleaseInfo,
        asset: UpdateChecker.ApkAsset,
        arch: String,
        onState: (AppUpdateDownloadState) -> Unit,
    ): AppUpdateDownloadState = withContext(Dispatchers.IO) {
        findVerifiedCachedApk(release, asset, arch)?.let { cached ->
            val ready = AppUpdateDownloadState.ReadyToInstall(
                release = release,
                asset = asset,
                arch = arch,
                channel = UpdateDownloadChannel.MIRROR,
                apkFile = cached,
                sha256Verified = asset.sha256 != null,
            )
            onState(ready)
            return@withContext ready
        }

        val dir = updatesDir
        if (!dir.exists() && !dir.mkdirs()) {
            val failed = AppUpdateDownloadState.Failed(
                release = release,
                asset = asset,
                arch = arch,
                reason = UpdateFailureReason.NETWORK_FAILED,
                detail = "cache_dir_unavailable",
            )
            onState(failed)
            return@withContext failed
        }

        val targetFile = targetApkFile(release, arch)
        val partFile = File(dir, "${targetFile.name}.part")
        cleanupStaleFiles(dir, keepName = targetFile.name)

        val channels = buildList {
            mirrorUrlBuilder(asset.downloadUrl)?.let { add(UpdateDownloadChannel.MIRROR to it) }
            add(UpdateDownloadChannel.DIRECT to directUrlResolver(asset.downloadUrl))
        }

        var lastFailureReason = UpdateFailureReason.NETWORK_FAILED
        var lastDetail: String? = null
        var fellBack = false
        var expectedSha256 = asset.sha256?.trim()?.lowercase()
        var shaSupplementAttempted = false

        for ((index, entry) in channels.withIndex()) {
            val (channel, url) = entry
            val fallbackNotice = fellBack || (index > 0 && channel == UpdateDownloadChannel.DIRECT)
            deleteQuietly(partFile)

            when (
                val attempt = tryDownloadViaChannel(
                    release = release,
                    asset = asset,
                    arch = arch,
                    channel = channel,
                    url = url,
                    fallbackNotice = fallbackNotice,
                    partFile = partFile,
                    expectedSha256Provider = {
                        if (expectedSha256 == null && !shaSupplementAttempted) {
                            shaSupplementAttempted = true
                            expectedSha256 = try {
                                sha256Supplementer(release, asset)?.trim()?.lowercase()
                                    ?.takeIf(SHA256_REGEX::matches)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (error: Exception) {
                                Logger.w(TAG, "SHA-256 supplement failed: ${error.message}")
                                null
                            }
                        }
                        expectedSha256
                    },
                    onState = onState,
                )
            ) {
                is ChannelOutcome.Success -> {
                    if (targetFile.exists()) deleteQuietly(targetFile)
                    if (!partFile.renameTo(targetFile)) {
                        try {
                            partFile.copyTo(targetFile, overwrite = true)
                            deleteQuietly(partFile)
                        } catch (error: IOException) {
                            deleteQuietly(partFile)
                            deleteQuietly(targetFile)
                            lastFailureReason = UpdateFailureReason.NETWORK_FAILED
                            lastDetail = error.message ?: "rename_failed"
                            fellBack = true
                            continue
                        }
                    }
                    val ready = AppUpdateDownloadState.ReadyToInstall(
                        release = release,
                        asset = asset,
                        arch = arch,
                        channel = channel,
                        apkFile = targetFile,
                        sha256Verified = attempt.sha256Verified,
                    )
                    onState(ready)
                    return@withContext ready
                }

                is ChannelOutcome.Failure -> {
                    deleteQuietly(partFile)
                    Logger.w(TAG, "Download via ${channel.name} failed (${attempt.reason}): ${attempt.detail}")
                    lastFailureReason = attempt.reason
                    lastDetail = attempt.detail
                    fellBack = true
                }
            }
        }

        val failed = AppUpdateDownloadState.Failed(
            release = release,
            asset = asset,
            arch = arch,
            reason = lastFailureReason,
            detail = lastDetail,
        )
        onState(failed)
        failed
    }

    private suspend fun tryDownloadViaChannel(
        release: UpdateChecker.ReleaseInfo,
        asset: UpdateChecker.ApkAsset,
        arch: String,
        channel: UpdateDownloadChannel,
        url: String,
        fallbackNotice: Boolean,
        partFile: File,
        expectedSha256Provider: suspend () -> String?,
        onState: (AppUpdateDownloadState) -> Unit,
    ): ChannelOutcome {
        val httpClient = if (channel == UpdateDownloadChannel.MIRROR) mirrorClient else directClient
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .get()
            .build()

        onState(
            AppUpdateDownloadState.Downloading(
                release = release,
                asset = asset,
                arch = arch,
                channel = channel,
                fallbackNotice = fallbackNotice,
                downloadedBytes = 0L,
                totalBytes = asset.size.coerceAtLeast(0L),
                speedBytesPerSec = 0L,
            ),
        )

        val actualSha256: String
        try {
            actualSha256 = executeCall(httpClient, request).use { response ->
                if (!response.isSuccessful) {
                    return ChannelOutcome.Failure(UpdateFailureReason.NETWORK_FAILED, "http_${response.code}")
                }
                val contentType = response.header("Content-Type")
                if (AppUpdateVerifier.isRejectedContentType(contentType)) {
                    return ChannelOutcome.Failure(UpdateFailureReason.VERIFICATION_FAILED, "invalid_content_type")
                }
                val body = response.body
                val headerLength = body.contentLength()
                val totalBytes = when {
                    headerLength > 0L -> headerLength
                    asset.size > 0L -> asset.size
                    else -> 0L
                }

                val digest = MessageDigest.getInstance("SHA-256")
                val buffer = ByteArray(BUFFER_BYTES)
                var downloaded = 0L
                var checkedMagic = false
                var lastEmitAt = System.currentTimeMillis()
                var lastPercent = -1
                var speedWindowStart = lastEmitAt
                var speedWindowBytes = 0L
                var currentSpeed = 0L

                FileOutputStream(partFile).use { output ->
                    body.byteStream().use { input ->
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            if (read == 0) continue
                            if (!checkedMagic) {
                                if (!AppUpdateVerifier.isZipMagicHeader(buffer, read)) {
                                    return ChannelOutcome.Failure(
                                        UpdateFailureReason.VERIFICATION_FAILED,
                                        "invalid_apk_header",
                                    )
                                }
                                checkedMagic = true
                            }
                            output.write(buffer, 0, read)
                            digest.update(buffer, 0, read)
                            downloaded += read
                            speedWindowBytes += read

                            val now = System.currentTimeMillis()
                            val percent = if (totalBytes > 0L) {
                                ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 100)
                            } else {
                                -1
                            }
                            val elapsed = now - lastEmitAt
                            if (elapsed >= PROGRESS_EMIT_INTERVAL_MS || (percent >= 0 && percent != lastPercent)) {
                                val speedElapsed = (now - speedWindowStart).coerceAtLeast(1L)
                                if (speedElapsed >= SPEED_WINDOW_MS) {
                                    currentSpeed = (speedWindowBytes * 1000L) / speedElapsed
                                    speedWindowStart = now
                                    speedWindowBytes = 0L
                                } else if (currentSpeed == 0L) {
                                    currentSpeed = (speedWindowBytes * 1000L) / speedElapsed
                                }
                                lastEmitAt = now
                                lastPercent = percent
                                onState(
                                    AppUpdateDownloadState.Downloading(
                                        release = release,
                                        asset = asset,
                                        arch = arch,
                                        channel = channel,
                                        fallbackNotice = fallbackNotice,
                                        downloadedBytes = downloaded,
                                        totalBytes = totalBytes,
                                        speedBytesPerSec = currentSpeed,
                                    ),
                                )
                            }
                        }
                    }
                    output.flush()
                }
                if (!checkedMagic || downloaded <= 0L) {
                    return ChannelOutcome.Failure(UpdateFailureReason.NETWORK_FAILED, "empty_response")
                }
                with(AppUpdateVerifier) { digest.digest().toHexString() }
            }
        } catch (cancelled: CancellationException) {
            deleteQuietly(partFile)
            throw cancelled
        } catch (error: IOException) {
            return ChannelOutcome.Failure(UpdateFailureReason.NETWORK_FAILED, error.message ?: "io_error")
        }

        onState(
            AppUpdateDownloadState.Verifying(
                release = release,
                asset = asset,
                arch = arch,
                channel = channel,
            ),
        )

        val expectedSha = expectedSha256Provider()
        val sha256Verified = if (expectedSha != null) {
            if (actualSha256 != expectedSha) {
                return ChannelOutcome.Failure(UpdateFailureReason.VERIFICATION_FAILED, "sha256_mismatch")
            }
            true
        } else {
            Logger.i(TAG, "Release ${release.tagName} has no SHA-256 digest; relying on package signature check")
            false
        }

        return when (val sigResult = signatureVerifier(partFile)) {
            ApkSignatureCheckResult.Valid -> ChannelOutcome.Success(sha256Verified)
            is ApkSignatureCheckResult.Invalid -> {
                ChannelOutcome.Failure(UpdateFailureReason.VERIFICATION_FAILED, sigResult.reason)
            }
        }
    }

    private suspend fun executeCall(client: OkHttpClient, request: Request): Response =
        suspendCancellableCoroutine { cont ->
            val call = client.newCall(request)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    if (cont.isActive) cont.resume(response) else response.close()
                }
            })
        }

    private fun cleanupStaleFiles(dir: File, keepName: String) {
        val entries = dir.listFiles() ?: return
        for (file in entries) {
            if (file.isFile && file.name != keepName) {
                deleteQuietly(file)
            }
        }
    }

    private fun deleteQuietly(file: File) {
        if (file.exists() && !file.delete()) {
            Logger.w(TAG, "Could not delete temp file: ${file.name}")
        }
    }

    private fun sanitizeFileSegment(raw: String, fallback: String): String =
        raw.trim().replace(Regex("[^a-zA-Z0-9._-]+"), "_").ifEmpty { fallback }

    private sealed interface ChannelOutcome {
        data class Success(val sha256Verified: Boolean) : ChannelOutcome
        data class Failure(val reason: UpdateFailureReason, val detail: String?) : ChannelOutcome
    }

    companion object {
        private const val TAG = "AppUpdateDownloader"
        private const val UPDATES_DIR_NAME = "app_updates"
        private const val USER_AGENT = "muse-android"
        private const val BUFFER_BYTES = 16 * 1024
        private const val PROGRESS_EMIT_INTERVAL_MS = 150L
        private const val SPEED_WINDOW_MS = 600L
        private const val MIRROR_CONNECT_TIMEOUT_SEC = 15L
        private const val MIRROR_READ_TIMEOUT_SEC = 25L
        private const val DIRECT_CONNECT_TIMEOUT_SEC = 20L
        private const val DIRECT_READ_TIMEOUT_SEC = 45L
        private val SHA256_REGEX = Regex("^[0-9a-fA-F]{64}$")
    }
}
