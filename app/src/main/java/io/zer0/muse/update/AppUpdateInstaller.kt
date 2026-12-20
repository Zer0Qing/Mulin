package io.zer0.muse.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import io.zer0.common.Logger
import java.io.File

object AppUpdateInstaller {
    private const val TAG = "AppUpdateInstaller"

    fun canInstallPackages(context: Context): Boolean = context.packageManager.canRequestPackageInstalls()

    fun buildInstallPermissionSettingsIntent(context: Context): Intent =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun buildInstallApkIntent(context: Context, apkFile: File): Intent {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
        return Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    fun launchInstall(context: Context, apkFile: File): Boolean = try {
        context.startActivity(buildInstallApkIntent(context, apkFile))
        true
    } catch (error: Exception) {
        Logger.e(TAG, "Failed to launch system installer: ${error.message}", error)
        false
    }
}
