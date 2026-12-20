package io.zer0.muse.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateAbiAndMirrorTest {

    private fun asset(
        name: String,
        url: String = "https://github.com/Zer0Qing/Mulin/releases/download/v2.8.0/$name",
        size: Long = 1024L,
        sha256: String? = null,
    ) = UpdateChecker.ApkAsset(name = name, downloadUrl = url, size = size, sha256 = sha256)

    @Test
    fun selectsFirstMatchingAbiInOrder() {
        val assets = listOf(
            asset("Muse_v2.8.0_armeabi-v7a.apk"),
            asset("Muse_v2.8.0_arm64-v8a.apk"),
            asset("Muse_v2.8.0_x86_64.apk"),
        )
        val picked = AppUpdateSelector.selectApkAssetForDevice(assets, listOf("arm64-v8a", "armeabi-v7a"))
        assertNotNull(picked)
        assertEquals("Muse_v2.8.0_arm64-v8a.apk", picked!!.first.name)
        assertEquals("arm64-v8a", picked.second)
    }

    @Test
    fun fallsBackToUniversalWhenAbiMissing() {
        val assets = listOf(
            asset("Muse_v2.8.0_x86_64.apk"),
            asset("Muse_v2.8.0_universal.apk"),
        )
        val picked = AppUpdateSelector.selectApkAssetForDevice(assets, listOf("arm64-v8a"))
        assertNotNull(picked)
        assertEquals("Muse_v2.8.0_universal.apk", picked!!.first.name)
        assertEquals("universal", picked.second)
    }

    @Test
    fun rejectsUntrustedDownloadHostsAndBuildsMirrorPrefixOnlyForTrustedUrls() {
        val untrusted = asset(
            name = "Muse_v2.8.0_arm64-v8a.apk",
            url = "https://evil.example.com/Muse_v2.8.0_arm64-v8a.apk",
        )
        assertNull(AppUpdateSelector.selectApkAssetForDevice(listOf(untrusted), listOf("arm64-v8a")))
        assertNull(AppUpdateSelector.buildMirrorDownloadUrl(untrusted.downloadUrl))

        val trusted = "https://github.com/Zer0Qing/Mulin/releases/download/v2.8.0/Muse_v2.8.0_arm64-v8a.apk"
        val mirror = AppUpdateSelector.buildMirrorDownloadUrl(trusted)
        assertEquals("https://gh-proxy.org/$trusted", mirror)
    }

    @Test
    fun matchesSingleUnmarkedApkAsUniversalAndReturnsNullWhenAmbiguous() {
        val single = listOf(asset("Muse_v2.8.0.apk"))
        val picked = AppUpdateSelector.selectApkAssetForDevice(single, listOf("arm64-v8a"))
        assertNotNull(picked)
        assertEquals("universal", picked!!.second)

        val ambiguous = listOf(asset("Muse_v2.8.0_a.apk"), asset("Muse_v2.8.0_b.apk"))
        assertNull(AppUpdateSelector.selectApkAssetForDevice(ambiguous, listOf("arm64-v8a")))
        assertTrue(AppUpdateSelector.selectApkAssetForDevice(emptyList(), listOf("arm64-v8a")) == null)
    }
}
