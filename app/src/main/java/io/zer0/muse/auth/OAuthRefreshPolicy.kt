package io.zer0.muse.auth

import io.zer0.common.AppJson
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

internal fun isInvalidRefreshGrant(status: Int, body: String): Boolean {
    if (status != 400 && status != 401) return false
    val response = runCatching { AppJson.parseToJsonElement(body) }.getOrNull() as? JsonObject
    return (response?.get("error") as? JsonPrimitive)?.contentOrNull == "invalid_grant"
}
