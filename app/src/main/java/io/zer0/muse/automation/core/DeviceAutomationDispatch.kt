package io.zer0.muse.automation.core

import io.zer0.muse.tools.ToolOutcome
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

internal const val SCREEN_AUTOMATION_OFF =
    "自动化总闸已关闭。请在设置 → 自动化中打开「允许屏幕自动化」。" +
        "screen_open_settings 不受总闸限制，可用于打开设置。"

internal fun isScreenAutomationTool(name: String): Boolean = when (name) {
    "screen_permission_status", "screen_open_settings", "screen_time" -> false
    "ui_agent", "automation_workflow", "virtual_screen", "virtual_screen_input", "local_adb_ui",
    "device_shell", "input_inject", "am_start", "app_force_stop", "app_clear_data", "app_uninstall",
    -> true
    else -> name.startsWith("screen_") || name.startsWith("ui_")
}

internal enum class DeviceDispatchBlock(val code: String, val message: String) {
    SWITCH_OFF("automation_disabled", SCREEN_AUTOMATION_OFF),
    AUTHORIZATION_WITHDRAWN("automation_authorization_withdrawn", "执行授权已撤回。"),
}

data class ScreenAutomationAuthorization(val enabled: Boolean, val revocation: Long)

/** Only model-initiated device tools carry this guard. User control and resource cleanup use their own entry points. */
internal class DeviceAutomationDispatch(
    private val authorization: suspend () -> ScreenAutomationAuthorization,
    private val admittedRevocation: Long,
    private val authorized: (suspend () -> Boolean)?,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<DeviceAutomationDispatch>

    var actionsStarted: Int = 0
        private set

    suspend fun check() {
        currentCoroutineContext().ensureActive()
        // Read the switch last because the host authorization check can suspend.
        if (authorized?.invoke() == false) throw DeviceDispatchDenied(DeviceDispatchBlock.AUTHORIZATION_WITHDRAWN, actionsStarted)
        val current = authorization()
        if (!current.enabled) throw DeviceDispatchDenied(DeviceDispatchBlock.SWITCH_OFF, actionsStarted)
        if (current.revocation != admittedRevocation) {
            throw DeviceDispatchDenied(
                DeviceDispatchBlock.AUTHORIZATION_WITHDRAWN,
                actionsStarted,
            )
        }
        currentCoroutineContext().ensureActive()
    }

    suspend fun beforeAction() {
        check()
        actionsStarted++
    }
}

internal class DeviceDispatchDenied(
    val reason: DeviceDispatchBlock,
    val actionsStarted: Int,
) : IllegalStateException(reason.message) {
    fun outcome(): ToolOutcome = ToolOutcome.error(
        if (actionsStarted == 0) "${reason.message} 本次未派发。" else "${reason.message} 已停止后续动作。",
        mapOf("errorType" to reason.code, "dispatchState" to if (actionsStarted == 0) "not_dispatched" else "stopped"),
    )
}

internal suspend fun checkDeviceAutomationDispatch() {
    currentCoroutineContext()[DeviceAutomationDispatch]?.check()
}

internal suspend fun beforeDeviceAutomationAction() {
    currentCoroutineContext()[DeviceAutomationDispatch]?.beforeAction()
}
