package io.zer0.muse.update

import android.content.Context
import io.zer0.common.Logger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.util.concurrent.atomic.AtomicBoolean

class AppUpdateManager(
    private val context: Context,
    private val checker: UpdateChecker,
    client: OkHttpClient,
    private val analytics: AppUpdateAnalytics,
) {
    private val downloader = AppUpdateDownloader(
        client = client,
        cacheDir = context.cacheDir,
        sha256Supplementer = { release, asset ->
            checker.fetchLatestReleaseFromGitHub().getOrNull()
                ?.takeIf { it.tagName == release.tagName }
                ?.apkAssets
                ?.firstOrNull { it.name == asset.name }
                ?.sha256
        },
        signatureVerifier = { file ->
            AppUpdateVerifier.verifyDownloadedApkSignature(context, file)
        },
    )

    private val _state = MutableStateFlow<AppUpdateDownloadState>(AppUpdateDownloadState.Idle)
    val state: StateFlow<AppUpdateDownloadState> = _state.asStateFlow()

    private val _openDialogRequest = MutableStateFlow<UpdateChecker.ReleaseInfo?>(null)
    val openDialogRequest: StateFlow<UpdateChecker.ReleaseInfo?> = _openDialogRequest.asStateFlow()

    private val downloadRunning = AtomicBoolean(false)

    fun requestOpenDialog(release: UpdateChecker.ReleaseInfo) {
        _openDialogRequest.value = release
    }

    fun consumeOpenDialogRequest() {
        _openDialogRequest.value = null
    }

    suspend fun restoreCachedReadyApk(release: UpdateChecker.ReleaseInfo) {
        if (_state.value !is AppUpdateDownloadState.Idle) return
        val matched = AppUpdateSelector.selectApkAssetForDevice(release.apkAssets) ?: return
        val cached = withContext(Dispatchers.IO) {
            downloader.findVerifiedCachedApk(release, matched.first, matched.second)
        } ?: return
        if (_state.value is AppUpdateDownloadState.Idle) {
            _state.value = AppUpdateDownloadState.ReadyToInstall(
                release = release,
                asset = matched.first,
                arch = matched.second,
                channel = UpdateDownloadChannel.MIRROR,
                apkFile = cached,
                sha256Verified = matched.first.sha256 != null,
            )
        }
    }

    fun startDownload(context: Context, release: UpdateChecker.ReleaseInfo) {
        val current = _state.value
        if (current is AppUpdateDownloadState.Downloading || current is AppUpdateDownloadState.Verifying) {
            return
        }
        val matched = AppUpdateSelector.selectApkAssetForDevice(release.apkAssets)
        if (matched == null) {
            _state.value = AppUpdateDownloadState.Failed(
                release = release,
                asset = null,
                arch = "unknown",
                reason = UpdateFailureReason.NO_MATCHING_APK,
                detail = "no_matching_apk",
            )
            analytics.reportDownloadFailed(release.tagName, "unknown", UpdateFailureReason.NO_MATCHING_APK)
            return
        }
        val (asset, arch) = matched
        _state.value = AppUpdateDownloadState.Downloading(
            release = release,
            asset = asset,
            arch = arch,
            channel = UpdateDownloadChannel.MIRROR,
            fallbackNotice = false,
            downloadedBytes = 0L,
            totalBytes = asset.size.coerceAtLeast(0L),
            speedBytesPerSec = 0L,
        )
        analytics.reportDownloadStart(release.tagName, arch)
        AppUpdateDownloadService.start(context.applicationContext, release)
    }

    fun cancelDownload(context: Context) {
        AppUpdateDownloadService.cancel(context.applicationContext)
        _state.value = AppUpdateDownloadState.Idle
    }

    fun dismissFailed() {
        if (_state.value is AppUpdateDownloadState.Failed) {
            _state.value = AppUpdateDownloadState.Idle
        }
    }

    fun installReadyApk(context: Context): InstallLaunchResult {
        val ready = _state.value as? AppUpdateDownloadState.ReadyToInstall ?: return InstallLaunchResult.MISSING_FILE
        if (!ready.apkFile.isFile) {
            _state.value = AppUpdateDownloadState.Failed(
                release = ready.release,
                asset = ready.asset,
                arch = ready.arch,
                reason = UpdateFailureReason.NETWORK_FAILED,
                detail = "apk_missing",
            )
            return InstallLaunchResult.MISSING_FILE
        }
        if (!AppUpdateInstaller.canInstallPackages(context)) {
            return InstallLaunchResult.NEEDS_PERMISSION
        }
        val launched = AppUpdateInstaller.launchInstall(context, ready.apkFile)
        return if (launched) {
            analytics.reportInstallClick(ready.release.tagName, ready.arch, ready.channel)
            InstallLaunchResult.LAUNCHED
        } else {
            InstallLaunchResult.LAUNCH_FAILED
        }
    }

    internal suspend fun runDownloadInService(release: UpdateChecker.ReleaseInfo): AppUpdateDownloadState {
        val matched = AppUpdateSelector.selectApkAssetForDevice(release.apkAssets)
        if (matched == null) {
            val failed = AppUpdateDownloadState.Failed(
                release = release,
                asset = null,
                arch = "unknown",
                reason = UpdateFailureReason.NO_MATCHING_APK,
                detail = "no_matching_apk",
            )
            _state.value = failed
            analytics.reportDownloadFailed(release.tagName, "unknown", UpdateFailureReason.NO_MATCHING_APK)
            return failed
        }
        if (!downloadRunning.compareAndSet(false, true)) {
            Logger.i(TAG, "Download already running, ignoring duplicate start")
            return _state.value
        }
        return try {
            val result = downloader.download(release, matched.first, matched.second) { next ->
                _state.value = next
            }
            when (result) {
                is AppUpdateDownloadState.ReadyToInstall -> {
                    analytics.reportDownloadReady(result.release.tagName, result.arch, result.channel)
                }
                is AppUpdateDownloadState.Failed -> {
                    analytics.reportDownloadFailed(result.release.tagName, result.arch, result.reason)
                }
                else -> Unit
            }
            result
        } finally {
            downloadRunning.set(false)
        }
    }

    companion object {
        private const val TAG = "AppUpdateManager"
    }
}
