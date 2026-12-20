package io.zer0.muse.update

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import io.zer0.common.Logger
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

sealed interface ApkSignatureCheckResult {
    data object Valid : ApkSignatureCheckResult
    data class Invalid(val reason: String) : ApkSignatureCheckResult
}

object AppUpdateVerifier {
    private const val TAG = "AppUpdateVerifier"
    private const val BUFFER_BYTES = 16 * 1024
    private val ZIP_MAGIC = byteArrayOf(0x50, 0x4B, 0x03, 0x04)

    fun isZipMagicHeader(header: ByteArray, length: Int): Boolean {
        if (length < ZIP_MAGIC.size) return false
        return header[0] == ZIP_MAGIC[0] &&
            header[1] == ZIP_MAGIC[1] &&
            header[2] == ZIP_MAGIC[2] &&
            header[3] == ZIP_MAGIC[3]
    }

    fun isRejectedContentType(contentType: String?): Boolean {
        val normalized = contentType?.trim()?.lowercase() ?: return false
        return normalized.startsWith("text/html") || normalized.startsWith("text/plain")
    }

    fun sha256File(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(BUFFER_BYTES)
        FileInputStream(file).use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().toHexString()
    }

    fun verifyDownloadedApkSignature(context: Context, apkFile: File): ApkSignatureCheckResult {
        if (!apkFile.isFile || apkFile.length() <= 0L) {
            return ApkSignatureCheckResult.Invalid("apk_missing")
        }
        return try {
            val pm = context.packageManager
            val installedInfo = readInstalledPackageInfo(pm, context.packageName)
                ?: return ApkSignatureCheckResult.Invalid("installed_info_unavailable")
            val archiveInfo = readArchivePackageInfo(pm, apkFile.absolutePath)
                ?: return ApkSignatureCheckResult.Invalid("archive_unreadable")
            if (archiveInfo.packageName != context.packageName) {
                return ApkSignatureCheckResult.Invalid("package_mismatch")
            }
            val installedCode = PackageInfoCompat.getLongVersionCode(installedInfo)
            val archiveCode = PackageInfoCompat.getLongVersionCode(archiveInfo)
            if (archiveCode < installedCode) {
                return ApkSignatureCheckResult.Invalid("version_downgrade")
            }
            val installedSigners = extractSignerDigests(installedInfo)
            val archiveSigners = extractSignerDigests(archiveInfo)
            if (installedSigners.isEmpty() || archiveSigners.isEmpty()) {
                return ApkSignatureCheckResult.Invalid("signature_missing")
            }
            if (installedSigners.intersect(archiveSigners).isEmpty()) {
                return ApkSignatureCheckResult.Invalid("signature_mismatch")
            }
            ApkSignatureCheckResult.Valid
        } catch (error: SecurityException) {
            Logger.w(TAG, "Signature verification security error: ${error.message}", error)
            ApkSignatureCheckResult.Invalid("security_error")
        } catch (error: RuntimeException) {
            Logger.w(TAG, "Signature verification failed: ${error.message}", error)
            ApkSignatureCheckResult.Invalid("verification_error")
        }
    }

    @Suppress("DEPRECATION")
    private fun readInstalledPackageInfo(pm: PackageManager, packageName: String): PackageInfo? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(
                packageName,
                PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()),
            )
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pm.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        } else {
            pm.getPackageInfo(packageName, PackageManager.GET_SIGNATURES)
        }

    @Suppress("DEPRECATION")
    private fun readArchivePackageInfo(pm: PackageManager, archivePath: String): PackageInfo? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageArchiveInfo(
                archivePath,
                PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()),
            )
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pm.getPackageArchiveInfo(archivePath, PackageManager.GET_SIGNING_CERTIFICATES)
        } else {
            pm.getPackageArchiveInfo(archivePath, PackageManager.GET_SIGNATURES)
        }

    @Suppress("DEPRECATION")
    private fun extractSignerDigests(info: PackageInfo): Set<String> {
        val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = info.signingInfo ?: return emptySet()
            if (signingInfo.hasMultipleSigners()) {
                signingInfo.apkContentsSigners
            } else {
                signingInfo.signingCertificateHistory
            }
        } else {
            info.signatures
        } ?: return emptySet()
        return signatures.mapTo(mutableSetOf()) { sig ->
            MessageDigest.getInstance("SHA-256").digest(sig.toByteArray()).toHexString()
        }
    }

    internal fun ByteArray.toHexString(): String {
        val hexChars = "0123456789abcdef"
        val out = CharArray(size * 2)
        for (i in indices) {
            val v = this[i].toInt() and 0xFF
            out[i * 2] = hexChars[v ushr 4]
            out[i * 2 + 1] = hexChars[v and 0x0F]
        }
        return String(out)
    }
}
