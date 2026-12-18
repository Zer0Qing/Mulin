package io.zer0.muse.tools

import io.zer0.muse.web.executeAsync
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

internal data class WeatherObservation(
    val temperatureCelsius: String?,
    val description: String?,
    val area: String?,
    val feelsLikeCelsius: String?,
    val humidity: String?,
    val windSpeedKmph: String?,
)

internal sealed interface WeatherResult {
    data class Available(val weather: WeatherObservation) : WeatherResult
    data class HttpError(val status: Int) : WeatherResult
    data object Unavailable : WeatherResult
}

internal object WeatherObservationClient {
    private val endpoint = "https://wttr.in/".toHttpUrl()
    private val client = OkHttpClient.Builder()
        .callTimeout(10, TimeUnit.SECONDS)
        .followRedirects(false)
        .build()

    suspend fun lookup(location: String, language: String = "en"): WeatherResult = withContext(Dispatchers.IO) {
        val url = endpoint.newBuilder().addPathSegment(location)
            .addQueryParameter("format", "j1").addQueryParameter("lang", language).build()
        client.executeAsync(Request.Builder().url(url).build()).use { response ->
            if (!response.isSuccessful) return@withContext WeatherResult.HttpError(response.code)
            val body = response.body?.string() ?: return@withContext WeatherResult.Unavailable
            parseWeatherObservation(body, language)?.let { WeatherResult.Available(it) } ?: WeatherResult.Unavailable
        }
    }
}

internal fun parseWeatherObservation(body: String, language: String): WeatherObservation? {
    val root = Json.parseToJsonElement(body) as? JsonObject ?: return null
    val data = root["data"] as? JsonObject ?: root
    val current = data.firstObject("current_condition") ?: return null
    return WeatherObservation(
        temperatureCelsius = current.text("temp_C"),
        description = current.firstObject("lang_$language")?.text("value")
            ?: current.firstObject("lang_xx")?.text("value")
            ?: current.firstObject("weatherDesc")?.text("value"),
        area = data.firstObject("nearest_area")?.firstObject("areaName")?.text("value"),
        feelsLikeCelsius = current.text("FeelsLikeC"),
        humidity = current.text("humidity"),
        windSpeedKmph = current.text("windspeedKmph"),
    )
}

private fun JsonObject.firstObject(key: String): JsonObject? = (this[key] as? JsonArray)?.firstOrNull() as? JsonObject

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull?.trim()
    ?.takeIf { it.isNotBlank() && it != "?" }
