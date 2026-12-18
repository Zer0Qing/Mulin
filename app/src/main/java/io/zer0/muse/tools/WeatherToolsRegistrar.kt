package io.zer0.muse.tools

import android.content.Context
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R

/**
 * P1-3b 拆域：天气工具注册器。
 *
 * 从 ToolRegistry.kt 抽出的 get_weather（wttr.in 查询），
 * 只依赖 Context 字符串资源与标准网络库。
 */
class WeatherToolsRegistrar(
    private val context: Context,
    private val toolRegistry: ToolRegistry,
) {
    init {
        registerAll()
    }

    fun registerAll() {
        toolRegistry.register(
            ToolRegistry.ToolDef(
                name = "get_weather",
                description = "获取天气信息。通过城市名查询当前天气、温度、湿度、风速等。",
                parameters = mapOf("location" to "城市名,支持中英文,如 Beijing/上海/London"),
                required = setOf("location"),
                category = "built-in",
                riskLevel = ToolRiskLevel.SAFE,
            ),
        ) { args ->
            val location = args["location"]?.takeIf { it.isNotBlank() }
                ?: return@register context.getString(R.string.tool_missing_param_location)
            resultOf {
                when (val result = WeatherObservationClient.lookup(location)) {
                    is WeatherResult.HttpError -> context.getString(R.string.tool_weather_api_error, result.status)
                    WeatherResult.Unavailable -> context.getString(R.string.tool_weather_no_data, location)
                    is WeatherResult.Available -> with(result.weather) {
                        context.getString(
                            R.string.tool_weather_result,
                            area ?: location, description ?: "?", temperatureCelsius ?: "?", feelsLikeCelsius ?: "?",
                            humidity ?: "?", windSpeedKmph ?: "?",
                        )
                    }
                }
            }.onError { msg, _ -> Logger.w("WeatherTools", "查天气失败: $msg") }
                .getOrNull() ?: context.getString(R.string.tool_weather_failed, location)
        }
    }
}
