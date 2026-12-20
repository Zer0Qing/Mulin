package io.zer0.muse.update

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest

class AppUpdateDownloaderTest {

    private lateinit var server: MockWebServer
    private lateinit var tempDir: File
    private lateinit var fakeApkBytes: ByteArray
    private lateinit var fakeApkSha256: String

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        tempDir = Files.createTempDirectory("mulin-update-dl-test").toFile()
        fakeApkBytes = byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x01, 0x02, 0x03, 0x04, 0x10, 0x20)
        fakeApkSha256 = with(AppUpdateVerifier) {
            MessageDigest.getInstance("SHA-256").digest(fakeApkBytes).toHexString()
        }
    }

    @After
    fun tearDown() {
        server.shutdown()
        tempDir.deleteRecursively()
    }

    private fun release(sha256: String? = fakeApkSha256): Pair<UpdateChecker.ReleaseInfo, UpdateChecker.ApkAsset> {
        val asset = UpdateChecker.ApkAsset(
            name = "Muse_v2.8.0_arm64-v8a.apk",
            downloadUrl = "https://github.com/Zer0Qing/Mulin/releases/download/v2.8.0/Muse_v2.8.0_arm64-v8a.apk",
            size = fakeApkBytes.size.toLong(),
            sha256 = sha256,
        )
        val info = UpdateChecker.ReleaseInfo(
            tagName = "v2.8.0",
            name = "Mulin v2.8.0",
            body = "Release notes",
            htmlUrl = "https://github.com/Zer0Qing/Mulin/releases/tag/v2.8.0",
            publishedAt = 0L,
            apkAssets = listOf(asset),
        )
        return info to asset
    }

    private fun apkResponse(bytes: ByteArray = fakeApkBytes): MockResponse =
        MockResponse()
            .setResponseCode(200)
            .addHeader("Content-Type", "application/vnd.android.package-archive")
            .setBody(Buffer().write(bytes))

    private fun buildDownloader(
        sha256Supplementer: suspend (UpdateChecker.ReleaseInfo, UpdateChecker.ApkAsset) -> String? = { _, _ -> null },
        signatureVerifier: (File) -> ApkSignatureCheckResult = { ApkSignatureCheckResult.Valid },
    ) = AppUpdateDownloader(
        client = OkHttpClient(),
        cacheDir = tempDir,
        mirrorUrlBuilder = { server.url("/mirror.apk").toString() },
        directUrlResolver = { server.url("/direct.apk").toString() },
        sha256Supplementer = sha256Supplementer,
        signatureVerifier = signatureVerifier,
    )

    @Test
    fun mirrorSuccessVerifiesAndReusesCachedApkWithoutRefetch() = runBlocking {
        server.enqueue(apkResponse())
        val (info, asset) = release()
        val downloader = buildDownloader()

        val first = downloader.download(info, asset, "arm64-v8a") {}
        assertTrue(first is AppUpdateDownloadState.ReadyToInstall)
        first as AppUpdateDownloadState.ReadyToInstall
        assertEquals(UpdateDownloadChannel.MIRROR, first.channel)
        assertTrue(first.sha256Verified)
        assertTrue(first.apkFile.isFile)
        assertEquals(1, server.requestCount)

        val second = downloader.download(info, asset, "arm64-v8a") {}
        assertTrue(second is AppUpdateDownloadState.ReadyToInstall)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun fallsBackToDirectWhenMirrorReturnsHtmlErrorPage() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "text/html; charset=utf-8")
                .setBody("<html>proxy error</html>"),
        )
        server.enqueue(apkResponse())
        val (info, asset) = release()
        val states = mutableListOf<AppUpdateDownloadState>()
        val result = buildDownloader().download(info, asset, "arm64-v8a") { states += it }

        assertTrue(result is AppUpdateDownloadState.ReadyToInstall)
        assertEquals(UpdateDownloadChannel.DIRECT, (result as AppUpdateDownloadState.ReadyToInstall).channel)
        assertTrue(
            states.any { it is AppUpdateDownloadState.Downloading && it.channel == UpdateDownloadChannel.DIRECT && it.fallbackNotice },
        )
        assertEquals(2, server.requestCount)
    }

    @Test
    fun fallsBackToDirectWhenMirrorSha256IsTampered() = runBlocking {
        val tampered = fakeApkBytes.copyOf().also { it[it.lastIndex] = 0x7F }
        server.enqueue(apkResponse(tampered))
        server.enqueue(apkResponse(fakeApkBytes))
        val (info, asset) = release()

        val result = buildDownloader().download(info, asset, "arm64-v8a") {}
        assertTrue(result is AppUpdateDownloadState.ReadyToInstall)
        assertEquals(UpdateDownloadChannel.DIRECT, (result as AppUpdateDownloadState.ReadyToInstall).channel)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun rejectsInvalidSignatureAndLeavesNoPartOrApkFile() = runBlocking {
        server.enqueue(apkResponse())
        server.enqueue(apkResponse())
        val (info, asset) = release()
        val downloader = buildDownloader(
            signatureVerifier = { ApkSignatureCheckResult.Invalid("signature_mismatch") },
        )

        val result = downloader.download(info, asset, "arm64-v8a") {}
        assertTrue(result is AppUpdateDownloadState.Failed)
        assertEquals(UpdateFailureReason.VERIFICATION_FAILED, (result as AppUpdateDownloadState.Failed).reason)
        assertFalse(downloader.targetApkFile(info, "arm64-v8a").exists())
        assertFalse(File(downloader.targetApkFile(info, "arm64-v8a").parentFile, "Muse_v2.8.0_arm64-v8a.apk.part").exists())
    }

    @Test
    fun supplementsMissingDigestAndReportsNetworkFailureWhenBothFail() = runBlocking {
        server.enqueue(apkResponse())
        val (info, asset) = release(sha256 = null)
        var supplemented = false
        val okResult = buildDownloader(
            sha256Supplementer = { _, _ ->
                supplemented = true
                fakeApkSha256
            },
        ).download(info, asset, "arm64-v8a") {}
        assertTrue(supplemented)
        assertTrue(okResult is AppUpdateDownloadState.ReadyToInstall)
        assertTrue((okResult as AppUpdateDownloadState.ReadyToInstall).sha256Verified)

        val freshTemp = Files.createTempDirectory("mulin-update-dl-fail").toFile()
        try {
            server.enqueue(MockResponse().setResponseCode(502))
            server.enqueue(MockResponse().setResponseCode(503))
            val failResult = AppUpdateDownloader(
                client = OkHttpClient(),
                cacheDir = freshTemp,
                mirrorUrlBuilder = { server.url("/m.apk").toString() },
                directUrlResolver = { server.url("/d.apk").toString() },
                signatureVerifier = { ApkSignatureCheckResult.Valid },
            ).download(info, asset, "arm64-v8a") {}
            assertTrue(failResult is AppUpdateDownloadState.Failed)
            assertEquals(UpdateFailureReason.NETWORK_FAILED, (failResult as AppUpdateDownloadState.Failed).reason)
        } finally {
            freshTemp.deleteRecursively()
        }
    }
}
