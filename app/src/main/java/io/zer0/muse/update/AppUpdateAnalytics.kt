package io.zer0.muse.update

import android.content.Context
import android.net.Uri
import io.zer0.common.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.security.SecureRandom
import java.time.YearMonth
import java.time.ZoneOffset
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class AppUpdateAnalytics(
    private val context: Context,
    client: OkHttpClient,
    private val endpointUrl: String = DEFAULT_ENDPOINT,
    private val monthProvider: () -> String = ::currentYearMonth,
) {
    private val prefs by lazy { context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }
    private val shortTimeoutClient: OkHttpClient = client.newBuilder()
        .connectTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .readTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val reportedKeys: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val random = SecureRandom()

    fun reportDownloadStart(tagName: String, arch: String) {
        enqueue(EVENT_DOWNLOAD, tagName, arch, TARGET_MIRROR_START)
    }

    fun reportDownloadReady(tagName: String, arch: String, channel: UpdateDownloadChannel) {
        enqueue(EVENT_READY, tagName, arch, channel.analyticsTarget)
    }

    fun reportDownloadFailed(tagName: String, arch: String, reason: UpdateFailureReason) {
        enqueue(EVENT_FAILED, tagName, arch, reason.name.lowercase())
    }

    fun reportInstallClick(tagName: String, arch: String, channel: UpdateDownloadChannel) {
        enqueue(EVENT_INSTALL, tagName, arch, channel.analyticsTarget)
    }

    private fun enqueue(event: String, tagName: String, arch: String, target: String) {
        scope.launch {
            sendEventBlocking(event, tagName, arch, target)
        }
    }

    internal suspend fun sendEventBlocking(event: String, tagName: String, arch: String, target: String): Boolean {
        val safeTag = sanitizeToken(tagName, MAX_TAG_LENGTH)
        val safeEvent = sanitizeToken(event, MAX_TOKEN_LENGTH)
        val dedupKey = "$safeTag:$safeEvent"
        if (!reportedKeys.add(dedupKey)) return false

        val safeArch = sanitizeToken(arch, MAX_TOKEN_LENGTH).ifEmpty { "unknown" }
        val safeTarget = sanitizeToken(target, MAX_TOKEN_LENGTH)
        val visitor = getOrRotateVisitorId()
        val requestUrl = Uri.parse(endpointUrl).buildUpon()
            .appendQueryParameter("v", "1")
            .appendQueryParameter("event", safeEvent)
            .appendQueryParameter("page", "/in-app/$safeTag")
            .appendQueryParameter("source", SOURCE_IN_APP)
            .appendQueryParameter("visitor", visitor)
            .appendQueryParameter("arch", safeArch)
            .apply {
                if (safeTarget.isNotEmpty()) appendQueryParameter("target", safeTarget)
            }
            .build()
            .toString()

        val request = Request.Builder()
            .url(requestUrl)
            .header("User-Agent", USER_AGENT)
            .get()
            .build()

        return try {
            withContext(Dispatchers.IO) {
                executeCall(request).use { response ->
                    response.isSuccessful
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: IOException) {
            Logger.d(TAG, "Analytics event skipped ($safeEvent): ${error.message}")
            false
        } catch (error: RuntimeException) {
            Logger.d(TAG, "Analytics event failed ($safeEvent): ${error.message}")
            false
        }
    }

    internal fun getOrRotateVisitorId(): String {
        val currentMonth = monthProvider()
        val storedMonth = prefs.getString(KEY_VISITOR_MONTH, null)
        val storedId = prefs.getString(KEY_VISITOR_ID, null)
        if (storedMonth == currentMonth && !storedId.isNullOrBlank()) {
            return storedId
        }
        val bytes = ByteArray(VISITOR_BYTES)
        random.nextBytes(bytes)
        val freshId = with(AppUpdateVerifier) { bytes.toHexString() }
        prefs.edit()
            .putString(KEY_VISITOR_MONTH, currentMonth)
            .putString(KEY_VISITOR_ID, freshId)
            .apply()
        return freshId
    }

    private suspend fun executeCall(request: Request): Response = suspendCancellableCoroutine { cont ->
        val call = shortTimeoutClient.newCall(request)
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

    private fun sanitizeToken(raw: String, maxLen: Int): String =
        raw.trim().replace(Regex("[^a-zA-Z0-9._-]+"), "").take(maxLen)

    companion object {
        private const val TAG = "AppUpdateAnalytics"
        const val DEFAULT_ENDPOINT = "https://getmulin.com/__muse_analytics.gif"
        private const val PREFS_NAME = "muse_update_analytics"
        private const val KEY_VISITOR_ID = "visitor_id"
        private const val KEY_VISITOR_MONTH = "visitor_month"
        private const val VISITOR_BYTES = 16
        private const val TIMEOUT_SECONDS = 5L
        private const val MAX_TAG_LENGTH = 48
        private const val MAX_TOKEN_LENGTH = 64
        private const val SOURCE_IN_APP = "in_app"
        private const val USER_AGENT = "muse-android"

        const val EVENT_DOWNLOAD = "app_update_download"
        const val EVENT_READY = "app_update_ready"
        const val EVENT_FAILED = "app_update_failed"
        const val EVENT_INSTALL = "app_update_install"
        const val TARGET_MIRROR_START = "mirror_start"

        private fun currentYearMonth(): String = YearMonth.now(ZoneOffset.UTC).toString()
    }
}
