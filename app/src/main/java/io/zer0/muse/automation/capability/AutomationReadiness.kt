package io.zer0.muse.automation.capability

import io.zer0.muse.automation.core.AutomationManager
import io.zer0.muse.automation.core.ScreenInfo
import io.zer0.muse.tools.system.ShizukuAuthorizer

internal enum class AutomationReadiness {
    INACTIVE,
    DISCONNECTED,
    STARTS_ON_DEMAND,
    CONNECTED,
    ACTION_READY,
    READABLE,
    PARTIAL,
    PROTECTED,
    FAILED,
}

internal fun accessibilityReadiness(permissions: AutomationManager.PermissionState, disconnected: Boolean): AutomationReadiness = when {
    disconnected -> AutomationReadiness.DISCONNECTED
    permissions.accessibilityEnabled -> AutomationReadiness.ACTION_READY
    else -> AutomationReadiness.INACTIVE
}

internal fun shellReadiness(permissions: AutomationManager.PermissionState): AutomationReadiness = when {
    permissions.shellEnabled || permissions.rootEnabled -> AutomationReadiness.ACTION_READY
    permissions.shizukuState == ShizukuAuthorizer.ShizukuState.USER_SERVICE_UNAVAILABLE -> AutomationReadiness.DISCONNECTED
    else -> AutomationReadiness.INACTIVE
}

internal fun virtualDisplayReadiness(
    permissions: AutomationManager.PermissionState,
    configured: Boolean,
    connected: Boolean,
): AutomationReadiness = when {
    shellReadiness(permissions) != AutomationReadiness.ACTION_READY -> shellReadiness(permissions)
    !configured -> AutomationReadiness.FAILED
    connected -> AutomationReadiness.CONNECTED
    else -> AutomationReadiness.STARTS_ON_DEMAND
}

internal fun ScreenInfo.readiness(): AutomationReadiness = when {
    requiresUserAction() -> AutomationReadiness.PROTECTED
    incompleteReason != null -> AutomationReadiness.PARTIAL
    nodes.isNotEmpty() -> AutomationReadiness.READABLE
    else -> AutomationReadiness.FAILED
}
