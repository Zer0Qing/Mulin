package io.zer0.muse.data.plugin.market

import io.zer0.common.AppJson
import io.zer0.muse.data.AtomicFileStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonElement
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File

@Serializable
internal data class PluginSubmissionReceipt(
    val pluginId: String,
    val version: String,
    val name: String,
    val packageSha256: String,
    val contentSha256: String,
    val issueNumber: Int? = null,
    val state: PluginSubmissionState = PluginSubmissionState.DRAFT_READY,
) {
    fun matchesInput(input: String): Boolean = issueNumber != null && issueNumber == PluginSubmissionReceipts.issueNumber(input)

    val issueUrl: String? get() = issueNumber?.let { "https://github.com/Zer0Qing/Mulin/issues/$it" }
}

internal class PluginSubmissionReceipts(private val file: File) {
    suspend fun list(): List<PluginSubmissionReceipt> = withContext(Dispatchers.IO) { lock.withLock { read() } }

    suspend fun recordDraft(preview: PluginSubmissionPreview) = withContext(Dispatchers.IO) {
        lock.withLock {
            val current = read()
            if (current.none { it.packageSha256 == preview.packageSha256 }) {
                val draft = PluginSubmissionReceipt(preview.id, preview.version, preview.name, preview.packageSha256, preview.contentSha256)
                write(listOf(draft) + current.take(MAX_RECEIPTS - 1))
            }
        }
    }

    suspend fun verify(receipt: PluginSubmissionReceipt, url: String, catalog: SignedPluginCatalog?): PluginSubmissionReceipt =
        withContext(Dispatchers.IO) {
            val number = issueNumber(url) ?: throw IllegalArgumentException("Invalid submission link")
            val request = Request.Builder()
                .url("https://api.github.com/repos/Zer0Qing/Mulin/issues/$number")
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "Muse-Plugin-Market")
                .get()
                .build()
            val issue = client.newCall(request).execute().use { response ->
                check(response.isSuccessful) { "Submission lookup returned HTTP ${response.code}" }
                val body = checkNotNull(response.body).source()
                check(!body.request(MAX_ISSUE_BYTES + 1)) { "Submission response exceeds the supported size" }
                AppJson.decodeFromString<SubmissionIssue>(body.readUtf8())
            }
            val status = issue.statusFor(receipt, number, catalog)
            val verified = receipt.copy(issueNumber = number, state = status)
            lock.withLock {
                val current = read()
                check(current.firstOrNull { it.packageSha256 == receipt.packageSha256 } == receipt)
                write(current.map { if (it.packageSha256 == receipt.packageSha256) verified else it })
            }
            verified
        }

    private fun read(): List<PluginSubmissionReceipt> = if (file.exists()) AppJson.decodeFromString(file.readText()) else emptyList()

    private fun write(data: List<PluginSubmissionReceipt>) = AtomicFileStore.writeText(file, AppJson.encodeToString(data))

    companion object {
        private const val MAX_RECEIPTS = 25
        private const val MAX_ISSUE_BYTES = 512L * 1_024
        private val lock = Mutex()
        private val client = OkHttpClient.Builder()
            .followRedirects(false)
            .callTimeout(12, java.util.concurrent.TimeUnit.SECONDS)
            .build()
        private val issueLink = Regex("https://github\\.com/Zer0Qing/(?:Muse|Mulin)/issues/([1-9][0-9]{0,9})/?", RegexOption.IGNORE_CASE)

        internal fun issueNumber(url: String): Int? = issueLink.matchEntire(url.trim())?.groupValues?.get(1)?.toIntOrNull()
    }
}

@Serializable
internal data class SubmissionIssue(
    val number: Int,
    val title: String,
    val state: String,
    val body: String? = null,
    val labels: List<Label> = emptyList(),
    @SerialName("pull_request") val pullRequest: JsonElement? = null,
) {
    @Serializable
    data class Label(val name: String)

    fun statusFor(receipt: PluginSubmissionReceipt, expectedNumber: Int, catalog: SignedPluginCatalog?): PluginSubmissionState {
        require(pullRequest == null && number == expectedNumber && title.startsWith("[Plugin]", ignoreCase = true))
        val hashes = hashLine.findAll(body.orEmpty()).map { it.groupValues[1].lowercase() }.toSet()
        require(hashes == setOf(receipt.packageSha256.lowercase())) { "Submission package digest does not match" }
        val review = labels.mapTo(hashSetOf()) { it.name.lowercase() }
        val published = catalog?.payload?.installableEntries?.any {
            it.id == receipt.pluginId && it.version == receipt.version &&
                it.manifestSha256.equals(receipt.contentSha256, ignoreCase = true)
        } == true
        return when {
            published -> PluginSubmissionState.PUBLISHED
            "plugin:withdrawn" in review -> PluginSubmissionState.WITHDRAWN
            "plugin:rejected" in review -> PluginSubmissionState.REJECTED
            "plugin:changes-requested" in review -> PluginSubmissionState.CHANGES_REQUESTED
            "plugin:accepted" in review -> PluginSubmissionState.ACCEPTED
            state == "closed" -> PluginSubmissionState.CLOSED
            else -> PluginSubmissionState.SENT
        }
    }

    private companion object {
        val hashLine = Regex("(?im)^\\s*-\\s*package_sha256:\\s*([0-9a-f]{64})[ \\t]*$")
    }
}
