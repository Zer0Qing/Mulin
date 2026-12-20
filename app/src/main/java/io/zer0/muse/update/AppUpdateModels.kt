package io.zer0.muse.update

import android.os.Build
import java.io.File

enum class UpdateDownloadChannel(val analyticsTarget: String) {
    MIRROR("mirror_ok"),
    DIRECT("direct_fallback"),
}

enum class UpdateFailureReason {
    NETWORK_FAILED,
    VERIFICATION_FAILED,
    NO_MATCHING_APK,
    CANCELLED,
}

enum class InstallLaunchResult {
    LAUNCHED,
    NEEDS_PERMISSION,
    MISSING_FILE,
    LAUNCH_FAILED,
}

sealed interface AppUpdateDownloadState {
    data object Idle : AppUpdateDownloadState

    data class Downloading(
        val release: UpdateChecker.ReleaseInfo,
        val asset: UpdateChecker.ApkAsset,
        val arch: String,
        val channel: UpdateDownloadChannel,
        val fallbackNotice: Boolean,
        val downloadedBytes: Long,
        val totalBytes: Long,
        val speedBytesPerSec: Long,
    ) : AppUpdateDownloadState {
        val progressFraction: Float?
            get() = if (totalBytes > 0L) (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else null

        val progressPercent: Int?
            get() = progressFraction?.let { (it * 100f).toInt().coerceIn(0, 100) }
    }

    data class Verifying(
        val release: UpdateChecker.ReleaseInfo,
        val asset: UpdateChecker.ApkAsset,
        val arch: String,
        val channel: UpdateDownloadChannel,
    ) : AppUpdateDownloadState

    data class ReadyToInstall(
        val release: UpdateChecker.ReleaseInfo,
        val asset: UpdateChecker.ApkAsset,
        val arch: String,
        val channel: UpdateDownloadChannel,
        val apkFile: File,
        val sha256Verified: Boolean,
    ) : AppUpdateDownloadState

    data class Failed(
        val release: UpdateChecker.ReleaseInfo,
        val asset: UpdateChecker.ApkAsset?,
        val arch: String,
        val reason: UpdateFailureReason,
        val detail: String?,
    ) : AppUpdateDownloadState
}

object AppUpdateSelector {
    const val MIRROR_PREFIX = "https://gh-proxy.org/"
    private const val UNIVERSAL_ARCH = "universal"
    private val KNOWN_ABI_MARKERS = listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86", "universal")

    fun selectApkAssetForDevice(
        assets: List<UpdateChecker.ApkAsset>,
        supportedAbis: List<String> = Build.SUPPORTED_ABIS.toList(),
    ): Pair<UpdateChecker.ApkAsset, String>? {
        val trusted = assets.filter(UpdateChecker::isTrustedApkAsset)
        if (trusted.isEmpty()) return null

        for (abi in supportedAbis) {
            val normalizedAbi = abi.trim()
            if (normalizedAbi.isEmpty()) continue
            val regex = abiRegex(normalizedAbi)
            val hit = trusted.firstOrNull { regex.containsMatchIn(it.name) }
            if (hit != null) return hit to normalizedAbi.lowercase()
        }

        val universalRegex = abiRegex(UNIVERSAL_ARCH)
        trusted.firstOrNull { universalRegex.containsMatchIn(it.name) }?.let { asset ->
            return asset to UNIVERSAL_ARCH
        }

        val noArchAssets = trusted.filter { asset ->
            KNOWN_ABI_MARKERS.none { marker -> abiRegex(marker).containsMatchIn(asset.name) }
        }
        return if (noArchAssets.size == 1) noArchAssets.first() to UNIVERSAL_ARCH else null
    }

    fun buildMirrorDownloadUrl(directUrl: String): String? =
        if (UpdateChecker.isTrustedDownloadUrl(directUrl)) "$MIRROR_PREFIX$directUrl" else null

    private fun abiRegex(abi: String): Regex =
        Regex("(?:^|[-_])${Regex.escape(abi)}(?:[-_]release)?\\.apk$", RegexOption.IGNORE_CASE)
}
