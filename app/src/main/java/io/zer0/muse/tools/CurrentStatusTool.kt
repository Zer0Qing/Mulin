package io.zer0.muse.tools

import android.content.Context
import android.os.BatteryManager
import io.zer0.muse.ui.theme.MuseDateFormats
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * current_status 工具。
 *
 * 轻量级环境感知:时间、设备信息、电池、显示。
 * action=list 返回可用键;action=get 返回某个键的值。
 */
object CurrentStatusTool {

    private const val DAY_BOUNDARY_HOUR = 4

    private val FMT_DATE = ThreadLocal.withInitial { SimpleDateFormat(MuseDateFormats.DATE_ONLY, Locale.getDefault()) }

    data class StatusProvider(
        val key: String,
        val description: String,
        val get: (Context) -> String,
    )

    private fun getProviders(): List<StatusProvider> = listOf(
        StatusProvider("time", "Device time and offset. Never infer a service deadline without its time and zone.") { _ ->
            deviceTimeStatus(java.time.Instant.now(), java.time.ZoneId.systemDefault())
        },
        StatusProvider("logical_date", "Logical date (day starts at 04:00).") { _ ->
            val cal = java.util.Calendar.getInstance()
            if (cal.get(java.util.Calendar.HOUR_OF_DAY) < DAY_BOUNDARY_HOUR) {
                cal.add(java.util.Calendar.DAY_OF_MONTH, -1)
            }
            val fmt = FMT_DATE.get() ?: SimpleDateFormat(MuseDateFormats.DATE_ONLY, Locale.getDefault())
            fmt.timeZone = cal.timeZone
            "logical_date: ${fmt.format(cal.time)} | dayBoundaryHour: $DAY_BOUNDARY_HOUR"
        },
        StatusProvider("device", "Device brand, model, Android version.") { _ ->
            "brand: ${android.os.Build.BRAND} | model: ${android.os.Build.MODEL} | android: ${android.os.Build.VERSION.RELEASE} (SDK ${android.os.Build.VERSION.SDK_INT})"
        },
        StatusProvider("battery", "Battery level and charging status.") { ctx ->
            val bm = ctx.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
            val level = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            val charging = bm.isCharging
            "level: $level% | charging: $charging"
        },
        StatusProvider("display", "Screen resolution and density.") { ctx ->
            val dm = ctx.resources.displayMetrics
            "resolution: ${dm.widthPixels}x${dm.heightPixels} | density: ${dm.density}x"
        },
    )

    fun toolDef() = ToolRegistry.ToolDef(
        name = "current_status",
        description = "轻量环境状态(时间、设备、电量、显示)。" +
            "先用 action=list 查看可用的键,再 action=get 取具体值。",
        parameters = mapOf(
            "action" to "Required. 'list' returns available keys; 'get' returns one key's value.",
            "timezone" to "Optional for time. Use an IANA zone or offset only when known. Default is the device zone.",
            "key" to "Required when action=get. The status key to query (time/logical_date/device/battery/display).",
        ),
        required = setOf("action"),
        category = "built-in",
        riskLevel = ToolRiskLevel.SAFE,
    )

    fun execute(args: Map<String, String>, context: Context): String {
        val action = args["action"]?.trim() ?: return "Error: action parameter is required."
        val providers = getProviders()
        return when (action) {
            "list" -> buildString {
                appendLine("Available status keys:")
                for (p in providers) {
                    appendLine("- ${p.key}: ${p.description}")
                }
                appendLine()
                appendLine("Usage: call with action=get and key=<key_name>")
            }.trimEnd()

            "get" -> {
                val key = args["key"]?.trim()
                    ?: return "Error: key parameter is required when action=get."
                val provider = providers.find { it.key == key }
                    ?: return "Error: unknown key '$key'. Call action=list to see available keys."
                if (key == "time" && "timezone" in args) {
                    val zone = try {
                        java.time.ZoneId.of(args.getValue("timezone").trim())
                    } catch (invalid: java.time.DateTimeException) {
                        io.zer0.common.Logger.w("CurrentStatusTool", "时区无法确认：${invalid.javaClass.simpleName}")
                        null
                    }
                    deviceTimeStatus(java.time.Instant.now(), zone)
                } else {
                    provider.get(context)
                }
            }

            else -> "Error: action must be 'list' or 'get'."
        }
    }
}

/** 只描述同一瞬间的本机时钟。外部服务缺少时区或只有日期时，不补本地午夜。 */
internal fun deviceTimeStatus(instant: java.time.Instant, zone: java.time.ZoneId?): String {
    val local = zone?.let { instant.atZone(it) }
    val offset = local?.offset?.id?.let { if (it == "Z") "+00:00" else it } ?: "unknown"
    return "time: ${local?.toLocalDateTime() ?: instant} | timezone: ${zone?.id ?: "unknown"} | utcOffset: $offset | " +
        "instant: $instant | 仅表示当前时刻。服务时区或截止时刻未知时，不能推定已过期。"
}
