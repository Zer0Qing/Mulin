package io.zer0.muse.connector

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.URI
import java.net.URISyntaxException

internal fun connectorApiOrigin(explicitOrigin: String, tokenUrl: String): HttpUrl? {
    val source = explicitOrigin.ifBlank { tokenUrl }.toHttpUrlOrNull() ?: return null
    if (!source.isHttps || source.encodedUsername.isNotEmpty() || source.encodedPassword.isNotEmpty()) return null
    return source.newBuilder().encodedPath("/").query(null).fragment(null).build()
}

internal fun parseConnectorApiOriginInput(input: String): HttpUrl? {
    val value = input.trim()
    val uri = try {
        URI(value)
    } catch (_: URISyntaxException) {
        return null
    }
    val authority = uri.rawAuthority ?: return null
    val path = uri.rawPath
    val bareAuthority = '@' !in authority && !authority.endsWith(':')
    val barePath = path.isNullOrEmpty() || path == "/"
    return if (bareAuthority && barePath && uri.rawQuery == null && uri.rawFragment == null) {
        connectorApiOrigin(value, "")
    } else {
        null
    }
}

internal fun connectorRequestUrl(url: String, origin: HttpUrl?): HttpUrl? {
    if (origin == null || !origin.isHttps) return null
    val target = url.toHttpUrlOrNull() ?: return null
    return target.takeIf {
        it.isHttps && it.host == origin.host && it.port == origin.port &&
            it.encodedUsername.isEmpty() && it.encodedPassword.isEmpty()
    }
}

internal fun validConnectorEndpoint(raw: String): Boolean {
    val value = raw.trim()
    val uri = runCatching { URI(value) }.getOrNull() ?: return false
    val authority = uri.rawAuthority ?: return false
    return uri.rawFragment == null && '@' !in authority && !authority.endsWith(':') &&
        connectorApiOrigin("", value) != null
}
