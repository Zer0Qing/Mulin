package io.zer0.muse.data.plugin

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import io.zer0.muse.tools.ToolCallGate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.coroutines.coroutineContext

internal object ToolPkgDeviceNavigation {
    private val packagePattern = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)*")
    private val classPattern = Regex("\\.?[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)*")
    val settingsActions = mapOf(
        "settings" to Settings.ACTION_SETTINGS,
        "wifi" to Settings.ACTION_WIFI_SETTINGS,
        "bluetooth" to Settings.ACTION_BLUETOOTH_SETTINGS,
        "display" to Settings.ACTION_DISPLAY_SETTINGS,
        "sound" to Settings.ACTION_SOUND_SETTINGS,
        "location" to Settings.ACTION_LOCATION_SOURCE_SETTINGS,
        "app_settings" to Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        "battery" to Settings.ACTION_BATTERY_SAVER_SETTINGS,
        "storage" to Settings.ACTION_INTERNAL_STORAGE_SETTINGS,
        "security" to Settings.ACTION_SECURITY_SETTINGS,
        "date_time" to Settings.ACTION_DATE_SETTINGS,
    )
    private val readableSettings = setOf(
        Settings.System.SCREEN_BRIGHTNESS,
        Settings.System.SCREEN_BRIGHTNESS_MODE,
        Settings.System.SCREEN_OFF_TIMEOUT,
        Settings.System.FONT_SCALE,
        Settings.System.ACCELEROMETER_ROTATION,
    )

    internal fun validate(tool: String, args: JsonObject) {
        require(args.toString().length <= ToolCallGate.ARGS_PREVIEW_CHARS) { "The navigation target exceeds the approval preview" }
        when (tool) {
            "open_app" -> {
                args.onlyDeviceFields("packageName", "activity")
                appTarget(args.deviceString("packageName"), args.deviceString("activity"))
            }
            "open_system_setting" -> {
                args.onlyDeviceFields("category")
                check((args.deviceString("category") ?: "settings") in settingsActions) { "Unsupported settings page" }
            }
            else -> error("Unknown device navigation")
        }
    }

    fun settingsIntent(context: Context, category: String): Intent = Intent(settingsActions[category] ?: Settings.ACTION_SETTINGS).apply {
        if (category == "app_settings") data = Uri.fromParts("package", context.packageName, null)
    }

    private fun appTarget(packageName: String?, activity: String?): Pair<String, String?> {
        val pkg = requireNotNull(packageName?.takeIf { it.length <= 180 && packagePattern.matches(it) }) { "Invalid app package" }
        val component = activity?.let {
            require(it.length <= 180 && classPattern.matches(it)) { "Invalid app activity" }
            when {
                it.startsWith('.') -> pkg + it
                '.' in it -> it
                else -> "$pkg.$it"
            }
        }
        return pkg to component
    }

    suspend fun startApp(context: Context, args: Map<String, String>): String = withContext(Dispatchers.Main.immediate) {
        require(args.keys.all { it == "packageName" || it == "activity" })
        val (pkg, component) = appTarget(args["packageName"], args["activity"])
        val resolved = if (component == null) {
            context.packageManager.getLaunchIntentForPackage(pkg)
        } else {
            val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(pkg)

            @Suppress("DEPRECATION")
            val match = context.packageManager.queryIntentActivities(launcher, 0).any {
                it.activityInfo?.let { info -> info.exported && info.packageName == pkg && info.name == component } == true
            }
            launcher.setComponent(ComponentName(pkg, component)).takeIf { match }
        }
        val intent = requireNotNull(resolved) { "App has no available launcher for this target" }
        launch(intent)
        buildJsonObject {
            put("operationType", "start")
            put("packageName", pkg)
            put("success", true)
            put("details", "Launch requested")
        }.toString()
    }

    suspend fun openSettings(context: Context, args: Map<String, String>): String = withContext(Dispatchers.Main.immediate) {
        require(args.keys.all { it == "category" })
        val category = args["category"] ?: "settings"
        require(category in settingsActions) { "Unsupported settings page" }
        val intent = settingsIntent(context, category)
        launch(intent)
        buildJsonObject {
            put("action", intent.action.orEmpty())
            put("uri", intent.dataString.orEmpty())
            put("package_name", "")
            put("component", "")
            put("flags", 0)
            put("extras_count", 0)
            put("type", "activity")
            put("result", "Settings launch requested")
        }.toString()
    }

    private suspend fun launch(intent: Intent) {
        requireNotNull(coroutineContext[ToolPkgToolApproval]).recheck()
        ToolPkgDeviceAccess.foreground().startActivity(intent)
    }

    fun readSetting(context: Context, params: JsonObject): JsonObject {
        params.onlyDeviceFields("setting", "namespace")
        val setting = requireNotNull(params.deviceString("setting"))
        val namespace = params.deviceString("namespace") ?: "system"
        require(namespace == "system" && setting in readableSettings) { "This Android setting is outside the readable list" }
        val value = requireNotNull(Settings.System.getString(context.contentResolver, setting)) { "Android setting is unavailable" }
        return buildJsonObject {
            put("namespace", namespace)
            put("setting", setting)
            put("value", value)
        }
    }
}
